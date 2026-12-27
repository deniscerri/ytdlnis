package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.MetaCdn
import com.deniscerri.ytdl.util.QuickFormats
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Test

/** A Facebook reel with only AV1 streams beside its "hd" and "sd" files, as yt-dlp lists it */
class FacebookFormatsTest {
    private fun dash(id: String, width: Int, height: Int, kbps: Int, size: Long, codec: String = "av01.0.12M.08"): Format =
        Gson().fromJson("""{"format_id":"$id","ext":"mp4","vcodec":"$codec","acodec":"none","filesize":$size,
            "format_note":"DASH video (${width}x$height)","tbr":"${kbps}k","width":$width,"height":$height,"fps":30}""", Format::class.java)

    private fun file(id: String, tag: String = "") = Format(format_id = id, container = "mp4", vcodec = "mp4", url = if (tag.isBlank()) "" else
        "https://video-1.xx.fbcdn.net/v/t42/a.mp4?_nc_cat=1&efg=" + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"vencode_tag":"$tag","vi_usecase_id":10122,"duration_s":11}""".toByteArray()) + "&oh=x")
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
            QuickFormats.oneVideoPerQuality(QuickFormats.withoutUnknownVideos(reel), preferSilent = false).map { it.format_id })
    }

    @Test
    fun theFilesGetTheQualityTheirLinkNames() {
        val formats = (listOf(file("hd", "xpv_progressive.FACEBOOK..C2.720.dash_h264-basic-gen2_720p"),
            file("sd", "xpv_progressive.FACEBOOK..C3.360.sve_sd")) + reel.drop(2)).toMutableList()
        assertEquals(11, MetaCdn.secondsOf(formats))
        MetaCdn.nameFiles(formats)
        assertEquals(listOf("360p", 360, 640), formats[1].let { listOf(it.format_note, it.width, it.height) })
        // 360p is in the card and the list, 720p is the H.264 file, the best stays the default
        val all = listOf("1v", "2v", "hd", "sd")
        assertEquals(all, QuickFormats.realVideoChoices(formats, lowest = 144).map { it.format_id })
        assertEquals(setOf("hd", "sd", "1v", "2v", "9a"),
            QuickFormats.oneVideoPerQuality(QuickFormats.withoutUnknownVideos(formats), preferSilent = false).map { it.format_id }.toSet())
    }

    @Test
    fun sizesFromTheBitrateWhenOnlyTheLengthIsKnown() {
        val formats = listOf(dash("1v", 720, 1280, 800, 0))
        MetaCdn.estimateSizes(formats, 10)
        assertEquals(1_000_000L, formats[0].filesize)
        assertEquals(true, formats[0].isFilesizeApprox)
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
