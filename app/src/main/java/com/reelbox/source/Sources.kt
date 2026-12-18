package com.reelbox.source

object Sources {
    val all: List<VideoSource> = listOf(XVideosSource())
    fun byId(id: String) = all.first { it.id == id }
}
