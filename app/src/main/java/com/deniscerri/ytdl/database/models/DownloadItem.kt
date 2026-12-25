package com.deniscerri.ytdl.database.models

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.Engine
import kotlinx.parcelize.Parcelize

@Entity(tableName = "downloads")
@Parcelize
data class DownloadItem(
    @PrimaryKey(autoGenerate = true)
    var id: Long,
    var url: String,
    var title: String,
    var author: String,
    var thumb: String,
    var duration: String,
    var type: DownloadType,
    var format: Format,
    @ColumnInfo(defaultValue = "Default")
    var container: String,
    @ColumnInfo(defaultValue = "")
    var downloadSections: String,
    var allFormats: MutableList<Format>,
    var downloadPath: String,
    var website: String,
    val downloadSize: String,
    var playlistTitle: String,
    val audioPreferences : AudioPreferences,
    val videoPreferences: VideoPreferences,
    @ColumnInfo(defaultValue = "")
    var extraCommands: String,
    var customFileNameTemplate: String,
    var SaveThumb: Boolean,
    @ColumnInfo(defaultValue = "Queued")
    var status: String,
    @ColumnInfo(defaultValue = "0")
    var downloadStartTime: Long,
    var logID: Long?,
    @ColumnInfo(defaultValue = "")
    var playlistURL: String? = "",
    @ColumnInfo(defaultValue = "")
    var playlistIndex: Int? = null,
    @ColumnInfo(defaultValue = "0")
    var incognito: Boolean = false,
    @ColumnInfo(defaultValue = "[]")
    var availableSubtitles: List<String> = listOf(),
    var rowNumber: Int = 0,
    @ColumnInfo(defaultValue = "0")
    var queueOrder: Int = 0,
    @ColumnInfo(defaultValue = "0")
    var mergeCuts: Boolean = false,
    @ColumnInfo(defaultValue = "ytdlp")
    var engine: Engine = Engine.ytdlp,
    /** Settings only [engine] understands, null when it has none. */
    var engineOptions: EngineOptions? = null
) : Parcelable {
    /** The gallery-dl settings, created on first use so edits always land in [engineOptions]. */
    val galleryOptions: GalleryDlOptions
        get() = engineOptions as? GalleryDlOptions ?: GalleryDlOptions().also { engineOptions = it }
}