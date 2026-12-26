package com.deniscerri.ytdl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the generic audio format list (issue #1180): the labels in
 * `audio_formats` and the values in `audio_formats_values` are paired by
 * index in FormatUtil.getGenericAudioFormats, so they must stay aligned,
 * and a ~256kbps option must exist for Premium-tier audio.
 */
class GenericAudioFormatsTest {

    private fun arraysXml(): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (candidate in listOf(
                File(dir, "src/main/res/values/arrays.xml"),
                File(dir, "app/src/main/res/values/arrays.xml")
            )) {
                if (candidate.isFile) return candidate.readText()
            }
            dir = dir.parentFile
        }
        throw AssertionError("arrays.xml not found from ${System.getProperty("user.dir")}")
    }

    private fun stringArray(xml: String, name: String): List<String> {
        val block = Regex(
            """<string-array name="$name">(.*?)</string-array>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(xml) ?: throw AssertionError("string-array $name not found")
        return Regex("""<item>(.*?)</item>""").findAll(block.groupValues[1])
            .map { it.groupValues[1].trim() }
            .toList()
    }

    @Test
    fun genericAudioFormatsInclude256kbpsAlignedWithItsValue() {
        val xml = arraysXml()
        val labels = stringArray(xml, "audio_formats")
        val values = stringArray(xml, "audio_formats_values")

        assertEquals(
            "audio_formats and audio_formats_values must stay index-aligned",
            labels.size, values.size
        )

        val index = labels.indexOf("~256kbps")
        assertTrue("~256kbps label missing from audio_formats", index >= 0)
        assertEquals("256kbps_ytdlnisgeneric", values[index])
        // Right below "best", above ~192kbps.
        assertEquals(1, index)
        assertEquals("~192kbps", labels[index + 1])
    }

    @Test
    fun everyBitrateLabelMatchesItsGenericValueInDescendingOrder() {
        val xml = arraysXml()
        val labels = stringArray(xml, "audio_formats")
        val values = stringArray(xml, "audio_formats_values")

        val bitrates = mutableListOf<Int>()
        labels.forEachIndexed { i, label ->
            val match = Regex("""~(\d+)kbps""").matchEntire(label) ?: return@forEachIndexed
            val bitrate = match.groupValues[1].toInt()
            bitrates.add(bitrate)
            // YTDLPUtil turns "<n>kbps_ytdlnisgeneric" into an "abr:<n>" sort.
            assertEquals("${bitrate}kbps_ytdlnisgeneric", values[i])
        }
        assertEquals(bitrates.sortedDescending(), bitrates)
        assertTrue(bitrates.contains(256))
    }
}
