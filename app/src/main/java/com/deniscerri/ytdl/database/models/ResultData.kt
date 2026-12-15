package com.deniscerri.ytdl.database.models

import com.deniscerri.ytdl.database.enums.Engine
import com.google.gson.Gson

/** Engine-specific details kept as JSON in ResultItem.engineData, parsed only when a card needs them. */
sealed interface ResultData

data class GalleryFile(
    val url: String = "",
    val ext: String = "",
    val width: Int = 0,
    val height: Int = 0,
    /** 1-based position, the index gallery-dl's --range uses. */
    val num: Int = 0
) {
    val type: String get() = GalleryDlOptions.EXTENSIONS.entries.firstOrNull { ext.lowercase() in it.value }?.key
        ?: GalleryDlOptions.TYPE_IMAGE
}

data class GalleryDlData(
    val category: String = "",
    val subcategory: String = "",
    val files: List<GalleryFile> = listOf(),
    /** true when extraction stopped at the preview limit, so more files exist than are listed. */
    val truncated: Boolean = false
) : ResultData

private val gson = Gson()

/** null for yt-dlp results until their details move into data too. */
fun ResultItem.parseData(): ResultData? = when (engine) {
    Engine.gallerydl -> engineData.takeIf { it.isNotBlank() }?.let { gson.fromJson(it, GalleryDlData::class.java) }
    Engine.ytdlp -> null
}

fun GalleryDlData.toJson(): String = gson.toJson(this)
