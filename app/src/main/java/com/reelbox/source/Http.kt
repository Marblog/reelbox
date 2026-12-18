package com.reelbox.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    fun request(url: String, referer: String?): Request {
        val b = Request.Builder().url(url).header("User-Agent", UA)
        referer?.let { b.header("Referer", it) }
        return b.build()
    }

    suspend fun get(url: String, referer: String? = null): String = withContext(Dispatchers.IO) {
        client.newCall(request(url, referer)).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code}" }
            it.body!!.string()
        }
    }

    suspend fun bytes(url: String, referer: String? = null): ByteArray = withContext(Dispatchers.IO) {
        client.newCall(request(url, referer)).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code}" }
            it.body!!.bytes()
        }
    }
}
