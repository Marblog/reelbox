package com.reelbox

import android.os.Bundle
import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import com.reelbox.data.*
import com.reelbox.source.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        val app = application as ReelApp
        setContent { MaterialTheme { Root(app) } }
    }
}

private val tabs = listOf("首页", "收藏", "历史", "下载", "地址")

private data class ActivePlayback(val url: String, val pageUrl: String?, val initialPosMs: Long)

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

@Composable
fun Root(app: ReelApp) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(app) } })
    val hs by vm.state.collectAsState()
    val sourceId = hs.sourceId
    var playback by remember { mutableStateOf<ActivePlayback?>(null) }
    var playError by remember { mutableStateOf<String?>(null) }
    var challengeUrl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hs.challenge) { hs.challenge?.let { challengeUrl = it } }
    fun fail(prefix: String, e: Throwable) {
        if (e is ChallengeException) challengeUrl = e.url else playError = "$prefix${e.message}"
    }
    val lib = app.db.libraryDao()

    /** 解析并播放，同时读取/写入历史与进度。 */
    fun play(siteId: String, item: VideoItem) = scope.launch {
        runCatching {
            val base = app.repo.activeUrl(siteId) ?: error("尚未设置该站点的地址")
            Sources.byId(siteId).resolvePlayUrl(base, item.pageUrl)
        }.onSuccess { resolvedUrl ->
            val old = lib.getHistory(item.pageUrl)
            val resumePos = old?.positionMs?.takeIf { it > 3000L && (old.durationMs == 0L || it < old.durationMs - 5000L) } ?: 0L
            lib.addHistory(
                History(
                    pageUrl = item.pageUrl,
                    siteId = siteId,
                    title = item.title,
                    cover = item.cover,
                    time = System.currentTimeMillis(),
                    positionMs = resumePos,
                    durationMs = old?.durationMs ?: 0L,
                )
            )
            playback = ActivePlayback(resolvedUrl, item.pageUrl, resumePos)
        }.onFailure { fail("解析失败：", it) }
    }

    fun download(siteId: String, item: VideoItem) = scope.launch {
        runCatching {
            val base = app.repo.activeUrl(siteId) ?: error("尚未设置该站点的地址")
            Sources.byId(siteId).resolvePlayUrl(base, item.pageUrl)
        }.onSuccess {
            DownloadState.enqueue(app, item.title, it, null)
            Toast.makeText(ctx, "已加入下载", Toast.LENGTH_SHORT).show()
        }.onFailure { fail("下载解析失败：", it) }
    }

    BackHandler(playback != null) { playback = null }

    Scaffold(bottomBar = {
        if (playback == null) NavigationBar {
            tabs.forEachIndexed { i, t -> NavigationBarItem(tab == i, { tab = i }, icon = {}, label = { Text(t) }) }
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val cur = playback
            if (challengeUrl != null) {
                ChallengeScreen(challengeUrl!!) { challengeUrl = null; vm.consumeChallenge() }
            } else if (cur != null) {
                PlayerScreen(
                    url = cur.url,
                    initialPositionMs = cur.initialPosMs,
                    onProgress = { pos, dur ->
                        cur.pageUrl?.let { p -> scope.launch { lib.updateProgress(p, pos, dur) } }
                    },
                    onError = { playError = "播放失败（$it），地址可能已失效" },
                    modifier = Modifier.fillMaxSize(),
                )
            } else when (tab) {
                0 -> HomeScreen(vm, hs, { s, i -> play(s, i) }, { s, i -> download(s, i) }, lib, scope)
                1 -> FavoriteScreen(lib, { s, i -> play(s, i) }, scope)
                2 -> HistoryScreen(lib, { s, i -> play(s, i) }, scope)
                3 -> DownloadScreen(app, scope) { localUrl -> playback = ActivePlayback(localUrl, null, 0L) }
                else -> SiteScreen(app.repo, sourceId)
            }
        }
    }

    playError?.let { msg ->
        AlertDialog(
            onDismissRequest = { playError = null },
            title = { Text("出错了") },
            text = { Text("$msg\n\n如果是连接问题，请到“地址”页更换站点地址。") },
            confirmButton = { TextButton({ playError = null; playback = null; tab = 4 }) { Text("更换地址") } },
            dismissButton = { TextButton({ playError = null }) { Text("关闭") } },
        )
    }
}

