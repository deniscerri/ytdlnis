package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.PlaylistM3uUtil
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistM3uUtilTest {
    @Test
    fun rendersInPlaylistOrderRegardlessOfCompletionOrder() {
        val entries = mutableMapOf(2 to "c.opus", 0 to "a.opus", 1 to "b.opus")
        assertEquals(
            "#EXTM3U\n#YTDLNIS-INDEX:0\na.opus\n#YTDLNIS-INDEX:1\nb.opus\n#YTDLNIS-INDEX:2\nc.opus\n",
            PlaylistM3uUtil.render(entries)
        )
    }

    @Test
    fun parseRoundTripsAndKeepsDuplicateTracks() {
        val content = PlaylistM3uUtil.render(mapOf(0 to "song.opus", 3 to "song.opus"))
        assertEquals(mapOf(0 to "song.opus", 3 to "song.opus"), PlaylistM3uUtil.parse(content))
    }

    @Test
    fun sanitizeFileName() {
        assertEquals("AC_DC_ Live", PlaylistM3uUtil.sanitizeFileName("AC/DC: Live"))
        assertEquals("playlist", PlaylistM3uUtil.sanitizeFileName("  "))
    }
}
