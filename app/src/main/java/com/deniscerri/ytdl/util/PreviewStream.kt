package com.deniscerri.ytdl.util

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem.fromUri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plays the stream of an item in a preview.
 * The links the item has can be expired or refused, new ones are fetched when they fail. YouTube sometimes refuses
 * those too, so that happens up to [MAX_FETCHES] times. After that [play] tries again.
 */
@OptIn(UnstableApi::class)
class PreviewStream(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val knownUrls: String?,
    private val fetchUrls: suspend () -> List<String>,
    private val onLoading: (Boolean) -> Unit,
    private val onFailed: () -> Unit
) {
    var loading = false
        private set
    private var fetches = 0

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!scope.isActive) return
                if (fetches < MAX_FETCHES) load(true) else onFailed()
            }
        })
    }

    fun load(fresh: Boolean = knownUrls.isNullOrBlank()) {
        if (fresh) fetches++
        loading = true
        onLoading(true)
        scope.launch {
            val failed = try {
                val urls = withContext(Dispatchers.IO) { if (fresh) fetchUrls() else knownUrls!!.split("\n") }
                    .filter { it.isNotBlank() }
                if (urls.isEmpty()) throw Exception("No Data found!")

                val factory = DefaultMediaSourceFactory(context)
                val sources = urls.map { factory.createMediaSource(fromUri(Uri.parse(it))) }
                //keeps the position, both for a retry and for seeks done before this is loaded
                player.setMediaSource(if (sources.size == 2) MergingMediaSource(sources[0], sources[1]) else sources[0], false)
                player.prepare()
                player.play()
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                true
            }
            loading = false
            onLoading(false)
            if (failed) onFailed()
        }
    }

    fun play() {
        //nothing is loaded after an error
        if (player.playbackState == Player.STATE_IDLE && !loading) {
            fetches = 0
            load(true)
        } else player.play()
    }

    private companion object {
        const val MAX_FETCHES = 2
    }
}