@Composable
fun VideoCard(
    item: VideoItem, siteId: String, lib: LibraryDao, scope: CoroutineScope,
    onPlay: () -> Unit, onDownload: (() -> Unit)?,
) {
    val fav by lib.isFavorite(item.pageUrl).collectAsState(false)
    Column(Modifier.padding(4.dp)) {
        Column(Modifier.clickable(onClick = onPlay)) {
            AsyncImage(item.cover, null, Modifier.fillMaxWidth().aspectRatio(16f / 9), contentScale = ContentScale.Crop)
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        Row {
            TextButton({
                scope.launch {
                    if (fav) lib.removeFavorite(item.pageUrl)
                    else lib.addFavorite(Favorite(item.pageUrl, siteId, item.title, item.cover, System.currentTimeMillis()))
                }
            }) { Text(if (fav) "已收藏" else "收藏") }
            if (onDownload != null) TextButton(onDownload) { Text("下载") }
        }
    }
}

@Composable
fun HomeScreen(
    vm: HomeViewModel, state: HomeState,
    onPlay: (String, VideoItem) -> Unit, onDownload: (String, VideoItem) -> Unit,
    lib: LibraryDao, scope: CoroutineScope,
) {
    val source = Sources.byId(state.sourceId)
    var keyword by remember { mutableStateOf(state.query) }
    var menu by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf { (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= state.items.size - 4 && state.items.isNotEmpty() }
    }
    LaunchedEffect(nearEnd) { if (nearEnd) vm.loadNext() }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row {
            Box {
                TextButton({ menu = true }) { Text(source.name) }
                DropdownMenu(menu, { menu = false }) {
                    Sources.all.forEach { s -> DropdownMenuItem({ Text(s.name) }, { menu = false; keyword = ""; vm.setSource(s.id) }) }
                }
            }
            OutlinedTextField(keyword, { keyword = it }, Modifier.weight(1f), singleLine = true, label = { Text("搜索") })
            TextButton({ vm.search(keyword) }) { Text("搜索") }
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyVerticalGrid(GridCells.Fixed(2), state = gridState) {
            itemsIndexed(state.items) { _, v ->
                VideoCard(v, source.id, lib, scope, { onPlay(source.id, v) }, { onDownload(source.id, v) })
            }
        }
    }
}

@Composable
fun FavoriteScreen(lib: LibraryDao, onPlay: (String, VideoItem) -> Unit, scope: CoroutineScope) {
    val list by lib.favorites().collectAsState(emptyList())
    LibraryList(
        "暂无收藏",
        list.map { LibraryRow(it.siteId, VideoItem(it.title, it.pageUrl, it.cover), "", "取消收藏") },
        onPlay,
    ) { scope.launch { lib.removeFavorite(it.pageUrl) } }
}

@Composable
fun HistoryScreen(lib: LibraryDao, onPlay: (String, VideoItem) -> Unit, scope: CoroutineScope) {
    val list by lib.history().collectAsState(emptyList())
    Column {
        TextButton({ scope.launch { lib.clearHistory() } }) { Text("清空历史") }
        LibraryList(
            "暂无历史",
            list.map {
                val sub = if (it.durationMs > 0L) "已看 ${formatMs(it.positionMs)} / ${formatMs(it.durationMs)}" else ""
                LibraryRow(it.siteId, VideoItem(it.title, it.pageUrl, it.cover), sub, "")
            },
            onPlay,
            null,
        )
    }
}

private data class LibraryRow(val siteId: String, val item: VideoItem, val subtitle: String, val action: String)

@Composable
private fun LibraryList(
    empty: String, rows: List<LibraryRow>,
    onPlay: (String, VideoItem) -> Unit, onAction: ((VideoItem) -> Unit)?,
) {
    if (rows.isEmpty()) { Text(empty, Modifier.padding(16.dp)); return }
    LazyColumn {
        items(rows) { row ->
            Row(Modifier.fillMaxWidth().clickable { onPlay(row.siteId, row.item) }.padding(8.dp)) {
                AsyncImage(row.item.cover, null, Modifier.width(120.dp).aspectRatio(16f / 9), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(row.item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (row.subtitle.isNotEmpty()) {
                        Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
                if (onAction != null && row.action.isNotEmpty()) TextButton({ onAction(row.item) }) { Text(row.action) }
            }
        }
    }
}

@Composable
fun DownloadScreen(app: ReelApp, scope: CoroutineScope, onPlay: (String) -> Unit) {
    val ctx = LocalContext.current
    val tasks by app.db.downloadDao().observeAll().collectAsState(emptyList())
    val liveProgress by DownloadState.progress.collectAsState()
    if (tasks.isEmpty()) { Text("暂无下载", Modifier.padding(16.dp)); return }
    LazyColumn {
        items(tasks, key = { it.fileName }) { t ->
            val file = File(DownloadState.dir(ctx), t.fileName)
            val pct = liveProgress[t.fileName] ?: t.progress
            val isRunning = t.status == "RUNNING" || liveProgress.containsKey(t.fileName)
            val isCompleted = t.status == "COMPLETED" && file.exists()
            Column(
                Modifier.fillMaxWidth()
                    .clickable(enabled = isCompleted) { onPlay(file.toURI().toString()) }
                    .padding(12.dp)
            ) {
                Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                when {
                    isRunning -> {
                        LinearProgressIndicator(progress = { pct / 100f }, Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("下载中 $pct%", style = MaterialTheme.typography.bodySmall)
                            TextButton({ scope.launch { DownloadState.pause(app, t.fileName) } }) { Text("暂停") }
                        }
                    }
                    isCompleted -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${file.length() / 1024 / 1024} MB", style = MaterialTheme.typography.bodySmall)
                            Row {
                                TextButton({
                                    scope.launch {
                                        val msg = DownloadState.exportToMovies(ctx, file).fold({ it }, { "导出失败：${it.message}" })
                                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }) { Text("导出相册") }
                                TextButton({ scope.launch { DownloadState.remove(app, t.fileName) } }) { Text("删除") }
                            }
                        }
                    }
                    else -> {
                        val statusText = if (t.status == "FAILED") "失败：${t.error ?: "未知错误"}" else "已暂停 ($pct%)"
                        Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Row {
                            TextButton({ scope.launch { DownloadState.resume(app, t) } }) {
                                Text(if (t.status == "FAILED") "重试" else "继续")
                            }
                            TextButton({ scope.launch { DownloadState.remove(app, t.fileName) } }) { Text("删除") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SiteScreen(repo: SiteRepository, siteId: String) {
    val ctx = LocalContext.current
    val list by repo.observe(siteId).collectAsState(emptyList())
    var input by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("站点地址管理（${Sources.byId(siteId).name}）", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(input, { input = it }, label = { Text("输入站点地址") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { scope.launch {
            msg = repo.add(siteId, input).fold({ "已保存并设为当前地址" }, { "无法连接：${it.message}，请更换地址" })
        } }) { Text("测试并保存") }
        if (msg.isNotEmpty()) Text(msg)
        LazyColumn(Modifier.weight(1f)) {
            items(list) { a ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text((if (a.isActive) "● " else "○ ") + a.baseUrl, Modifier.weight(1f))
                    TextButton({ scope.launch { repo.setActive(siteId, a.id) } }) { Text("使用") }
                    TextButton({ scope.launch { repo.remove(a) } }) { Text("删除") }
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("应用设置", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val loader = SingletonImageLoader.get(ctx)
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
                Toast.makeText(ctx, "图片缓存已清空", Toast.LENGTH_SHORT).show()
            }) { Text("清图片缓存") }
            OutlinedButton(onClick = {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                Toast.makeText(ctx, "Cookie 已清空", Toast.LENGTH_SHORT).show()
            }) { Text("清 Cookie") }
        }
        Text("下载目录：${DownloadState.dir(ctx).absolutePath}", style = MaterialTheme.typography.bodySmall)
    }
}
