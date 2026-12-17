package com.deniscerri.ytdl.database.models

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class AudioPreferences(
    var embedThumb: Boolean = true,
    var cropThumb: Boolean? = null,
    var splitByChapters: Boolean = false,
    var sponsorBlockFilters: ArrayList<String> = arrayListOf(),
    var bitrate: String = "",
    var embedLyrics: Boolean = false,
    var saveLrc: Boolean = false,
    /** LyricsProvider key of [lyricsId] */
    var lyricsProvider: String = "",
    /** provider's id of the lyrics picked by the user, blank = match automatically. */
    var lyricsId: String = "",
    /** milliseconds added to synced lyrics timestamps */
    var lyricsOffset: Long = 0,
    /** ffmpeg tag name to value, see MetadataTag */
    var metadataTags: HashMap<String, String> = hashMapOf(),
    var createPlaylistM3u: Boolean = false
) : Parcelable
