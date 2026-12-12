package com.deniscerri.ytdl.database.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.deniscerri.ytdl.database.enums.Engine
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "commandTemplates")
data class CommandTemplate(
    @PrimaryKey(autoGenerate = true)
    var id: Long,
    var title: String,
    var content: String,
    @ColumnInfo(defaultValue = "0")
    var useAsExtraCommand: Boolean,
    @ColumnInfo(defaultValue = "1")
    var useAsExtraCommandAudio: Boolean,
    @ColumnInfo(defaultValue = "1")
    var useAsExtraCommandVideo: Boolean,
    @ColumnInfo(defaultValue = "0")
    var useAsExtraCommandDataFetching: Boolean,
    @ColumnInfo(defaultValue = "0")
    var preferredCommandTemplate : Boolean = false,
    var urlRegex: MutableList<String> = mutableListOf(),
    @ColumnInfo(defaultValue = "ytdlp")
    var engine: Engine = Engine.ytdlp
)

/** Templates whose url regex matches [url]; templates without a regex apply everywhere, and are the only ones kept when [url] is null. */
fun List<CommandTemplate>.matchingUrl(url: String?) : List<CommandTemplate> = filter {
    it.urlRegex.isEmpty() || (url != null && it.urlRegex.any { u -> Regex(u).containsMatchIn(url) })
}