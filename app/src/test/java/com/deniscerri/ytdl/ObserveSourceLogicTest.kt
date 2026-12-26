package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.ObserveSourceLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for issue #951 (observe source downloading everything). */
class ObserveSourceLogicTest {

    // A failed fetch must not count as a run, otherwise the next successful
    // run skips the baseline and queues the whole back catalogue.
    @Test
    fun failedFetch_doesNotIncrementRunCount() {
        assertEquals(0, ObserveSourceLogic.runCountAfterFetch(0, fetchSucceeded = false))
        assertEquals(3, ObserveSourceLogic.runCountAfterFetch(3, fetchSucceeded = false))
    }

    @Test
    fun successfulFetch_incrementsRunCount() {
        assertEquals(1, ObserveSourceLogic.runCountAfterFetch(0, fetchSucceeded = true))
        assertEquals(4, ObserveSourceLogic.runCountAfterFetch(3, fetchSucceeded = true))
    }

    // First run with "only new uploads" baselines everything existing,
    // including items already in history.
    @Test
    fun firstRun_onlyNew_baselinesExisting() {
        assertTrue(ObserveSourceLogic.shouldBaseline(true, 0, false, hasExistingFile = false))
        assertTrue(ObserveSourceLogic.shouldBaseline(true, 0, false, hasExistingFile = true))
    }

    @Test
    fun laterRuns_doNotBaseline() {
        assertFalse(ObserveSourceLogic.shouldBaseline(true, 1, false, hasExistingFile = false))
        assertFalse(ObserveSourceLogic.shouldBaseline(false, 0, false, hasExistingFile = false))
    }

    @Test
    fun firstRun_retryMissingFile_isNotBaselined() {
        // Missing file + retry enabled: it must be downloaded, not ignored.
        assertFalse(ObserveSourceLogic.shouldBaseline(true, 0, true, hasExistingFile = false))
        // File present: baseline as usual.
        assertTrue(ObserveSourceLogic.shouldBaseline(true, 0, true, hasExistingFile = true))
    }

    // Editing preserves runCount except new source / URL change / option
    // newly enabled.
    @Test
    fun edit_preservesRunCount() {
        assertEquals(5, ObserveSourceLogic.runCountAfterEdit(5, false, false, true, true))
        assertEquals(5, ObserveSourceLogic.runCountAfterEdit(5, false, false, false, true))
    }

    @Test
    fun edit_resetsRunCountWhenNeeded() {
        assertEquals(0, ObserveSourceLogic.runCountAfterEdit(5, true, false, true, false))
        assertEquals(0, ObserveSourceLogic.runCountAfterEdit(5, false, true, true, true))
        assertEquals(0, ObserveSourceLogic.runCountAfterEdit(5, false, false, true, false))
    }

    @Test
    fun distinctByUrl_keepsFirstOccurrence() {
        val items = listOf("a" to 1, "b" to 2, "a" to 3, "c" to 4, "b" to 5)
        assertEquals(
            listOf("a" to 1, "b" to 2, "c" to 4),
            ObserveSourceLogic.distinctByUrl(items) { it.first }
        )
    }

    @Test
    fun channelUrlRegex_recognisesAllForms() {
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/@SomeChannel"))
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/@some.channel-1/videos"))
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/channel/UC1234567890abcdef"))
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/c/SomeChannel"))
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/user/SomeChannel"))
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://m.youtube.com/@SomeChannel/streams"))
    }

