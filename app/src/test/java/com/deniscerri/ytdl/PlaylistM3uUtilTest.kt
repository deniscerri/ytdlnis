package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.PlaylistM3uUtil
import org.junit.Assert.assertEquals
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.VideoPreferences
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun upsertCreatesOrderedFileAndReplacesOnRedownload() {
        val m3u = File(tmp.root, "My Playlist.m3u")
        PlaylistM3uUtil.upsert(m3u, 2, "c.opus")
        PlaylistM3uUtil.upsert(m3u, 0, "a.opus")
        PlaylistM3uUtil.upsert(m3u, 1, "b.opus")
        assertEquals(
            "#EXTM3U\n#YTDLNIS-INDEX:0\na.opus\n#YTDLNIS-INDEX:1\nb.opus\n#YTDLNIS-INDEX:2\nc.opus\n",
            m3u.readText()
        )
        // Re-downloading index 1 replaces it instead of duplicating.
        PlaylistM3uUtil.upsert(m3u, 1, "b-new.opus")
        assertEquals(mapOf(0 to "a.opus", 1 to "b-new.opus", 2 to "c.opus"),
            PlaylistM3uUtil.parse(m3u.readText()))
        assertFalse(File(tmp.root, "My Playlist.m3u.tmp").exists())
    }

    @Test
    fun parsePlainM3uWithoutIndexComments() {
        assertEquals(mapOf(0 to "a.opus", 1 to "b.opus"),
            PlaylistM3uUtil.parse("#EXTM3U\na.opus\n#EXTINF:123,Title\nb.opus\n"))
    }

    @Test
    fun createPlaylistM3uDefaultsOff() {
        assertFalse(AudioPreferences().createPlaylistM3u)
        assertFalse(VideoPreferences().createPlaylistM3u)
    }
}
