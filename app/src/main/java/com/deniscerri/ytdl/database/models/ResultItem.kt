package com.deniscerri.ytdl.database.models

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import kotlinx.parcelize.Parcelize

@Entity(tableName = "results")
@Parcelize
data class ResultItem(
    @PrimaryKey(autoGenerate = true)
    var id: Long,
    var url: String,
    var title: String,
    var author: String,
    val duration: String,
    val thumb: String,
    val website: String,
    var playlistTitle: String,
    var formats: List<Format> = emptyList(),
    @ColumnInfo(defaultValue = "")
    var urls: String,
    var chapters: List<ChapterItem>?,
    @ColumnInfo(defaultValue = "")
    var playlistURL: String? = "",
    @ColumnInfo(defaultValue = "")
    var playlistIndex: Int? = null,
    var creationTime: Long = System.currentTimeMillis() / 1000,
    @ColumnInfo(defaultValue = "[]")
    var availableSubtitles: List<String> = listOf(),
    @ColumnInfo(defaultValue = "ytdlp")
    var engine: Engine = Engine.ytdlp,
    /** Details only [engine] understands, as JSON: see ResultData. Read with parseData(), never in list adapters. */
    @ColumnInfo(defaultValue = "")
    var engineData: String = ""
) : Parcelable

/** [sortBy] is title, author or duration; anything else is the order the results were found in. */
fun List<ResultItem>.sortedIDs(sortBy: String, descending: Boolean = false): List<Long> {
    val order: Comparator<ResultItem> = when (sortBy) {
        "title" -> compareBy { it.title.lowercase() }
        "author" -> compareBy { it.author.lowercase() }
        "duration" -> compareBy { it.duration.convertToTimestamp() }
        else -> compareBy { it.id }
    }
    return sortedWith(if (descending) order.reversed() else order).map { it.id }
}