    @Test
    fun channelUrlRegex_rejectsNonChannel() {
        assertFalse(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/watch?v=abc123"))
        assertFalse(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/playlist?list=PL123"))
        assertFalse(ObserveSourceLogic.isYoutubeChannelURL("https://example.com/@SomeChannel"))
    }

    @Test
    fun requestedTab_fromUrlSuffix() {
        assertEquals("videos", ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x/videos"))
        assertEquals("videos", ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x/videos/"))
        assertEquals("shorts", ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x/shorts"))
        assertEquals("livestreams", ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x/streams"))
        assertEquals("livestreams", ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x/live"))
        assertNull(ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x"))
        assertNull(ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/channel/UC123"))
    }

    // Issue #1434: choose how many items to observe. Fetched results are
    // newest first, so the window is the most recent N.
    @Test
    fun observedWindow_keepsMostRecentItems() {
        val fetched = (1..2000).map { "video$it" } // video1 = newest
        assertEquals((1..10).map { "video$it" }, ObserveSourceLogic.observedWindow(fetched, 10))
        assertEquals(listOf("video1"), ObserveSourceLogic.observedWindow(fetched, 1))
        // Limit larger than the source just keeps everything.
        assertEquals(listOf("a", "b"), ObserveSourceLogic.observedWindow(listOf("a", "b"), 50))
        assertEquals(emptyList<String>(), ObserveSourceLogic.observedWindow(emptyList<String>(), 10))
    }

    @Test
    fun observedWindow_zeroOrNegativeObservesEverything() {
        val fetched = listOf("a", "b", "c")
        assertEquals(fetched, ObserveSourceLogic.observedWindow(fetched, 0))
        assertEquals(fetched, ObserveSourceLogic.observedWindow(fetched, -5))
    }

    // Previous uploads inside the window are downloaded on the first run
    // (no "only new"), older ones outside it are never queued; a future
    // upload enters at the front of the window on the next run.
    @Test
    fun observedWindow_previousAndFutureUploads() {
        val existing = (1..100).map { "old$it" }
        val firstRun = ObserveSourceLogic.observedWindow(existing, 10)
        assertEquals((1..10).map { "old$it" }, firstRun)

        val afterUpload = ObserveSourceLogic.observedWindow(listOf("new1") + existing, 10)
        assertEquals(listOf("new1") + (1..9).map { "old$it" }, afterUpload)
        // The item pushed out of the window was already processed.
        assertFalse(afterUpload.contains("old10"))
    }

    // With "only new uploads" the first run baselines only the window, so
    // raising the limit later can still fetch older previous uploads.
    @Test
    fun observedWindow_baselineOnlyCoversWindow() {
        val fetched = (1..100).map { "video$it" }
        val window = ObserveSourceLogic.observedWindow(fetched, 10)
        val ignored = window.filter {
            ObserveSourceLogic.shouldBaseline(true, 0, false, hasExistingFile = false)
        }
        assertEquals(10, ignored.size)
        assertFalse(ignored.contains("video11"))
    }

    @Test
    fun parseObserveItemLimit_blankOrInvalidMeansAll() {
        assertEquals(0, ObserveSourceLogic.parseObserveItemLimit(null))
        assertEquals(0, ObserveSourceLogic.parseObserveItemLimit(""))
        assertEquals(0, ObserveSourceLogic.parseObserveItemLimit("  "))
        assertEquals(0, ObserveSourceLogic.parseObserveItemLimit("abc"))
        assertEquals(0, ObserveSourceLogic.parseObserveItemLimit("-3"))
        assertEquals(10, ObserveSourceLogic.parseObserveItemLimit("10"))
        assertEquals(50, ObserveSourceLogic.parseObserveItemLimit(" 50 "))
        assertEquals(Int.MAX_VALUE, ObserveSourceLogic.parseObserveItemLimit("999999999999"))
    }

    // Sync deletes downloads missing from the source; with a limit set,
    // missing only means out of window, so sync must not run.
    @Test
    fun canSyncWithSource_skippedWhileLimitSet() {
        assertTrue(ObserveSourceLogic.canSyncWithSource(true, 0))
        assertFalse(ObserveSourceLogic.canSyncWithSource(true, 10))
        assertFalse(ObserveSourceLogic.canSyncWithSource(false, 0))
        assertFalse(ObserveSourceLogic.canSyncWithSource(false, 10))
    }

    @Test
    fun tabMatches_respectsRequestedTab() {
        assertTrue(ObserveSourceLogic.tabMatches("videos", "videos"))
        assertFalse(ObserveSourceLogic.tabMatches("videos", "shorts"))
        assertFalse(ObserveSourceLogic.tabMatches("videos", "livestreams"))
        assertTrue(ObserveSourceLogic.tabMatches(null, "shorts"))
        assertFalse(ObserveSourceLogic.tabMatches(null, "playlists"))
        assertFalse(ObserveSourceLogic.tabMatches("videos", "community"))
    }
}
