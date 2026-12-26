package com.deniscerri.ytdl.util

import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class ProxyPreset(
    val name: String,
    val url: String
)

object ProxyUtil {
    const val KEY_PROXY = "proxy"
    const val KEY_ACTIVE_URL = "proxy_active_url"
    const val KEY_PRESETS = "proxy_presets"

    fun isEnabled(prefs: SharedPreferences): Boolean {
        return !prefs.getString(KEY_PROXY, "").isNullOrBlank()
    }

    fun getPresets(prefs: SharedPreferences): List<ProxyPreset> {
        val list = mutableListOf<ProxyPreset>()
        val raw = prefs.getString(KEY_PRESETS, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JsonParser.parseString(raw).asJsonArray
                for (element in arr) {
                    if (!element.isJsonObject) continue
                    val obj = element.asJsonObject
                    val url = obj.get("url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    if (url.isNotBlank()) {
                        val rawName = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        val name = rawName.ifBlank { defaultLabel(url) }
                        if (list.none { it.url == url }) {
                            list.add(ProxyPreset(name, url))
                        }
                    }
                }
            }
        }

        // Auto-migrate any existing proxy configured in Settings so toggling OFF preserves it.
        val currentProxy = prefs.getString(KEY_PROXY, "")?.trim().orEmpty()
        var migrated = false
        if (currentProxy.isNotBlank() && list.none { it.url == currentProxy }) {
            list.add(0, ProxyPreset(defaultLabel(currentProxy), currentProxy))
            migrated = true
        }
        val activeUrl = prefs.getString(KEY_ACTIVE_URL, "")?.trim().orEmpty()
        if (activeUrl.isNotBlank() && list.none { it.url == activeUrl }) {
            list.add(ProxyPreset(defaultLabel(activeUrl), activeUrl))
            migrated = true
        }
        if (migrated) {
            savePresets(prefs, list)
            if (currentProxy.isNotBlank() && activeUrl.isBlank()) {
                prefs.edit { putString(KEY_ACTIVE_URL, currentProxy) }
            }
        }
        return list
    }

    fun getActiveUrl(prefs: SharedPreferences): String {
        val current = prefs.getString(KEY_PROXY, "")?.trim().orEmpty()
        if (current.isNotBlank()) return current
        val last = prefs.getString(KEY_ACTIVE_URL, "")?.trim().orEmpty()
        if (last.isNotBlank()) return last
        return getPresets(prefs).firstOrNull()?.url.orEmpty()
    }

    fun getActivePreset(prefs: SharedPreferences): ProxyPreset? {
        val presets = getPresets(prefs)
        val activeUrl = getActiveUrl(prefs)
        return presets.firstOrNull { it.url == activeUrl } ?: presets.firstOrNull()
    }

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean): Boolean {
        if (enabled) {
            val url = getActiveUrl(prefs)
            if (url.isBlank()) return false
            prefs.edit {
                putString(KEY_ACTIVE_URL, url)
                putString(KEY_PROXY, url)
            }
            return true
        } else {
            val current = prefs.getString(KEY_PROXY, "")?.trim().orEmpty()
            if (current.isNotBlank()) {
                val presets = getPresets(prefs)
                if (presets.none { it.url == current }) {
                    savePresets(prefs, listOf(ProxyPreset(defaultLabel(current), current)) + presets)
                }
                prefs.edit {
                    putString(KEY_ACTIVE_URL, current)
                    putString(KEY_PROXY, "")
                }
            } else {
                prefs.edit { putString(KEY_PROXY, "") }
            }
            return true
        }
    }

    fun selectPreset(prefs: SharedPreferences, url: String, enable: Boolean = true) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return
        prefs.edit {
            putString(KEY_ACTIVE_URL, trimmed)
            if (enable) {
                putString(KEY_PROXY, trimmed)
            }
        }
    }

    fun addOrUpdatePreset(
        prefs: SharedPreferences,
        name: String,
        url: String,
        activate: Boolean = true
    ) {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isBlank()) return
        val label = name.trim().ifBlank { defaultLabel(trimmedUrl) }
        val presets = getPresets(prefs).toMutableList()
        val existingIdx = presets.indexOfFirst { it.url == trimmedUrl }
        if (existingIdx >= 0) {
            presets[existingIdx] = ProxyPreset(label, trimmedUrl)
        } else {
            presets.add(ProxyPreset(label, trimmedUrl))
        }
        savePresets(prefs, presets)
        if (activate) {
            selectPreset(prefs, trimmedUrl, enable = true)
        }
    }

    fun removePreset(prefs: SharedPreferences, url: String) {
        val trimmed = url.trim()
        val remaining = getPresets(prefs).filterNot { it.url == trimmed }
        savePresets(prefs, remaining)
        val currentProxy = prefs.getString(KEY_PROXY, "")?.trim().orEmpty()
        val currentActive = prefs.getString(KEY_ACTIVE_URL, "")?.trim().orEmpty()
        prefs.edit {
            if (currentProxy == trimmed) {
                putString(KEY_PROXY, "")
            }
            if (currentActive == trimmed) {
                putString(KEY_ACTIVE_URL, remaining.firstOrNull()?.url.orEmpty())
            }
        }
    }

    fun syncFromSettings(prefs: SharedPreferences, newProxyValue: String?) {
        val trimmed = newProxyValue?.trim().orEmpty()
        if (trimmed.isNotBlank()) {
            val presets = getPresets(prefs)
            if (presets.none { it.url == trimmed }) {
                savePresets(prefs, presets + ProxyPreset(defaultLabel(trimmed), trimmed))
            }
            prefs.edit { putString(KEY_ACTIVE_URL, trimmed) }
        }
    }

    private fun savePresets(prefs: SharedPreferences, presets: List<ProxyPreset>) {
        val arr = JsonArray()
        presets.forEach { preset ->
            arr.add(JsonObject().apply {
                addProperty("name", preset.name)
                addProperty("url", preset.url)
            })
        }
        prefs.edit { putString(KEY_PRESETS, arr.toString()) }
    }

    private fun defaultLabel(url: String): String {
        val stripped = url.substringAfter("://", url).trimEnd('/')
        return stripped.ifBlank { url }
    }
}
