package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.QuickFormats
import org.junit.Assert.assertEquals
import org.junit.Test

/** TikTok lists each file once for every server that has it: only exact copies go */
class FormatCopiesTest {
    private fun video(id: String, codec: String, height: Int, size: Long, sound: String = "aac", kbps: String = "1103k", lang: String = "") =
        Format(format_id = id, container = "mp4", vcodec = codec, acodec = sound, filesize = size, tbr = kbps, lang = lang, _width = "576", _height = "$height")

    private fun kept(vararg formats: Format) = QuickFormats.withoutCopies(formats.toList()).map { it.format_id }

    @Test
    fun theSameFileOnce() {
        assertEquals(listOf("a-1", "h-1"), kept(video("a-1", "h265", 1024, 900), video("a-0", "h265", 1024, 900),
            video("h-1", "h264", 1024, 1200), video("h-0", "h264", 1024, 1200)))
    }

    @Test
    fun anythingDifferentStays() {
        val all = arrayOf(video("a", "h265", 1024, 900), video("b", "h264", 1024, 900), video("c", "h265", 1024, 901),
            video("d", "h265", 1280, 900), video("e", "h265", 1024, 900, sound = "opus"), video("f", "h265", 1024, 900, kbps = "800k"),
            video("g", "h265", 1024, 900, lang = "tr"))
        assertEquals(all.map { it.format_id }, kept(*all))
    }

    @Test
    fun theCopyWithSoundStays() {
        assertEquals(listOf("sound"), kept(video("silent", "h265", 1024, 900, sound = "none"), video("sound", "h265", 1024, 900)))
    }

    @Test
    fun unknownFilesAreNeverCopies() {
        assertEquals(listOf("1", "2"), kept(video("1", "mp4", 0, 0, kbps = ""), video("2", "mp4", 0, 0, kbps = "")))
    }
}
