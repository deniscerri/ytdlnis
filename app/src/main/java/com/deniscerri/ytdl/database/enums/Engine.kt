package com.deniscerri.ytdl.database.enums

import android.content.SharedPreferences
import androidx.annotation.StringRes
import com.deniscerri.ytdl.R

/**
 * Which downloader handles an item. Stored by name, so never rename the constants.
 * [downloadTypes] are the download card's tabs in order, [defaultType] what a type the engine can't do falls back to,
 * [lastCommandKey] the preference holding the last command typed in its Command tab,
 * and [hasResultDetails] whether tapping a result opens the details sheet (with its player) or straight the download card.
 */
enum class Engine(
    @StringRes val label: Int,
    val downloadTypes: List<DownloadType>,
    val defaultType: DownloadType,
    val lastCommandKey: String,
    val hasResultDetails: Boolean
) {
    ytdlp(R.string.ytdlp, listOf(DownloadType.audio, DownloadType.video, DownloadType.command), DownloadType.video, "lastCommandTemplateUsed", true),
    gallerydl(R.string.gallerydl, listOf(DownloadType.gallery, DownloadType.command), DownloadType.gallery, "lastGalleryDlCommandUsed", false);

    companion object {
        fun preferred(prefs: SharedPreferences): Engine =
            entries.firstOrNull { it.name == prefs.getString("preferred_download_engine", ytdlp.name) } ?: ytdlp
    }
}
