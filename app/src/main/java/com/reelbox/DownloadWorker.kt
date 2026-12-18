package com.reelbox

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.reelbox.source.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI

object DownloadState {
    val progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    fun set(name: String, p: Int) = progress.update { it + (name to p) }
    fun done(name: String) = progress.update { it - name }

    fun dir(c: Context): File = c.getExternalFilesDir("Movies")!!.apply { mkdirs() }

    fun enqueue(c: Context, title: String, url: String, referer: String?) {
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("title" to title, "url" to url, "referer" to referer))
            .build()
        WorkManager.getInstance(c).enqueue(req)
    }
}

class DownloadWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val url = inputData.getString("url") ?: return Result.failure()
        val title = inputData.getString("title") ?: "video"
        val referer = inputData.getString("referer")
        val isHls = url.substringBefore('?').endsWith(".m3u8")
        val safe = title.replace(Regex("""[\\/:*?"<>|\s]+"""), "_").take(50) + "_" + (url.hashCode().toUInt().toString(16))
        val name = safe + if (isHls) ".ts" else ".mp4"
        val out = File(DownloadState.dir(applicationContext), name)
        setForeground(foreground(title))
        DownloadState.set(name, 0)
        return try {
            if (isHls) hls(url, out, name, referer) else file(url, out, name, referer)
            Result.success()
        } catch (e: CancellationException) {
            out.delete(); throw e
        } catch (e: Exception) {
            out.delete(); Result.failure()
        } finally {
            DownloadState.done(name)
        }
    }

    private suspend fun file(url: String, out: File, name: String, referer: String?) = withContext(Dispatchers.IO) {
        Http.client.newCall(Http.request(url, referer)).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            val total = r.body!!.contentLength()
            var done = 0L
            r.body!!.byteStream().use { ins ->
                out.outputStream().buffered().use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n); done += n
                        if (total > 0) DownloadState.set(name, (done * 100 / total).toInt())
                    }
                }
            }
        }
    }

    /** 简单 HLS 下载：选最高码率，顺序下载分片并拼接成 .ts。不支持加密流。 */
    private suspend fun hls(url: String, out: File, name: String, referer: String?) {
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
        require(!text.contains("METHOD=AES")) { "加密 HLS 暂不支持下载" }
        val segs = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { URI(playlistUrl).resolve(it).toString() }
        require(segs.isNotEmpty()) { "没有分片" }
        withContext(Dispatchers.IO) {
            out.outputStream().buffered().use { os ->
                var done = 0
                for (chunk in segs.chunked(4)) { // 4 路并发，按顺序写入
                    val parts = chunk.map { s -> async { retry(3) { Http.bytes(s, referer) } } }.awaitAll()
                    parts.forEach { os.write(it) }
                    done += chunk.size
                    DownloadState.set(name, done * 100 / segs.size)
                }
            }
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
