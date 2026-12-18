package com.reelbox

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.reelbox.data.DownloadTask
import com.reelbox.source.Http
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class HlsKeyInfo(val uri: String, val ivHex: String?)

internal fun parseHlsKey(line: String, playlistUri: URI): HlsKeyInfo? {
    if (!line.startsWith("#EXT-X-KEY:")) return null
    val method = Regex("""METHOD=([^,\s]+)""").find(line)?.groupValues?.get(1) ?: return null
    if (method.equals("NONE", ignoreCase = true)) return null
    require(method.equals("AES-128", ignoreCase = true)) { "暂不支持的 HLS 加密方式: $method" }
    val rawUri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
        ?: error("缺少 HLS 密钥 URI")
    val iv = Regex("""IV=0[xX]([0-9a-fA-F]+)""").find(line)?.groupValues?.get(1)
    return HlsKeyInfo(playlistUri.resolve(rawUri).toString(), iv)
}

internal fun buildIv(ivHex: String?, mediaSequence: Long): ByteArray {
    if (ivHex != null) {
        val padded = ivHex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i -> padded.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
    return ByteBuffer.allocate(16).putLong(0L).putLong(mediaSequence).array()
}

internal fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return cipher.doFinal(data)
}

object DownloadState {
    val progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    fun set(name: String, p: Int) = progress.update { it + (name to p) }
    fun done(name: String) = progress.update { it - name }

    fun dir(c: Context): File = c.getExternalFilesDir("Movies")!!.apply { mkdirs() }

    fun fileNameFor(title: String, url: String): String {
        val isHls = url.substringBefore('?').endsWith(".m3u8")
        val safe = title.replace(Regex("""[\\/:*?"<>|\s]+"""), "_").take(50) + "_" + (url.hashCode().toUInt().toString(16))
        return safe + if (isHls) ".ts" else ".mp4"
    }

    suspend fun enqueue(app: ReelApp, title: String, url: String, referer: String?) {
        val name = fileNameFor(title, url)
        app.db.downloadDao().upsert(DownloadTask(name, title, url, referer, "RUNNING", 0))
        enqueueWork(app, name, title, url, referer)
    }

    suspend fun resume(app: ReelApp, task: DownloadTask) {
        app.db.downloadDao().updateState(task.fileName, "RUNNING", task.progress, null)
        enqueueWork(app, task.fileName, task.title, task.url, task.referer)
    }

    suspend fun pause(app: ReelApp, fileName: String) {
        WorkManager.getInstance(app).cancelUniqueWork("dl_$fileName")
        app.db.downloadDao().updateState(fileName, "PAUSED", progress.value[fileName] ?: 0, null)
        done(fileName)
    }

    suspend fun remove(app: ReelApp, fileName: String) {
        WorkManager.getInstance(app).cancelUniqueWork("dl_$fileName")
        val d = dir(app)
        File(d, fileName).delete()
        File(d, "$fileName.part").delete()
        File(d, "$fileName.segs").deleteRecursively()
        app.db.downloadDao().delete(fileName)
        done(fileName)
    }

    private fun enqueueWork(c: Context, fileName: String, title: String, url: String, referer: String?) {
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("fileName" to fileName, "title" to title, "url" to url, "referer" to referer))
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork("dl_$fileName", ExistingWorkPolicy.REPLACE, req)
    }

    suspend fun exportToMovies(c: Context, file: File): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists()) { "文件不存在" }
            val mime = if (file.name.endsWith(".ts")) "video/mp2t" else "video/mp4"
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Video.Media.MIME_TYPE, mime)
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Reelbox")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val resolver = c.contentResolver
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建媒体库条目")
                resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                    ?: error("无法写入媒体库")
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "已导出到系统相册 Movies/Reelbox"
            } else {
                @Suppress("DEPRECATION")
                val pubDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Reelbox").apply { mkdirs() }
                val dest = File(pubDir, file.name)
                file.copyTo(dest, overwrite = true)
                "已导出到 ${dest.absolutePath}"
            }
        }
    }
}

class DownloadWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val url = inputData.getString("url") ?: return Result.failure()
        val title = inputData.getString("title") ?: "video"
        val referer = inputData.getString("referer")
        val name = inputData.getString("fileName") ?: DownloadState.fileNameFor(title, url)
        val dao = (applicationContext as ReelApp).db.downloadDao()
        val out = File(DownloadState.dir(applicationContext), name)
        val isHls = url.substringBefore('?').endsWith(".m3u8")
        setForeground(foreground(title))
        DownloadState.set(name, 0)
        return try {
            if (isHls) hls(url, out, name, referer, dao) else file(url, out, name, referer, dao)
            dao.updateState(name, "COMPLETED", 100, null)
            Result.success()
        } catch (e: CancellationException) {
            if (dao.get(name)?.status != "PAUSED") dao.updateState(name, "PAUSED", DownloadState.progress.value[name] ?: 0, null)
            throw e
        } catch (e: Exception) {
            dao.updateState(name, "FAILED", DownloadState.progress.value[name] ?: 0, e.message)
            Result.failure()
        } finally {
            DownloadState.done(name)
        }
    }

    private suspend fun file(
        url: String,
        out: File,
        name: String,
        referer: String?,
        dao: com.reelbox.data.DownloadDao,
    ) = withContext(Dispatchers.IO) {
        val part = File(out.parentFile, "$name.part")
        val existing = if (part.exists()) part.length() else 0L
        val reqBuilder = Http.request(url, referer).newBuilder()
        if (existing > 0L) reqBuilder.header("Range", "bytes=$existing-")
        Http.client.newCall(reqBuilder.build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            val append = r.code == 206 && existing > 0L
            val contentLen = r.body!!.contentLength()
            val total = if (contentLen > 0) (if (append) existing + contentLen else contentLen) else -1L
            var done = if (append) existing else 0L
            r.body!!.byteStream().use { ins ->
                FileOutputStream(part, append).buffered().use { os ->
                    val buf = ByteArray(64 * 1024)
                    var lastReport = 0
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n); done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt().coerceIn(0, 99)
                            DownloadState.set(name, pct)
                            if (pct - lastReport >= 5) {
                                lastReport = pct
                                dao.updateState(name, "RUNNING", pct, null)
                            }
                        }
                    }
                }
            }
        }
        if (out.exists()) out.delete()
        check(part.renameTo(out)) { "重命名文件失败" }
    }

    /** HLS 下载：选最高码率，支持 AES-128 解密与按分片断点续传。 */
    private suspend fun hls(
        url: String,
        out: File,
        name: String,
        referer: String?,
        dao: com.reelbox.data.DownloadDao,
    ) {
        var playlistUrl = url
        var text = Http.get(url, referer)
        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lines()
            var best = -1L
            var uri: String? = null
            for (i in lines.indices) {
                if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
                val bw = Regex("""BANDWIDTH=(\d+)""").find(lines[i])?.groupValues?.get(1)?.toLong() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                if (next != null && bw > best) { best = bw; uri = next.trim() }
            }
            playlistUrl = URI(url).resolve(uri ?: error("空的主播放列表")).toString()
            text = Http.get(playlistUrl, referer)
        }

        val playlistUri = URI(playlistUrl)
        var mediaSeq = 0L
        var currentKey: HlsKeyInfo? = null
        val keyCache = mutableMapOf<String, ByteArray>()
        data class Seg(val idx: Int, val seq: Long, val url: String, val key: HlsKeyInfo?)

        val segs = mutableListOf<Seg>()
        var seqCounter = 0L
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    seqCounter = mediaSeq
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    currentKey = parseHlsKey(line, playlistUri)
                }
                !line.startsWith("#") -> {
                    segs.add(Seg(segs.size, seqCounter++, playlistUri.resolve(line).toString(), currentKey))
                }
            }
        }
        require(segs.isNotEmpty()) { "没有分片" }

        for (k in segs.mapNotNull { it.key?.uri }.distinct()) {
            keyCache[k] = retry(3) { Http.bytes(k, referer) }
        }

        val segDir = File(out.parentFile, "$name.segs").apply { mkdirs() }
        var done = segs.count { File(segDir, "seg_${it.idx}.ts").exists() }
        if (done > 0) DownloadState.set(name, done * 100 / segs.size)

        val pending = segs.filter { !File(segDir, "seg_${it.idx}.ts").exists() }
        withContext(Dispatchers.IO) {
            for (chunk in pending.chunked(4)) {
                chunk.map { seg ->
                    async {
                        val rawBytes = retry(3) { Http.bytes(seg.url, referer) }
                        val finalBytes = seg.key?.let { k ->
                            decryptAes128(rawBytes, keyCache.getValue(k.uri), buildIv(k.ivHex, seg.seq))
                        } ?: rawBytes
                        val tmp = File(segDir, "seg_${seg.idx}.tmp")
                        tmp.writeBytes(finalBytes)
                        tmp.renameTo(File(segDir, "seg_${seg.idx}.ts"))
                    }
                }.awaitAll()
                done += chunk.size
                val pct = (done * 100 / segs.size).coerceIn(0, 99)
                DownloadState.set(name, pct)
                dao.updateState(name, "RUNNING", pct, null)
            }

            val part = File(out.parentFile, "$name.part")
            part.outputStream().buffered().use { os ->
                for (seg in segs) {
                    File(segDir, "seg_${seg.idx}.ts").inputStream().use { it.copyTo(os) }
                }
            }
            if (out.exists()) out.delete()
            check(part.renameTo(out)) { "合并分片失败" }
            segDir.deleteRecursively()
        }
    }

    private suspend fun <T> retry(times: Int, block: suspend () -> T): T {
        var last: Exception? = null
        for (i in 1..times) {
            try { return block() } catch (e: CancellationException) { throw e } catch (e: Exception) { last = e; delay(500L * i) }
        }
        throw last!!
    }

    private fun foreground(title: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("dl", "下载", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, "dl")
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("正在下载").setContentText(title)
            .setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(1, n)
    }
}
