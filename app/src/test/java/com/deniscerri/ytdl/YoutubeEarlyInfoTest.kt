package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.QuickFormats
import com.deniscerri.ytdl.util.extractors.newpipe.YoutubeEarlyInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoutubeEarlyInfoTest {
    private fun video(itag: Int, codec: String, width: Int, height: Int, size: Long, label: String = "${height}p") = mapOf(
        "itag" to itag, "mimeType" to "video/mp4; codecs=\"$codec\"", "contentLength" to size.toString(),
        "averageBitrate" to 1500000, "width" to width, "height" to height, "fps" to 30, "qualityLabel" to label)

    private fun audio(itag: Int, codec: String, size: Long, track: Map<String, Any?>? = null, drc: Boolean = false) = mapOf(
        "itag" to itag, "mimeType" to "audio/${if (codec == "opus") "webm" else "mp4"}; codecs=\"$codec\"",
        "contentLength" to size.toString(), "averageBitrate" to 129000, "audioQuality" to "AUDIO_QUALITY_MEDIUM",
        "audioSampleRate" to "48000", "audioTrack" to track, "isDrc" to drc)

    private fun response(formats: List<Map<String, Any?>>, status: String = "OK", live: Boolean = false) = mapOf(
        "playabilityStatus" to mapOf("status" to status),
        "videoDetails" to mapOf("title" to "A video", "author" to "Someone - Topic", "lengthSeconds" to "213", "isLive" to live),
        "streamingData" to mapOf("adaptiveFormats" to formats))

    @Test
    fun titleAndFormatsInYtDlpsOrder() {
        val info = YoutubeEarlyInfo.parse(response(listOf(
            audio(140, "mp4a.40.2", 3_400_000), audio(251, "opus", 3_430_000), audio(251, "opus", 3_430_001, drc = true),
            video(136, "avc1.4d401f", 1280, 720, 20_000_000), video(137, "avc1.640028", 1920, 1080, 80_000_000),
            video(399, "av01.0.08M.08", 1920, 1080, 40_000_000))))!!
        assertEquals("A video", info.title)
        assertEquals("Someone", info.author)
        assertEquals(213, info.seconds)
        assertEquals(listOf("399", "137", "136", "251", "140"), info.formats.map { it.format_id })
        assertEquals(80_000_000L, info.formats[1].filesize)
        // the quick list reads them like yt-dlp's
        assertEquals(listOf("137", "136"), QuickFormats.realVideoChoices(info.formats).map { it.format_id })
        assertEquals(listOf("251", "140"), QuickFormats.realAudioChoices(info.formats) { it }.map { it.second.format_id })
    }

    @Test
    fun originalLanguageFirstAndFoundAgain() {
        val info = YoutubeEarlyInfo.parse(response(listOf(
            audio(251, "opus", 3_000_000, mapOf("id" to "de.3", "displayName" to "German", "audioIsDefault" to false)),
            audio(251, "opus", 3_100_000, mapOf("id" to "en.4", "displayName" to "English original", "audioIsDefault" to true)))))!!
        val original = info.formats.first()
        assertEquals("en", original.lang)
        assertEquals("251-1", original.format_id)
        val full = listOf(Format(format_id = "251-0", acodec = "opus", lang = "en"), Format(format_id = "251-1", acodec = "opus", lang = "de"))
        assertEquals("251-0", YoutubeEarlyInfo.sameStream(original, true, full)?.format_id)
        assertEquals("251-1", YoutubeEarlyInfo.sameStream(original, false, full)?.format_id)
    }

    @Test
    fun refusedVideosWaitForYtDlp() {
        assertNull(YoutubeEarlyInfo.parse(response(listOf(), status = "LOGIN_REQUIRED")))
        assertNull(YoutubeEarlyInfo.parse(mapOf()))
        assertEquals(0, YoutubeEarlyInfo.parse(response(listOf(video(137, "avc1", 1920, 1080, 5)), live = true))!!.formats.size)
    }
}
