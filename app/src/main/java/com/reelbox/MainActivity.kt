package com.reelbox

import android.os.Bundle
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

@Composable
fun Root(app: ReelApp) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var sourceId by remember { mutableStateOf(Sources.all.first().id) }
    var playUrl by remember { mutableStateOf<String?>(null) }
    var playError by remember { mutableStateOf<String?>(null) }
    var challengeUrl by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    fun fail(prefix: String, e: Throwable) { if (e is ChallengeException) challengeUrl = e.url else playError = "$prefix${e.message}" }
    val lib = app.db.libraryDao()

    /** 解析并播放，同时写入历史。 */
    fun play(siteId: String, item: VideoItem) = scope.launch {
        runCatching {
            val base = app.repo.activeUrl(siteId) ?: error("尚未设置该站点的地址")
            Sources.byId(siteId).resolvePlayUrl(base, item.pageUrl)
        }.onSuccess {
            lib.addHistory(History(item.pageUrl, siteId, item.title, item.cover, System.currentTimeMillis()))
            playUrl = it
        }.onFailure { fail("解析失败：", it) }
    }
    fun download(siteId: String, item: VideoItem) = scope.launch {
        runCatching {
            val base = app.repo.activeUrl(siteId) ?: error("尚未设置该站点的地址")
            Sources.byId(siteId).resolvePlayUrl(base, item.pageUrl)
        }.onSuccess {
            DownloadState.enqueue(ctx, item.title, it, null)
            Toast.makeText(ctx, "已加入下载", Toast.LENGTH_SHORT).show()
        }.onFailure { fail("下载解析失败：", it) }
    }

    BackHandler(playUrl != null) { playUrl = null }

    Scaffold(bottomBar = {
        if (playUrl == null) NavigationBar {
            tabs.forEachIndexed { i, t -> NavigationBarItem(tab == i, { tab = i }, icon = {}, label = { Text(t) }) }
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (challengeUrl != null) {
                ChallengeScreen(challengeUrl!!) { challengeUrl = null; reloadKey++ }
            } else if (playUrl != null) {
                PlayerScreen(playUrl!!, onError = { playError = "播放失败（$it），地址可能已失效" }, Modifier.fillMaxSize())
            } else when (tab) {
                0 -> HomeScreen(app, sourceId, { sourceId = it }, { s, i -> play(s, i) }, { s, i -> download(s, i) }, lib, scope, reloadKey) { challengeUrl = it }
                1 -> FavoriteScreen(lib, { s, i -> play(s, i) }, scope)
                2 -> HistoryScreen(lib, { s, i -> play(s, i) }, scope)
                3 -> DownloadScreen { playUrl = it }
                else -> SiteScreen(app.repo, sourceId)
            }
        }
    }

    playError?.let { msg ->
        AlertDialog(
            onDismissRequest = { playError = null },
            title = { Text("出错了") },
            text = { Text("$msg\n\n如果是连接问题，请到“地址”页更换站点地址。") },
            confirmButton = { TextButton({ playError = null; playUrl = null; tab = 4 }) { Text("更换地址") } },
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
    app: ReelApp, sourceId: String, onSource: (String) -> Unit,
    onPlay: (String, VideoItem) -> Unit, onDownload: (String, VideoItem) -> Unit,
    lib: LibraryDao, scope: CoroutineScope, reloadKey: Int, onChallenge: (String) -> Unit,
) {
    val source = Sources.byId(sourceId)
    var items by remember(sourceId) { mutableStateOf<List<VideoItem>>(emptyList()) }
    var page by remember(sourceId) { mutableIntStateOf(0) }
    var query by remember(sourceId) { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember(sourceId) { mutableStateOf(true) }
    var error by remember(sourceId) { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }

    fun loadNext() {
        if (loading || !hasMore) return
        scope.launch {
            val base = app.repo.activeUrl(source.id)
            if (base == null) { error = "尚未设置“${source.name}”的地址，请到“地址”页添加"; return@launch }
            loading = true; error = null
            val next = page + 1
            runCatching { if (query.isBlank()) source.list(base, next) else source.search(base, query, next) }
                .onSuccess { r ->
                    val known = items.map { it.pageUrl }.toSet()
                    val fresh = r.filter { it.pageUrl !in known }
                    if (fresh.isEmpty()) hasMore = false
                    items = items + fresh; page = next
                }
                .onFailure {
                    if (it is ChallengeException) { error = "需要人机验证"; onChallenge(it.url) }
                    else error = "无法连接或解析失败：${it.message}。请检查或更换地址"
                }
            loading = false
        }
    }
    fun reset(q: String) { query = q; items = emptyList(); page = 0; hasMore = true; loadNext() }

    LaunchedEffect(sourceId, reloadKey) { if (items.isEmpty()) loadNext() }
    val gridState = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf { (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= items.size - 4 && items.isNotEmpty() }
    }
    LaunchedEffect(nearEnd) { if (nearEnd) loadNext() }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row {
            Box {
                TextButton({ menu = true }) { Text(source.name) }
                DropdownMenu(menu, { menu = false }) {
                    Sources.all.forEach { s -> DropdownMenuItem({ Text(s.name) }, { menu = false; onSource(s.id) }) }
                }
            }
            OutlinedTextField(keyword, { keyword = it }, Modifier.weight(1f), singleLine = true, label = { Text("搜索") })
            TextButton({ reset(keyword) }) { Text("搜索") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyVerticalGrid(GridCells.Fixed(2), state = gridState) {
            itemsIndexed(items) { _, v ->
                VideoCard(v, source.id, lib, scope, { onPlay(source.id, v) }, { onDownload(source.id, v) })
            }
        }
    }
}

@Composable
fun FavoriteScreen(lib: LibraryDao, onPlay: (String, VideoItem) -> Unit, scope: CoroutineScope) {
    val list by lib.favorites().collectAsState(emptyList())
    LibraryList("暂无收藏", list.map { Triple(it.siteId, VideoItem(it.title, it.pageUrl, it.cover), "取消收藏") }, onPlay) {
        scope.launch { lib.removeFavorite(it.pageUrl) }
    }
}

@Composable
fun HistoryScreen(lib: LibraryDao, onPlay: (String, VideoItem) -> Unit, scope: CoroutineScope) {
    val list by lib.history().collectAsState(emptyList())
    Column {
        TextButton({ scope.launch { lib.clearHistory() } }) { Text("清空历史") }
        LibraryList("暂无历史", list.map { Triple(it.siteId, VideoItem(it.title, it.pageUrl, it.cover), "") }, onPlay, null)
    }
}

@Composable
fun LibraryList(
    empty: String, rows: List<Triple<String, VideoItem, String>>,
    onPlay: (String, VideoItem) -> Unit, onAction: ((VideoItem) -> Unit)?,
) {
    if (rows.isEmpty()) { Text(empty, Modifier.padding(16.dp)); return }
    LazyColumn {
        items(rows) { (site, item, action) ->
            Row(Modifier.fillMaxWidth().clickable { onPlay(site, item) }.padding(8.dp)) {
                AsyncImage(item.cover, null, Modifier.width(120.dp).aspectRatio(16f / 9), contentScale = ContentScale.Crop)
                Text(item.title, Modifier.weight(1f).padding(start = 8.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (onAction != null && action.isNotEmpty()) TextButton({ onAction(item) }) { Text(action) }
            }
        }
    }
}

@Composable
fun DownloadScreen(onPlay: (String) -> Unit) {
    val ctx = LocalContext.current
    val progress by DownloadState.progress.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val files = remember(progress.keys, tick) {
        DownloadState.dir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList<File>()
    }
    if (files.isEmpty()) { Text("暂无下载", Modifier.padding(16.dp)); return }
    LazyColumn {
        items(files) { f ->
            val p = progress[f.name]
            Row(Modifier.fillMaxWidth().clickable(enabled = p == null) { onPlay(f.toURI().toString()) }.padding(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (p != null) { LinearProgressIndicator(progress = { p / 100f }, Modifier.fillMaxWidth()); Text("下载中 $p%") }
                    else Text("${f.length() / 1024 / 1024} MB", style = MaterialTheme.typography.bodySmall)
                }
                if (p == null) TextButton({ f.delete(); tick++ }) { Text("删除") }
            }
        }
    }
}

@Composable
fun SiteScreen(repo: SiteRepository, siteId: String) {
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
        LazyColumn { items(list) { a ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text((if (a.isActive) "● " else "○ ") + a.baseUrl, Modifier.weight(1f))
                TextButton({ scope.launch { repo.setActive(siteId, a.id) } }) { Text("使用") }
                TextButton({ scope.launch { repo.remove(a) } }) { Text("删除") }
            }
        } }
    }
}

