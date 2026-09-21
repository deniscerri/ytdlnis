package com.deniscerri.ytdl

import android.content.SharedPreferences
import com.deniscerri.ytdl.util.NetworkUtil
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkUtilTest {

    private class FakePrefs(private val values: Map<String, Boolean>) : SharedPreferences {
        override fun getBoolean(key: String?, defValue: Boolean) = values[key] ?: defValue
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun contains(key: String?) = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun prefs(feature: Boolean = true, allowMetered: Boolean = true, queueOverride: Boolean = false) = FakePrefs(
        mapOf(
            NetworkUtil.PREF_FEATURE_ENABLED to feature,
            NetworkUtil.PREF_ALLOW_METERED to allowMetered,
            NetworkUtil.PREF_QUEUE_OVERRIDE to queueOverride
        )
    )

    private fun can(wifiOnly: Boolean, allowMetered: Boolean, p: SharedPreferences, unmetered: Boolean) =
        NetworkUtil.canDownloadNow(wifiOnly, allowMetered, p, unmetered)

    @Test
    fun everythingDownloadsOnWifi() {
        assertTrue(can(wifiOnly = true, allowMetered = false, p = prefs(allowMetered = false), unmetered = true))
    }

    @Test
    fun wifiOnlyItemWaitsOnMobileData() {
        assertFalse(can(wifiOnly = true, allowMetered = false, p = prefs(), unmetered = false))
        assertTrue(can(wifiOnly = false, allowMetered = false, p = prefs(), unmetered = false))
    }

    @Test
    fun settingPausesWholeQueueOnMobileData() {
        assertFalse(can(wifiOnly = false, allowMetered = false, p = prefs(allowMetered = false), unmetered = false))
    }

    @Test
    fun singleVideoOverride() {
        assertTrue(can(wifiOnly = true, allowMetered = true, p = prefs(allowMetered = false), unmetered = false))
    }

    @Test
    fun wholeQueueOverride() {
        assertTrue(can(wifiOnly = true, allowMetered = false, p = prefs(allowMetered = false, queueOverride = true), unmetered = false))
    }

    @Test
    fun disabledFeatureNeverBlocksItems() {
        assertTrue(can(wifiOnly = true, allowMetered = false, p = prefs(feature = false, allowMetered = false), unmetered = false))
    }
}
