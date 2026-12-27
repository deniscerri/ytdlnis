package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.enums.LyricsProvider
import com.deniscerri.ytdl.database.enums.LyricsProvider.Entry
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsProviderOrderTest {
    @Test
    fun nothingSavedIsTheDefaultOrderAllOn() {
        assertEquals(LyricsProvider.entries.map { Entry(it) }, LyricsProvider.parseOrder(null))
    }

    @Test
    fun savedOrderRoundTrips() {
        val order = listOf(
            Entry(LyricsProvider.KUGOU), Entry(LyricsProvider.LRCRED, false), Entry(LyricsProvider.NETEASE),
            Entry(LyricsProvider.LRCLIB), Entry(LyricsProvider.YOUTUBE_MUSIC, false)
        )
        val saved = LyricsProvider.orderString(order)
        assertEquals("kugou,-lrcred,netease,lrclib,-youtube_music", saved)
        assertEquals(order, LyricsProvider.parseOrder(saved))
    }

    @Test
    fun unknownKeysDropAndMissingProvidersGoLast() {
        val order = LyricsProvider.parseOrder("netease,gone,-kugou,netease")
        assertEquals(
            listOf(LyricsProvider.NETEASE, LyricsProvider.KUGOU, LyricsProvider.LRCRED, LyricsProvider.YOUTUBE_MUSIC, LyricsProvider.LRCLIB),
            order.map { it.provider }
        )
        assertEquals(listOf(true, false, true, true, true), order.map { it.enabled })
    }

    @Test
    fun allOffSwitchesThemBackOn() {
        val order = LyricsProvider.parseOrder(LyricsProvider.entries.joinToString(",") { "-${it.key}" })
        assertEquals(LyricsProvider.entries.size, order.count { it.enabled })
    }
}
