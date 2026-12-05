package com.deniscerri.ytdl.util.extractors.newpipe.potoken

import android.util.Log
import com.deniscerri.ytdl.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.time.Instant

class NewPipePoTokenGenerator : PoTokenProvider {
    val TAG = NewPipePoTokenGenerator::class.simpleName

    private val streamingLock = Mutex()
    private var visitorData: String? = null
    private var streamingPot: String? = null
    private var streamingPotExpiresAt: Instant = Instant.MIN

    // must not be called from the main thread, the WebView needs it free
    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        if (!WebPoTokenMinter.supportsWebView) return null

        return runCatching {
            runBlocking { getWebClientPoTokenImpl(videoId) }
        }.onFailure {
            Log.e(TAG, "Could not obtain poToken", it)
        }.getOrNull()
    }

    private suspend fun getWebClientPoTokenImpl(videoId: String): PoTokenResult {
        val (currentVisitorData, currentStreamingPot) = streamingLock.withLock {
            if (visitorData == null || Instant.now().isAfter(streamingPotExpiresAt)) {
                val newVisitorData = withContext(Dispatchers.IO) { fetchVisitorData() }
                // the streaming poToken is bound to this visitor data
                val minted = WebPoTokenMinter.mint(newVisitorData)
                visitorData = newVisitorData
                streamingPot = minted.poToken
                streamingPotExpiresAt = minted.expiresAt
            }
            visitorData!! to streamingPot!!
        }

        val playerPot = WebPoTokenMinter.mint(videoId).poToken

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "poToken for $videoId: playerPot=$playerPot, streamingPot=$currentStreamingPot, visitor_data=$currentVisitorData")
        }

        return PoTokenResult(currentVisitorData, playerPot, currentStreamingPot)
    }

    private fun fetchVisitorData(): String {
        val innertubeClientRequestInfo = InnertubeClientRequestInfo.ofWebClient()
        innertubeClientRequestInfo.clientInfo.clientVersion = YoutubeParsingHelper.getClientVersion()

        return YoutubeParsingHelper.getVisitorDataFromInnertube(
            innertubeClientRequestInfo,
            NewPipe.getPreferredLocalization(),
            NewPipe.getPreferredContentCountry(),
            YoutubeParsingHelper.getYouTubeHeaders(),
            YoutubeParsingHelper.YOUTUBEI_V1_URL,
            null,
            false
        )
    }
}
