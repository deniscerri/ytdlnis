package com.deniscerri.ytdl.util.extractors.newpipe.potoken

import android.util.Log
import android.webkit.CookieManager
import com.deniscerri.ytdl.App
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.time.Instant

/**
 * One BotGuard WebView shared by everything that needs web poTokens (NewPipe extractor and the yt-dlp plugin server),
 * recreated when it expires or breaks.
 */
object WebPoTokenMinter {
    private const val TAG = "WebPoTokenMinter"
    private const val INIT_TIMEOUT_MS = 30_000L
    private const val MINT_TIMEOUT_MS = 15_000L

    val supportsWebView by lazy { runCatching { CookieManager.getInstance() }.isSuccess }

    private val mutex = Mutex()
    private var generator: PoTokenWebView? = null

    data class MintedToken(val poToken: String, val expiresAt: Instant)

    /**
     * Mints a poToken bound to [identifier] (visitor data, data sync id or video id).
     * Retries once on a fresh WebView if the current one fails, since WebView content can be lost in the background.
     */
    suspend fun mint(identifier: String): MintedToken {
        if (!supportsWebView) throw PoTokenException("WebView is not available on this device")

        val (current, isNew) = getGenerator(broken = null)
        return try {
            mintWith(current, identifier)
        } catch (e: Exception) {
            if (isNew || e is BadWebViewException || (e is CancellationException && e !is TimeoutCancellationException)) throw e
            Log.e(TAG, "Failed to obtain poToken, retrying with a new WebView", e)
            mintWith(getGenerator(broken = current).first, identifier)
        }
    }

    private suspend fun mintWith(gen: PoTokenWebView, identifier: String): MintedToken {
        val token = withTimeout(MINT_TIMEOUT_MS) { gen.generatePoToken(identifier) }
        return MintedToken(token, gen.expirationInstant)
    }

    /** @return the shared generator and whether it was just created */
    private suspend fun getGenerator(broken: PoTokenWebView?): Pair<PoTokenWebView, Boolean> = mutex.withLock {
        generator?.let { current ->
            if (current !== broken && !current.isExpired()) return@withLock current to false
            withContext(Dispatchers.Main) { current.close() }
        }
        generator = null
        val fresh = withTimeout(INIT_TIMEOUT_MS) { PoTokenWebView.getNewPoTokenGenerator(App.instance) }
        generator = fresh
        fresh to true
    }
}
