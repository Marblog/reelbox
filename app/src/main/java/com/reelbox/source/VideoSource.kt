package com.reelbox.source

data class VideoItem(val title: String, val pageUrl: String, val cover: String?)

/** 每个站点实现一个解析器；baseUrl 来自数据库中用户保存的当前地址。 */
interface VideoSource {
    val id: String
    val name: String
    suspend fun list(baseUrl: String, page: Int): List<VideoItem>
    suspend fun search(baseUrl: String, keyword: String, page: Int): List<VideoItem>
    /** 解析出最终可播放地址（mp4 或 m3u8）。 */
    suspend fun resolvePlayUrl(baseUrl: String, pageUrl: String): String
}
