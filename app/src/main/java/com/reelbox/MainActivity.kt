package com.reelbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.reelbox.data.*
import com.reelbox.source.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = SiteRepository(AppDb.create(this).siteAddressDao())
        setContent { MaterialTheme { App(repo) } }
    }
}

private enum class Page { Home, Sites }

@Composable
fun App(repo: SiteRepository) {
    val source = Sources.all.first()
    var page by remember { mutableStateOf(Page.Home) }
    var playUrl by remember { mutableStateOf<String?>(null) }
    BackHandler(playUrl != null || page != Page.Home) { if (playUrl != null) playUrl = null else page = Page.Home }
    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        when {
            playUrl != null -> PlayerScreen(playUrl!!, Modifier.fillMaxSize())
            page == Page.Sites -> SiteScreen(repo, source.id)
            else -> HomeScreen(repo, source, onSites = { page = Page.Sites }, onPlay = { playUrl = it })
        }
    }
}

@Composable
fun HomeScreen(repo: SiteRepository, source: VideoSource, onSites: () -> Unit, onPlay: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var keyword by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var needAddress by remember { mutableStateOf(false) }

    fun load(search: Boolean) = scope.launch {
        val base = repo.activeUrl(source.id)
        if (base == null) { needAddress = true; return@launch }
        loading = true; error = null; needAddress = false
        runCatching { if (search && keyword.isNotBlank()) source.search(base, keyword, 1) else source.list(base, 1) }
            .onSuccess { items = it }
            .onFailure { error = "无法连接或解析失败：${it.message}。请检查或更换地址"; needAddress = true }
        loading = false
    }
    LaunchedEffect(Unit) { load(false) }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row {
            OutlinedTextField(keyword, { keyword = it }, Modifier.weight(1f), singleLine = true, label = { Text("搜索") })
            TextButton({ load(true) }) { Text("搜索") }
            TextButton(onSites) { Text("地址") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (needAddress && error == null) Text("尚未设置站点地址，请点击“地址”添加")
        LazyVerticalGrid(GridCells.Fixed(2)) {
            items(items) { v ->
                Column(Modifier.padding(4.dp).clickable {
                    scope.launch {
                        runCatching { source.resolvePlayUrl(repo.activeUrl(source.id)!!, v.pageUrl) }
                            .onSuccess(onPlay).onFailure { error = "播放地址解析失败：${it.message}" }
                    }
                }) {
                    AsyncImage(v.cover, null, Modifier.fillMaxWidth().aspectRatio(16f / 9), contentScale = ContentScale.Crop)
                    Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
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
        Text("站点地址管理", style = MaterialTheme.typography.titleLarge)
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
