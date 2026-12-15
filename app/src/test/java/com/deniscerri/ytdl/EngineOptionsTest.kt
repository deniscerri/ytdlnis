package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.Converters
import com.deniscerri.ytdl.database.models.EngineOptions
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineOptionsTest {
    private val options = GalleryDlOptions(range = "1-3", bundle = "zip", fileTypes = listOf(GalleryDlOptions.TYPE_VIDEO), expectedFiles = 3)

    @Test
    fun roomColumnRoundTrip() {
        val c = Converters()
        assertEquals(options, c.stringToEngineOptions(c.engineOptionsToString(options)))
        assertNull(c.engineOptionsToString(null))
        assertNull(c.stringToEngineOptions(null))
        assertNull(c.stringToEngineOptions(""))
    }

    // backups and observe sources run whole items through a plain Gson, so a field of the sealed type must survive it
    data class Holder(val engineOptions: EngineOptions? = null)

    @Test
    fun plainGsonFieldRoundTrip() {
        val json = Gson().toJson(Holder(options))
        assertEquals(options, Gson().fromJson(json, Holder::class.java).engineOptions)
        assertNull(Gson().fromJson("{}", Holder::class.java).engineOptions)
        assertNull(Gson().fromJson("""{"engineOptions":{"engine":"unknown"}}""", Holder::class.java).engineOptions)
    }
}
