package com.deniscerri.ytdl

import android.content.SharedPreferences
import com.deniscerri.ytdl.util.ProxyPreset
import com.deniscerri.ytdl.util.ProxyUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyUtilTest {

    @Test
    fun emptyPrefsStartsDisabledWithNoPresets() {
        val prefs = InMemorySharedPreferences()
        assertFalse(ProxyUtil.isEnabled(prefs))
        assertTrue(ProxyUtil.getPresets(prefs).isEmpty())
        assertNull(ProxyUtil.getActivePreset(prefs))
        assertFalse(ProxyUtil.setEnabled(prefs, true))
    }

    @Test
    fun addPresetActivatesProxyAndRoundTrips() {
        val prefs = InMemorySharedPreferences()
        ProxyUtil.addOrUpdatePreset(prefs, "Home SOCKS5", "socks5://127.0.0.1:1080")

        assertTrue(ProxyUtil.isEnabled(prefs))
        assertEquals("socks5://127.0.0.1:1080", prefs.getString(ProxyUtil.KEY_PROXY, ""))
        assertEquals(
            listOf(ProxyPreset("Home SOCKS5", "socks5://127.0.0.1:1080")),
            ProxyUtil.getPresets(prefs)
        )
    }

    @Test
    fun blankPresetNameDerivesHostLabel() {
        val prefs = InMemorySharedPreferences()
        ProxyUtil.addOrUpdatePreset(prefs, "   ", "socks5://127.0.0.1:1080/")

        assertEquals(
            ProxyPreset("127.0.0.1:1080", "socks5://127.0.0.1:1080/"),
            ProxyUtil.getActivePreset(prefs)
        )
    }

    @Test
    fun toggleOffAndOnPreservesSelectedPreset() {
        val prefs = InMemorySharedPreferences()
        ProxyUtil.addOrUpdatePreset(prefs, "Home", "socks5://127.0.0.1:1080")

        assertTrue(ProxyUtil.setEnabled(prefs, false))
        assertFalse(ProxyUtil.isEnabled(prefs))
        assertEquals("", prefs.getString(ProxyUtil.KEY_PROXY, null))
        assertEquals("socks5://127.0.0.1:1080", ProxyUtil.getActiveUrl(prefs))

        assertTrue(ProxyUtil.setEnabled(prefs, true))
        assertTrue(ProxyUtil.isEnabled(prefs))
        assertEquals("socks5://127.0.0.1:1080", prefs.getString(ProxyUtil.KEY_PROXY, ""))
    }

    @Test
    fun legacyProxySettingAutoMigratesIntoPresets() {
        val prefs = InMemorySharedPreferences(
            mutableMapOf(ProxyUtil.KEY_PROXY to "http://10.0.0.2:8080")
        )

        assertTrue(ProxyUtil.isEnabled(prefs))
        assertEquals(
            listOf(ProxyPreset("10.0.0.2:8080", "http://10.0.0.2:8080")),
            ProxyUtil.getPresets(prefs)
        )

        ProxyUtil.setEnabled(prefs, false)
        assertFalse(ProxyUtil.isEnabled(prefs))
        assertEquals("http://10.0.0.2:8080", ProxyUtil.getActiveUrl(prefs))
    }

    @Test
    fun selectPresetSwitchesActiveProxy() {
        val prefs = InMemorySharedPreferences()
        ProxyUtil.addOrUpdatePreset(prefs, "First", "socks5://127.0.0.1:1080")
        ProxyUtil.addOrUpdatePreset(prefs, "Second", "http://127.0.0.1:8080")

        ProxyUtil.selectPreset(prefs, "socks5://127.0.0.1:1080", enable = true)
        assertEquals("socks5://127.0.0.1:1080", prefs.getString(ProxyUtil.KEY_PROXY, ""))
        assertEquals("First", ProxyUtil.getActivePreset(prefs)?.name)
    }

    @Test
    fun removingActivePresetSafelyDisablesProxy() {
        val prefs = InMemorySharedPreferences()
        ProxyUtil.addOrUpdatePreset(prefs, "First", "socks5://127.0.0.1:1080")
        ProxyUtil.addOrUpdatePreset(prefs, "Second", "http://127.0.0.1:8080")

        ProxyUtil.removePreset(prefs, "http://127.0.0.1:8080")
        assertFalse(ProxyUtil.isEnabled(prefs))
        assertEquals("", prefs.getString(ProxyUtil.KEY_PROXY, null))
        assertEquals("socks5://127.0.0.1:1080", ProxyUtil.getActiveUrl(prefs))
        assertEquals(1, ProxyUtil.getPresets(prefs).size)
    }

    @Test
    fun syncFromSettingsAddsNewUrlWithoutOverwritingCustomLabel() {
        val prefs = InMemorySharedPreferences()
        ProxyUtil.addOrUpdatePreset(prefs, "My VPN", "socks5://127.0.0.1:1080")

        ProxyUtil.syncFromSettings(prefs, "socks5://127.0.0.1:1080")
        assertEquals("My VPN", ProxyUtil.getPresets(prefs).first().name)

        ProxyUtil.syncFromSettings(prefs, "http://192.168.1.5:8888")
        assertEquals(2, ProxyUtil.getPresets(prefs).size)
        assertEquals("http://192.168.1.5:8888", prefs.getString(ProxyUtil.KEY_ACTIVE_URL, ""))
    }

    @Test
    fun corruptedPresetsJsonDoesNotCrash() {
        val prefs = InMemorySharedPreferences(
            mutableMapOf(ProxyUtil.KEY_PRESETS to "{not-valid-json")
        )
        assertTrue(ProxyUtil.getPresets(prefs).isEmpty())
    }

    private class InMemorySharedPreferences(
        private val map: MutableMap<String, Any?> = mutableMapOf()
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            (map[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") ((map[key] as? MutableSet<String>) ?: defValues)
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
