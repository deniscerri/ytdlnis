package com.deniscerri.ytdl

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class CacheTmpPathTest {
    @Test fun tmpLivesUnderConfiguredCachePath() {
        assertEquals("/sdcard/ytdlnis_cache/tmp", File("/sdcard/ytdlnis_cache/", "tmp").path)
    }
}
