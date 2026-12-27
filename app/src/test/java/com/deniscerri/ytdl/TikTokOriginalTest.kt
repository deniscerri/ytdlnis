package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.QuickFormats
import com.deniscerri.ytdl.util.SocialMediaUtil
import org.junit.Assert.assertEquals
import org.junit.Test

/** TikTok's original gets its quality and size from the file itself */
class TikTokOriginalTest {
    private fun video(id: String, width: Int, height: Int, size: Long, codec: String = "h264") =
        Format(format_id = id, container = "mp4", vcodec = codec, acodec = "aac", filesize = size, _width = "$width", _height = "$height")
    private val formats = listOf(Format(format_id = "original", container = "mp4", vcodec = "source", acodec = "aac", format_note = "Original (source)"),
        video("1080", 1080, 1920, 9_000, "h265"), video("720", 720, 1280, 5_000), video("540", 576, 1024, 3_000), video("download", 1080, 1920, 99_000))
    private val source = SocialMediaUtil.TikTokSource("https://example.com/a.mp4", "")

    private fun shown(found: SocialMediaUtil.TikTokOriginal) =
        SocialMediaUtil.withTikTokOriginal(formats, found).first().let { "${it.width}x${it.height} ${it.filesize}" }

    @Test
    fun theFilesOwnNumbers() {
        assertEquals("1440x2560 30000", shown(SocialMediaUtil.TikTokOriginal(source, 1440, 2560, 30_000, 8000)))
        assertEquals("nullxnull 0", shown(SocialMediaUtil.TikTokOriginal(source)))
    }

    @Test
    fun anOldPostShowsTheFormatThatDownloadsInstead() {
        val old = SocialMediaUtil.TikTokOriginal(SocialMediaUtil.TikTokSource(null, "")).apply { usesOwnBest = true }
        assertEquals("1080x1920 9000", shown(old))
    }

    @Test
    fun theOriginalIsNoneOfTheQualities() {
        val known = SocialMediaUtil.withTikTokOriginal(formats, SocialMediaUtil.TikTokOriginal(source, 1080, 1920, 30_000))
        assertEquals(listOf("720", "540"), QuickFormats.realVideoChoices(known).map { it.format_id }.takeLast(2))
        assertEquals(false, QuickFormats.realVideoChoices(known).any { it.format_id == "original" })
    }

    @Test
    fun aLowerQualitySettingPicksTheClosestOne() {
        val choices = QuickFormats.realVideoChoices(formats.filter { it.format_id != "download" }, lowest = 144)
        assertEquals("720", QuickFormats.choiceUnder(720, choices)?.format_id)
        assertEquals("540", QuickFormats.choiceUnder(480, choices)?.format_id)
        // nothing that low: the smallest there is
        assertEquals("540", QuickFormats.choiceUnder(240, choices)?.format_id)
    }
}
