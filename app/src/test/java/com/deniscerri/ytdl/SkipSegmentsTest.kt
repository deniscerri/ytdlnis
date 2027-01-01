package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.extractors.SkipSegments
import com.deniscerri.ytdl.util.extractors.SkipSegments.Segment
import com.deniscerri.ytdl.util.extractors.SponsorBlockUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkipSegmentsTest {
    //intro, two overlapping ones in the middle, outro of a 100s video
    private val skips = SkipSegments(listOf(Segment(90_000, 100_000), Segment(40_000, 45_000), Segment(0, 10_000), Segment(44_000, 50_000)))

    @Test
    fun positionsMapToTheCutFileAndBack() {
        assertEquals(70_000, skips.toCut(100_000))
        assertEquals(0, skips.toCut(5_000))
        assertEquals(30_000, skips.toCut(47_000))
        assertEquals(35_000, skips.toCut(55_000))
        assertEquals(10_000, skips.toVideo(0))
        assertEquals(50_000, skips.toVideo(30_000))
        listOf(0L, 12_345L, 30_000L, 69_999L).forEach { assertEquals(it, skips.toCut(skips.toVideo(it))) }
        assertEquals(1_234, SkipSegments().toVideo(SkipSegments().toCut(1_234)))
    }

    @Test
    fun skipsToTheEndOfTheSegment() {
        assertEquals(10_000L, skips.skipTo(0))
        assertEquals(50_000L, skips.skipTo(41_000))
        assertNull(skips.skipTo(10_000))
        assertNull(skips.skipTo(60_000))
    }

    @Test
    fun cutsStartAndEndOutsideOfSegments() {
        assertEquals(10_000, skips.snapStart(0))
        assertEquals(90_000, skips.snapEnd(100_000))
        assertEquals(50_000, skips.snapStart(43_000))
        assertEquals(40_000, skips.snapEnd(43_000))
        //right at the edge is fine
        assertEquals(50_000, skips.snapStart(50_000))
        assertEquals(40_000, skips.snapEnd(40_000))
        assertEquals(70_000, skips.snapEnd(70_000))
    }

    @Test
    fun filtersSegmentsLikeYtdlp() {
        assertEquals(Segment(0, 21_808), SponsorBlockUtil.usable(0.8, 21.808, 282.0, 282.0))
        assertEquals(Segment(249_380, 282_000), SponsorBlockUtil.usable(249.38, 281.521, 281.521, 282.0))
        //whole video label, other version of the video, unknown duration
        assertNull(SponsorBlockUtil.usable(0.0, 0.0, 282.0, 282.0))
        assertNull(SponsorBlockUtil.usable(10.0, 20.0, 300.0, 282.0))
        assertEquals(Segment(10_000, 20_000), SponsorBlockUtil.usable(10.0, 20.0, 0.0, 282.0))
    }
}
