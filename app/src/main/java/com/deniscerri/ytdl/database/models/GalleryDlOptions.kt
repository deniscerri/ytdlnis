package com.deniscerri.ytdl.database.models

import kotlinx.parcelize.Parcelize

/**
 * What the user picked in the gallery card. Every field has a default so Gson uses the no-arg
 * constructor and older stored JSON missing newer fields still gets sane values.
 */
@Parcelize
data class GalleryDlOptions(
    /** gallery-dl --range syntax, e.g. "1-5,8". Blank = everything. */
    var range: String = "",
    /** Subset of FILE_TYPES. Empty = all types. */
    var fileTypes: List<String> = listOf(),
    /** One of LAYOUTS. */
    var layout: String = LAYOUT_DEFAULT,
    /** "", "zip" or "cbz". */
    var bundle: String = "",
    /** --write-metadata: a JSON file per downloaded file. */
    var writeMetadata: Boolean = false,
    /** Files the user selected, for "12 / 40" progress. 0 = unknown. */
    var expectedFiles: Int = 0
) : EngineOptions {
    companion object {
        const val TYPE_IMAGE = "image"
        const val TYPE_VIDEO = "video"
        const val TYPE_ANIMATED = "animated"
        val FILE_TYPES = listOf(TYPE_IMAGE, TYPE_VIDEO, TYPE_ANIMATED)

        const val LAYOUT_DEFAULT = "default"  // gallery-dl's own folders, per site and usually per author
        const val LAYOUT_FLAT = "flat"
        const val LAYOUT_POST = "post"  // one folder per download item, named after its title
        val LAYOUTS = listOf(LAYOUT_DEFAULT, LAYOUT_FLAT, LAYOUT_POST)

        val EXTENSIONS = mapOf(
            TYPE_IMAGE to listOf("jpg", "jpeg", "png", "webp", "avif", "bmp", "heic", "jxl", "tif", "tiff"),
            TYPE_VIDEO to listOf("mp4", "webm", "mkv", "mov", "m4v"),
            TYPE_ANIMATED to listOf("gif", "zip", "apng")  // pixiv ugoira arrives as zip
        )
    }
}
