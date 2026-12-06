package com.deniscerri.ytdl

import com.deniscerri.ytdl.core.packages.PackageBase.Companion.compareVersions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageVersionTest {
    @Test
    fun comparesPartByPart() {
        assertTrue(compareVersions("v1.10.0", "v1.9.9") > 0)
        assertTrue(compareVersions("v9.0.2", "8.1") > 0)
        assertEquals(0, compareVersions("v3.1", "3.1.0"))
        assertTrue(compareVersions("2025-04-26", "2024-12-31") > 0)
        assertTrue(compareVersions("", "v1.0.0") < 0)
        assertTrue(compareVersions(null, "v0.0.1") < 0)
    }
}
