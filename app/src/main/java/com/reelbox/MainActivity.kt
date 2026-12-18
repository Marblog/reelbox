package com.reelbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.reelbox.data.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = SiteRepository(AppDb.create(this).siteAddressDao())
        setContent { MaterialTheme { SiteScreen(repo, "demo") } }
    }
}

@Composable
fun SiteScreen(repo: SiteRepository, siteId: String) {
    val list by repo.observe(siteId).collectAsState(emptyList())
    var input by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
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
