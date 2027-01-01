package com.deniscerri.ytdl.database.models

import com.deniscerri.ytdl.database.enums.DownloadType

/** What makes two downloads in the same queue tab duplicates */
data class DownloadDuplicateCandidate(
    val id: Long,
    val status: String,
    val url: String,
    val type: DownloadType,
    val format: Format,
    val container: String,
    val downloadSections: String,
    val extraCommands: String,
    val downloadStartTime: Long
)

/** All copies except the first one. Of the format only the id counts, its urls and sizes change between fetches */
fun List<DownloadDuplicateCandidate>.duplicateIDs() : List<Long> {
    val seen = hashSetOf<DownloadDuplicateCandidate>()
    return filterNot { seen.add(it.copy(id = 0, format = Format(it.format.format_id))) }.map { it.id }
}
