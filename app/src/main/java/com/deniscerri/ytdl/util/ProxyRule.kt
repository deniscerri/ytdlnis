package com.deniscerri.ytdl.util

object ProxyRule {
    /** Normalizes the proxy preference into a WebView ProxyConfig rule, or null if unset. */
    fun normalize(proxy: String?): String? {
        val value = proxy?.trim().orEmpty()
        if (value.isBlank()) return null
        return if (value.contains("://")) value else "socks5://$value"
    }
}
