package com.deniscerri.ytdl

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the compiled generic audio format arrays on a device/emulator
 * (issue #1180): a ~256kbps option exists and stays index-aligned with
 * its generic value, which FormatUtil pairs by position.
 */
@RunWith(AndroidJUnit4::class)
class GenericAudioFormatsInstrumentedTest {
    @Test
    fun genericAudioFormatsInclude256kbps() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val labels = context.resources.getStringArray(R.array.audio_formats).toList()
        val values = context.resources.getStringArray(R.array.audio_formats_values).toList()

        assertEquals(labels.size, values.size)
        val index = labels.indexOf("~256kbps")
        assertTrue("~256kbps label missing from audio_formats", index >= 0)
        assertEquals("256kbps_ytdlnisgeneric", values[index])
    }
}
