package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.QuickFormats
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Test

/** A Facebook reel with only AV1 streams beside its "hd" and "sd" files, as yt-dlp lists it */
class FacebookFormatsTest {
    private fun dash(id: String, width: Int, height: Int, kbps: Int, size: Long, codec: String = "av01.0.12M.08"): Format =
        Gson().fromJson("""{"format_id":"$id","ext":"mp4","vcodec":"$codec","acodec":"none","filesize":$size,
            "format_note":"DASH video (${width}x$height)","tbr":"${kbps}k","width":$width,"height":$height,"fps":30}""", Format::class.java)

    private fun file(id: String) = Format(format_id = id, container = "mp4", vcodec = "mp4")
    private val audio = Format(format_id = "9a", container = "m4a", vcodec = "none", acodec = "mp4a.40.5", filesize = 79_000, format_note = "DASH AUDIO", tbr = "59k")

    private val reel = listOf(file("hd"), file("sd"), dash("1v", 1440, 2560, 4500, 5_900_000), dash("2v", 1080, 1920, 4200, 5_500_000),
        dash("4v", 720, 1280, 2200, 2_900_000), dash("3v", 720, 1280, 2700, 3_600_000), dash("5v", 720, 1280, 829, 1_100_000), audio)

    @Test
    fun theHighestQualityComesFirst() {
        assertEquals(listOf("1v", "2v", "3v"), QuickFormats.realVideoChoices(reel, lowest = 144).map { it.format_id })
    }

    @Test
    fun theListHasOneVideoPerQualityAndNoUnknownFiles() {
        assertEquals(listOf("1v", "2v", "3v", "9a"),
            QuickFormats.oneVideoPerQuality(QuickFormats.withoutUnknownVideos(reel)).map { it.format_id })
    }

    @Test
    fun theUnknownFilesStayWhenThereIsNothingElse() {
        val files = listOf(file("hd"), file("sd"))
        assertEquals(files, QuickFormats.withoutUnknownVideos(files))
    }

    @Test
    fun h264BeforeAv1UpTo1080p() {
        val both = reel + dash("6v", 1080, 1920, 3000, 4_000_000, "avc1.640028")
        assertEquals(listOf("1v", "6v", "3v"), QuickFormats.realVideoChoices(both, lowest = 144).map { it.format_id })
    }
}
