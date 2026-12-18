package com.reelbox.source

import org.jsoup.Jsoup
import java.net.URLEncoder

class XVideosSource : VideoSource {
    override val id = "xvideos"
    override val name = "XVideos"

    override suspend fun list(baseUrl: String, page: Int) = parse(baseUrl, Http.get("$baseUrl/new/$page"))

    override suspend fun search(baseUrl: String, keyword: String, page: Int) =
        parse(baseUrl, Http.get("$baseUrl/?k=${URLEncoder.encode(keyword, "UTF-8")}&p=${maxOf(page - 1, 0)}"))

    internal fun parse(baseUrl: String, html: String): List<VideoItem> =
        Jsoup.parse(html, baseUrl).select("div.thumb-block").mapNotNull { el ->
            val a = el.selectFirst("p.title a") ?: return@mapNotNull null
            val img = el.selectFirst("img")
            VideoItem(
                title = a.attr("title").ifBlank { a.text() },
                pageUrl = a.absUrl("href"),
                cover = img?.attr("data-src")?.takeIf { it.startsWith("http") },
            )
        }

    override suspend fun resolvePlayUrl(baseUrl: String, pageUrl: String): String {
        return extractPlayUrl(Http.get(pageUrl, baseUrl))
    }

    internal fun extractPlayUrl(html: String): String {
        fun find(fn: String) = Regex("""$fn\('([^']+)'\)""").find(html)?.groupValues?.get(1)
        return find("setVideoHLS") ?: find("setVideoUrlHigh") ?: find("setVideoUrlLow")
            ?: error("未解析到播放地址，页面结构可能已变化")
    }
}
