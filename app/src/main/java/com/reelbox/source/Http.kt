package com.reelbox.source

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 站点要求人机验证时抛出，界面应打开 WebView 让用户手动完成。 */
class ChallengeException(val url: String) : Exception("该站点需要人机验证")

/** 与 WebView 共用 Cookie：用户在 WebView 里通过验证后，OkHttp 自动带上 Cookie。 */
private object WebCookieJar : CookieJar {
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val cm = CookieManager.getInstance()
        cookies.forEach { cm.setCookie(url.toString(), it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        CookieManager.getInstance().getCookie(url.toString())
            ?.split("; ")?.mapNotNull { Cookie.parse(url, it) } ?: emptyList()
}

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(WebCookieJar)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    fun request(url: String, referer: String?): Request {
        val b = Request.Builder().url(url).header("User-Agent", UA)
        referer?.let { b.header("Referer", it) }
        return b.build()
    }

    private val markers = listOf("Just a moment", "cf-chl", "challenge-platform", "g-recaptcha", "hcaptcha", "cf-turnstile")

    internal fun isChallenge(code: Int, headers: Headers, body: String): Boolean {
        if (code != 403 && code != 503 && code != 429) return false
        if (headers["cf-mitigated"] == "challenge") return true
        return markers.any { body.contains(it, ignoreCase = true) }
    }

    suspend fun get(url: String, referer: String? = null): String = withContext(Dispatchers.IO) {
        client.newCall(request(url, referer)).execute().use {
            val body = it.body!!.string()
            if (!it.isSuccessful) {
                if (isChallenge(it.code, it.headers, body)) throw ChallengeException(url)
                error("HTTP ${it.code}")
            }
            body
        }
    }

    suspend fun bytes(url: String, referer: String? = null): ByteArray = withContext(Dispatchers.IO) {
        client.newCall(request(url, referer)).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code}" }
            it.body!!.bytes()
        }
    }
}
