package com.deniscerri.ytdl

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.deniscerri.ytdl.util.ObserveSourceLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device (emulator) checks for issue #951 logic. The full observe flow
 * needs network access to a real channel and WorkManager scheduling, so it
 * cannot be exercised end to end here; these verify the decision logic runs
 * correctly in the Android runtime.
 */
@RunWith(AndroidJUnit4::class)
class ObserveSourceLogicInstrumentedTest {

    @Test
    fun appContext_isYtdlnis() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.startsWith("com.deniscerri.ytdl"))
    }

    @Test
    fun failedFetch_doesNotIncrementRunCount() {
        assertEquals(0, ObserveSourceLogic.runCountAfterFetch(0, fetchSucceeded = false))
    }

    @Test
    fun firstRun_baselines_laterRunsDoNot() {
        assertTrue(ObserveSourceLogic.shouldBaseline(true, 0, false, hasExistingFile = true))
        assertFalse(ObserveSourceLogic.shouldBaseline(true, 1, false, hasExistingFile = true))
    }

    @Test
    fun observedWindow_limit() {
        val fetched = (1..100).map { "video$it" }
        assertEquals((1..10).map { "video$it" }, ObserveSourceLogic.observedWindow(fetched, 10))
        assertEquals(fetched, ObserveSourceLogic.observedWindow(fetched, 0))
        assertEquals(10, ObserveSourceLogic.parseObserveItemLimit("10"))
        assertFalse(ObserveSourceLogic.canSyncWithSource(true, 10))
    }

    @Test
    fun channelTabAndRegex() {
        assertEquals("videos", ObserveSourceLogic.requestedChannelTab("https://www.youtube.com/@x/videos"))
        assertTrue(ObserveSourceLogic.isYoutubeChannelURL("https://www.youtube.com/channel/UC1234567890"))
    }
}
