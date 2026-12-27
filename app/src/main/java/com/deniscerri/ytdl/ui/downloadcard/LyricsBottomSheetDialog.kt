package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.database.enums.LyricsLevel
import com.deniscerri.ytdl.database.enums.LyricsProvider
import com.deniscerri.ytdl.database.models.LrcLine
import com.deniscerri.ytdl.database.models.Lyrics
import com.deniscerri.ytdl.util.extractors.SkipSegments
import com.deniscerri.ytdl.util.extractors.SponsorBlockUtil
import com.deniscerri.ytdl.util.extractors.lyrics.LyricsUtil
import com.deniscerri.ytdl.util.PreviewStream
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class LyricsBottomSheetDialog(
    private val _item: DownloadItem? = null,
    private val urls: String? = null,
    private val onChanged: (() -> Unit)? = null
) : BottomSheetDialogFragment() {
    private lateinit var behavior: BottomSheetBehavior<View>
    private lateinit var player: ExoPlayer
    private lateinit var stream: PreviewStream
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var item: DownloadItem

    private lateinit var lyricsList: RecyclerView
    private lateinit var lyricsProgress: ProgressBar
    private lateinit var lyricsMessage: TextView
    private lateinit var matchText: TextView
    private lateinit var seek: Slider
    private lateinit var positionText: TextView
    private lateinit var durationText: TextView
    private lateinit var playBtn: MaterialButton
    private lateinit var audioLoading: View
    private lateinit var offsetSection: View
    private lateinit var offsetValue: TextView
    private lateinit var embedSwitch: MaterialSwitch
    private lateinit var saveLrcSwitch: MaterialSwitch

    private val adapter = LyricsAdapter { line -> seekToLine(line) }
    private lateinit var lyricsUtil: LyricsUtil
    private var lyrics: Lyrics? = null
    //search results per provider and query, kept while the sheet is open so switching tabs does not search again
    private val searchCache = mutableMapOf<Pair<LyricsProvider, String>, List<Lyrics>>()
    private var lastSearchTab: LyricsProvider? = null
    private var offset = 0L
    private var lastQuery: String? = null
    //artist and track the automatic match searched with, the manual search starts from it
    private var matchQuery: String? = null
    private var seeking = false
    //parts SponsorBlock removes from the download. Lyrics are timed to what is left, the preview plays the whole video
    private var skips = SkipSegments()
    private var lastUserScroll = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
        lyricsUtil = LyricsUtil(requireContext())
        super.onCreate(savedInstanceState)
    }

    @SuppressLint("RestrictedApi", "SetTextI18n")
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        val view = LayoutInflater.from(context).inflate(R.layout.lyrics_sheet, null)
        dialog.setContentView(view)
        dialog.window?.navigationBarColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.glass_sheet_bg)

        if (_item == null) {
            dismiss()
            return
        }
        item = _item
        offset = item.audioPreferences.lyricsOffset

        dialog.setOnShowListener {
            // YTindir: shown just as the screen was turned: this one is gone already
            if (!isAdded) return@setOnShowListener
            behavior = BottomSheetBehavior.from(view.parent as View)
            // YTindir: a panel of the glass download card
            com.deniscerri.ytdl.util.FloatingNavUtil.styleGlassPanel(view.parent as? View, dialog)
            val displayMetrics = DisplayMetrics()
            requireActivity().windowManager.defaultDisplay.getMetrics(displayMetrics)
            behavior.peekHeight = displayMetrics.heightPixels
        }

        player = VideoPlayerUtil.buildPlayer(requireContext())
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()

        lyricsList = view.findViewById(R.id.lyrics_list)
        lyricsProgress = view.findViewById(R.id.lyrics_progress)
        lyricsMessage = view.findViewById(R.id.lyrics_message)
        matchText = view.findViewById(R.id.lyrics_match)
        seek = view.findViewById(R.id.lyrics_seek)
        positionText = view.findViewById(R.id.lyrics_position)
        durationText = view.findViewById(R.id.lyrics_duration)
        playBtn = view.findViewById(R.id.lyrics_play)
        audioLoading = view.findViewById(R.id.lyrics_audio_loading)
        offsetSection = view.findViewById(R.id.lyrics_offset_section)
        offsetValue = view.findViewById(R.id.offset_value)
        embedSwitch = view.findViewById(R.id.embed_lyrics)
        saveLrcSwitch = view.findViewById(R.id.save_lrc)

        setupList()
        setupPlayer(view)
        setupOffset(view)
        setupSwitches(view)

        view.findViewById<Button>(R.id.lyrics_search).setOnClickListener { showSearchDialog() }
        view.findViewById<Button>(R.id.lyrics_done).setOnClickListener { dismiss() }

        loadLyrics()
        stream.load()
    }

    override fun onDestroy() {
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    private fun setupList() {
        lyricsList.layoutManager = LinearLayoutManager(requireContext())
        lyricsList.adapter = adapter
        lyricsList.itemAnimator = null
        //padding so the first and last lines can reach the middle of the card
        val pad = (130 * resources.displayMetrics.density).toInt()
        lyricsList.setPadding(0, pad, 0, pad)
        lyricsList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) lastUserScroll = System.currentTimeMillis()
            }
        })
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun setupPlayer(view: View) {
        stream = PreviewStream(requireContext(), player, lifecycleScope, urls,
            fetchUrls = { resultViewModel.getStreamingUrlAndChapters(item.url).first },
            onLoading = { updateAudioLoading() },
            onFailed = { Toast.makeText(requireContext(), R.string.lyrics_no_preview, Toast.LENGTH_LONG).show() }
        )

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playBtn.setIconResource(if (isPlaying) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updateAudioLoading()
                if (playbackState == Player.STATE_READY && player.duration > 0) {
                    seek.valueTo = player.duration.toFloat()
                    seek.isEnabled = true
                    updateDurationText()
                }
            }
        })

        playBtn.setOnClickListener { if (player.isPlaying) player.pause() else stream.play() }
        view.findViewById<View>(R.id.lyrics_rewind).setOnClickListener {
            //in cut time, rewinding into a skipped segment would only skip forward again
            player.seekTo(skips.toVideo(max(0, skips.toCut(player.currentPosition) - 10_000)))
        }
        view.findViewById<View>(R.id.lyrics_forward).setOnClickListener {
            val end = if (player.duration > 0) player.duration else Long.MAX_VALUE
            player.seekTo(min(end, skips.toVideo(skips.toCut(player.currentPosition) + 10_000)))
        }

        seek.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                seeking = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                player.seekTo(slider.value.toLong())
                seeking = false
            }
        })
        seek.addOnChangeListener { _, value, fromUser ->
            if (fromUser) positionText.text = value.toLong().toStringTimeStamp()
        }

        seek.valueTo = max(1L, item.duration.convertToTimestamp()).toFloat()
        seek.foreground = SegmentsDrawable(seek, { seek.valueTo }, { seek.trackWidth }, { seek.trackHeight }, { seek.trackHeight / 2 }, { SegmentsDrawable.removed(skips) })
        updateDurationText()

        lifecycleScope.launch {
            while (isActive) {
                if (player.isPlaying && !seeking) skips.skipTo(player.currentPosition)?.let { player.seekTo(it) }
                val position = player.currentPosition
                if (!seeking) {
                    positionText.text = position.toStringTimeStamp()
                    if (seek.isEnabled) seek.value = position.coerceIn(0, seek.valueTo.toLong()).toFloat()
                }
                updateCurrentLine(position)
                delay(100)
            }
        }
    }

    private fun durationMs() = if (player.duration > 0) player.duration else item.duration.convertToTimestamp()

    /** Full length, then what is left of it after the skipped segments */
    private fun updateDurationText() {
        val total = durationMs()
        val cut = skips.toCut(total)
        durationText.text = total.toStringTimeStamp() + if (cut < total) " (${cut.toStringTimeStamp()})" else ""
    }

    private fun updateAudioLoading() {
        val loading = stream.loading || player.playbackState == Player.STATE_BUFFERING
        audioLoading.isVisible = loading
        playBtn.visibility = if (loading) View.INVISIBLE else View.VISIBLE
    }

    private fun setupOffset(view: View) {
        fun change(delta: Long) {
            offset = (offset + delta).coerceIn(-30_000L, 30_000L)
            item.audioPreferences.lyricsOffset = offset
            onChanged?.invoke()
            updateOffsetText()
            //force the highlighted line to be recalculated with the new offset
            adapter.setCurrent(-1)
            updateCurrentLine(player.currentPosition)
        }
        view.findViewById<View>(R.id.offset_minus_big).setOnClickListener { change(-500) }
        view.findViewById<View>(R.id.offset_minus).setOnClickListener { change(-100) }
        view.findViewById<View>(R.id.offset_plus).setOnClickListener { change(100) }
        view.findViewById<View>(R.id.offset_plus_big).setOnClickListener { change(500) }
        offsetValue.setOnClickListener { change(-offset) }
        updateOffsetText()
    }

    private fun updateOffsetText() {
        offsetValue.text = String.format(Locale.US, if (offset == 0L) "%.1fs" else "%+.1fs", offset / 1000.0)
    }

    private fun setupSwitches(view: View) {
        val prefs = item.audioPreferences
        embedSwitch.isChecked = prefs.embedLyrics
        saveLrcSwitch.isChecked = prefs.saveLrc
        embedSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.embedLyrics = checked
            onChanged?.invoke()
        }
        saveLrcSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.saveLrc = checked
            onChanged?.invoke()
        }
    }

    /** The item's lyrics. Its segments are needed first, the lyrics have to fit what is left after them. */
    private suspend fun itemLyrics(): Lyrics? {
        val found = SponsorBlockUtil.forItem(requireContext(), item)
        withContext(Dispatchers.Main) {
            skips = found
            if (skips.byCategory.isNotEmpty()) seek.trackActiveTintList = SegmentsDrawable.neutralTrack(seek)
            seek.invalidate()
            updateDurationText()
        }
        val match = lyricsUtil.forItem(item, found.toCut(item.duration.convertToTimestamp()))
        matchQuery = match.query
        return match.lyrics
    }

    private fun loadLyrics(search: suspend () -> Lyrics? = ::itemLyrics) {
        lyricsProgress.isVisible = true
        lyricsMessage.isVisible = false
        lifecycleScope.launch {
            val found = try {
                withContext(Dispatchers.IO) { search() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
            lyricsProgress.isVisible = false
            if (isAdded) showLyrics(found)
        }
    }

    private fun showLyrics(found: Lyrics?) {
        lyrics = found
        val prefs = item.audioPreferences
        if (found == null) {
            prefs.lyricsId = ""
            prefs.lyricsProvider = ""
            adapter.submit(emptyList(), false)
            //no title means the item data was never loaded, so there was nothing to match with
            lyricsMessage.setText(if (item.title.isBlank()) R.string.lyrics_need_item_data else R.string.lyrics_not_found)
            lyricsMessage.isVisible = true
            offsetSection.isVisible = false
            matchText.text = getString(R.string.embed_lyrics_summary)
            return
        }

        lyricsMessage.isVisible = false
        prefs.lyricsId = found.id
        prefs.lyricsProvider = found.provider.key
        //opening the sheet and finding lyrics means the user wants them
        if (!prefs.embedLyrics && !prefs.saveLrc) {
            embedSwitch.isChecked = true
        }
        onChanged?.invoke()

        matchText.text = listOf(found.artistName, found.trackName).filter { it.isNotBlank() }.joinToString(" - ")
            .ifBlank { getString(R.string.lyrics_from, found.provider.label) }
        //the shown lyrics are saved as the item's lyrics id, and the download embeds them at their own detail
        offsetSection.isVisible = found.isSynced
        saveLrcSwitch.isEnabled = found.isSynced
        if (found.isSynced) {
            adapter.submit(found.synced, true)
        } else {
            adapter.submit(found.plain.lines().map { LrcLine(0, it) }, false)
            Toast.makeText(requireContext(), R.string.lyrics_unsynced, Toast.LENGTH_SHORT).show()
        }
        updateCurrentLine(player.currentPosition)
    }

    private fun updateCurrentLine(position: Long) {
        val synced = lyrics?.synced ?: return
        if (synced.isEmpty()) return
        //line is active once position reaches its timestamp + offset
        val target = skips.toCut(position) - offset
        var lo = 0
        var hi = synced.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (synced[mid].timeMs <= target) {
                idx = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        val sung = if (idx >= 0) synced[idx].words.count { it.timeMs <= target } else 0
        if (idx == adapter.current) {
            adapter.setSungWords(sung)
            return
        }
        adapter.setCurrent(idx, sung)
        if (idx >= 0 && System.currentTimeMillis() - lastUserScroll > 3000) scrollToCenter(idx)
    }

    private fun scrollToCenter(position: Int) {
        val scroller = object : LinearSmoothScroller(requireContext()) {
            override fun calculateDtToFit(viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int, snapPreference: Int): Int {
                return (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)
            }

            override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float {
                return 80f / displayMetrics.densityDpi
            }
        }
        scroller.targetPosition = position
        lyricsList.layoutManager?.startSmoothScroll(scroller)
    }

    private fun seekToLine(index: Int) {
        val synced = lyrics?.synced ?: return
        if (index !in synced.indices) return
        player.seekTo(skips.toVideo(max(0, synced[index].timeMs + offset)))
        player.play()
        lastUserScroll = 0
    }

    /** One tab per provider, the preferred one first. A tab searches when first opened and keeps its results. */
    private fun showSearchDialog() {
        val view = LayoutInflater.from(requireContext()).inflate(R.layout.lyrics_search_dialog, null)
        val input = view.findViewById<EditText>(R.id.lyrics_query)
        val tabs = view.findViewById<TabLayout>(R.id.lyrics_tabs)
        val list = view.findViewById<ListView>(R.id.lyrics_results)
        val progress = view.findViewById<View>(R.id.lyrics_results_progress)
        val message = view.findViewById<TextView>(R.id.lyrics_results_message)
        val providers = lyricsUtil.providers(item.url)
        input.setText(lastQuery ?: matchQuery ?: "${item.author} ${item.title}".trim())

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lyrics)
            .setView(view)
            .setNegativeButton(R.string.cancel) { _, _ -> }
            .create()

        fun show(provider: LyricsProvider) {
            val query = input.text.toString().trim()
            lastQuery = query
            lastSearchTab = provider
            //youtube music has one result, the current video's lyrics
            val key = provider to if (provider == LyricsProvider.YOUTUBE_MUSIC) "" else query
            val cached = searchCache[key]
            list.adapter = resultsAdapter(cached ?: emptyList())
            list.setOnItemClickListener { _, _, which, _ ->
                val picked = (searchCache[key] ?: return@setOnItemClickListener)[which]
                dialog.dismiss()
                loadLyrics { lyricsUtil.load(picked) }
            }
            message.isVisible = cached?.isEmpty() == true
            message.setText(R.string.lyrics_not_found)
            progress.isVisible = cached == null
            if (cached != null || (query.isBlank() && provider != LyricsProvider.YOUTUBE_MUSIC)) {
                progress.isVisible = false
                return
            }

            lifecycleScope.launch {
                val results = try {
                    withContext(Dispatchers.IO) { lyricsUtil.search(provider, query, item.url) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                    //not cached, so opening the tab again retries
                    if (lastSearchTab == provider && lastQuery == query) {
                        progress.isVisible = false
                        message.isVisible = true
                        message.text = e.message ?: getString(R.string.lyrics_not_found)
                    }
                    return@launch
                }
                searchCache[key] = results
                //the user may have moved to another tab or query meanwhile
                if (lastSearchTab == provider && lastQuery == query) show(provider)
            }
        }

        providers.forEach { tabs.addTab(tabs.newTab().setText(it.label)) }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = show(providers[tab.position])
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        val search = { show(providers[tabs.selectedTabPosition.coerceAtLeast(0)]) }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) search()
            actionId == EditorInfo.IME_ACTION_SEARCH
        }
        view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.lyrics_query_layout)
            .setEndIconOnClickListener { search() }

        dialog.show()
        val startTab = providers.indexOf(lastSearchTab).coerceAtLeast(0)
        tabs.getTabAt(startTab)?.select()
        //selecting the already selected first tab does not fire the listener
        if (startTab == 0) show(providers[0])
    }

    private fun resultsAdapter(results: List<Lyrics>): ArrayAdapter<Lyrics> {
        val itemSeconds = (skips.toCut(item.duration.convertToTimestamp()) / 1000).toInt()
        return object : ArrayAdapter<Lyrics>(requireContext(), 0, results) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: LayoutInflater.from(context).inflate(R.layout.lyrics_search_result_item, parent, false)
                val r = getItem(position)!!
                row.findViewById<TextView>(R.id.result_title).text = r.trackName.ifBlank { r.provider.label }
                row.findViewById<TextView>(R.id.result_subtitle).text =
                    listOf(r.artistName, r.albumName).filter { it.isNotBlank() }.joinToString(" • ")

                val info = mutableListOf<String>()
                when (r.level) {
                    LyricsLevel.WORD -> info.add(getString(R.string.lyrics_word_synced))
                    LyricsLevel.LINE -> info.add(getString(R.string.lyrics_synced))
                    LyricsLevel.PLAIN -> info.add(getString(R.string.lyrics_plain))
                    null -> {}
                }
                if (r.durationSec > 0) {
                    var runtime = (r.durationSec * 1000L).toStringTimeStamp()
                    if (itemSeconds > 0) {
                        val diff = r.durationSec - itemSeconds
                        runtime += if (diff == 0) " (=)" else " (${if (diff > 0) "+" else ""}${diff}s)"
                    }
                    info.add(runtime)
                }
                row.findViewById<TextView>(R.id.result_info).text = info.joinToString(" • ")

                row.findViewById<TextView>(R.id.result_preview).apply {
                    val preview = (if (r.isSynced) r.synced.map { it.text } else r.plain.lines())
                        .filter { it.isNotBlank() }.take(2).joinToString("\n")
                    text = preview
                    isVisible = preview.isNotBlank()
                }
                return row
            }
        }
    }

    private class LyricsAdapter(
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<LyricsAdapter.Holder>() {
        private var lines: List<LrcLine> = emptyList()
        private var highlight = false
        var current = -1
            private set
        //words of the current line that have been sung, for word timed lyrics
        private var sungWords = 0

        class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        @SuppressLint("NotifyDataSetChanged")
        fun submit(newLines: List<LrcLine>, highlightCurrent: Boolean) {
            lines = newLines
            highlight = highlightCurrent
            current = -1
            sungWords = 0
            notifyDataSetChanged()
        }

        fun setCurrent(index: Int, sung: Int = 0) {
            val old = current
            current = index
            sungWords = sung
            if (old >= 0) notifyItemChanged(old, ANIMATE)
            if (index >= 0) notifyItemChanged(index, ANIMATE)
        }

        fun setSungWords(sung: Int) {
            if (sung == sungWords || current < 0 || lines[current].words.isEmpty()) return
            sungWords = sung
            notifyItemChanged(current, WORDS)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val tv = LayoutInflater.from(parent.context).inflate(R.layout.lyrics_line_item, parent, false) as TextView
            return Holder(tv).also { h ->
                tv.setOnClickListener {
                    val pos = h.bindingAdapterPosition
                    if (highlight && pos != RecyclerView.NO_POSITION) onClick(pos)
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) = bind(holder, position, false)

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == WORDS }) holder.text.text = lineText(holder.text, position)
            else bind(holder, position, payloads.isNotEmpty())
        }

        /** The current word timed line has its unsung words dimmed. */
        private fun lineText(tv: TextView, position: Int): CharSequence {
            val line = lines[position]
            if (position != current || line.words.isEmpty()) return line.text.ifBlank { "♪" }
            val text = SpannableStringBuilder()
            line.words.forEachIndexed { i, w ->
                val start = text.length
                text.append(w.text)
                if (i >= sungWords) {
                    val color = tv.textColors.defaultColor
                    text.setSpan(ForegroundColorSpan(ColorUtils.setAlphaComponent(color, 100)), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            return text
        }

        private fun bind(holder: Holder, position: Int, animate: Boolean) {
            val tv = holder.text
            tv.text = lineText(tv, position)
            val active = !highlight || position == current
            val alpha = if (active) 1f else 0.4f
            val scale = if (highlight && active) 1.1f else 1f
            tv.animate().cancel()
            if (animate) {
                tv.animate().alpha(alpha).scaleX(scale).scaleY(scale).setDuration(250).start()
            } else {
                tv.alpha = alpha
                tv.scaleX = scale
                tv.scaleY = scale
            }
        }

        override fun getItemCount() = lines.size

        companion object {
            private const val ANIMATE = "animate"
            private const val WORDS = "words"
        }
    }
}
