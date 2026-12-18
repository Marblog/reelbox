package com.reelbox

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.reelbox.source.Http

/** 打开 WebView 让用户手动通过人机验证；完成后 Cookie 会被 OkHttp 复用。 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ChallengeScreen(url: String, onDone: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp)) {
            Text("请在下方完成验证，通过后点“完成”", Modifier.weight(1f))
            TextButton({ CookieManager.getInstance().flush(); onDone() }) { Text("完成") }
        }
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = Http.UA // 必须与 OkHttp 一致，Cookie 才有效
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = WebViewClient()
                    loadUrl(url)
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}
