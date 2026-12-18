package com.reelbox.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 保存前先测连通性；连不上返回错误信息，由界面提示用户更换地址。 */
class SiteRepository(private val dao: SiteAddressDao) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    fun observe(siteId: String) = dao.observe(siteId)
    suspend fun activeUrl(siteId: String) = dao.active(siteId)?.baseUrl

    suspend fun check(url: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).head().build()).execute().use {
                check(it.code < 500) { "服务器返回 ${it.code}" }
            }
        }
    }

    suspend fun add(siteId: String, url: String): Result<Unit> {
        val u = url.trim().let { if (it.startsWith("http")) it else "https://$it" }
        return check(u).onSuccess {
            val id = dao.insert(SiteAddress(siteId = siteId, baseUrl = u.trimEnd('/'), lastStatus = "OK", lastCheckTime = System.currentTimeMillis()))
            dao.setActive(siteId, id)
        }
    }
    /** 当前地址不可用时，依次尝试该站点的备用地址，成功则切换为当前地址。 */
    suspend fun failover(siteId: String): Boolean {
        for (a in dao.others(siteId)) {
            if (check(a.baseUrl).isSuccess) { dao.setActive(siteId, a.id); return true }
        }
        return false
    }
    suspend fun setActive(siteId: String, id: Long) = dao.setActive(siteId, id)
    suspend fun remove(a: SiteAddress) = dao.delete(a)
}
