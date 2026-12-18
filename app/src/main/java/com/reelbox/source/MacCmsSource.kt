package com.reelbox.source

import org.json.JSONObject
import java.net.URLEncoder

/**
 * 通用 MacCMS 采集接口解析器。站点地址填站点根地址（如 https://example.com），
 * 请求 {base}/api.php/provide/vod/?ac=detail。返回 JSON，播放地址直接在 vod_play_url 中。
 */
class MacCmsSource : VideoSource {
    override val id = "maccms"
    override val name = "MacCMS 采集站"

    override suspend fun list(baseUrl: String, page: Int) = fetch("$baseUrl/api.php/provide/vod/?ac=detail&pg=$page")

    override suspend fun search(baseUrl: String, keyword: String, page: Int) =
        fetch("$baseUrl/api.php/provide/vod/?ac=detail&pg=$page&wd=${URLEncoder.encode(keyword, "UTF-8")}")

    private suspend fun fetch(url: String): List<VideoItem> {
        val arr = JSONObject(Http.get(url)).optJSONArray("list") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val play = pickUrl(o.optString("vod_play_url")) ?: return@mapNotNull null
            VideoItem(o.optString("vod_name"), play, o.optString("vod_pic").takeIf { it.startsWith("http") })
        }
    }

    /** vod_play_url 格式：线路1名$$$线路2 ；线路内 集名$地址#集名$地址。优先 m3u8。 */
    internal fun pickUrl(raw: String): String? {
        val urls = raw.split("$$$").flatMap { line -> line.split("#").mapNotNull { it.substringAfter("$", "").ifBlank { null } } }
            .filter { it.startsWith("http") }
        return urls.firstOrNull { it.substringBefore('?').endsWith(".m3u8") } ?: urls.firstOrNull()
    }

    override suspend fun resolvePlayUrl(baseUrl: String, pageUrl: String) = pageUrl
}
