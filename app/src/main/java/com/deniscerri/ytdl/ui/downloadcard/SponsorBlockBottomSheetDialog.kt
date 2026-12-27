package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.res.ColorStateList
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.PreviewStream
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.deniscerri.ytdl.util.extractors.SkipSegments
import com.deniscerri.ytdl.util.extractors.SponsorBlockUtil
import com.deniscerri.ytdl.util.extractors.SponsorBlockUtil.CategorySegment
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Picks the SponsorBlock categories to remove, with a preview that plays the item the way it will be downloaded. */
class SponsorBlockBottomSheetDialog(
    private val _item: DownloadItem? = null,
    private val urls: String? = null,
    private val onChanged: ((Set<String>) -> Unit)? = null
) : BottomSheetDialogFragment() {
    private lateinit var player: ExoPlayer
    private lateinit var stream: PreviewStream
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var item: DownloadItem

    private lateinit var frame: View
    private lateinit var seek: Slider
    private lateinit var positionText: TextView
    private lateinit var durationText: TextView
    private lateinit var playBtn: MaterialButton
    private lateinit var loading: View
    private lateinit var categoryList: LinearLayout

    private var found = emptyList<CategorySegment>()
    private val selected = mutableSetOf<String>()
    private var skips = SkipSegments()
    //a segment opened from its time, it plays even if it gets removed
    private var watching: SkipSegments.Segment? = null
    private var seeking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
        super.onCreate(savedInstanceState)
    }

    @SuppressLint("RestrictedApi")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        val view = LayoutInflater.from(context).inflate(R.layout.sponsorblock_sheet, null)
        dialog.setContentView(view)
        dialog.window?.navigationBarColor = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.glass_sheet_bg)

        if (_item == null) {
            dismiss()
            return
        }
        item = _item
        selected.addAll(SponsorBlockUtil.filters(item))

        dialog.setOnShowListener {
            // YTindir: shown just as the screen was turned: this one is gone already
            if (!isAdded) return@setOnShowListener
            // YTindir: a panel of the glass download card
            com.deniscerri.ytdl.util.FloatingNavUtil.styleGlassPanel(view.parent as? View, dialog)
            val displayMetrics = DisplayMetrics()
            requireActivity().windowManager.defaultDisplay.getMetrics(displayMetrics)
            BottomSheetBehavior.from(view.parent as View).peekHeight = displayMetrics.heightPixels
        }

        frame = view.findViewById(R.id.sb_frame)
        seek = view.findViewById(R.id.sb_seek)
        positionText = view.findViewById(R.id.sb_position)
        durationText = view.findViewById(R.id.sb_duration)
        playBtn = view.findViewById(R.id.sb_play)
        loading = view.findViewById(R.id.sb_loading)
        categoryList = view.findViewById(R.id.sb_categories)

        setupPlayer(view)
        showCategories()

        view.findViewById<View>(R.id.sb_ok).setOnClickListener {
            onChanged?.invoke(selected)
            dismiss()
        }

        lifecycleScope.launch {
            found = withContext(Dispatchers.IO) { SponsorBlockUtil.allForItem(requireContext(), item) }
            showCategories()
        }
        stream.load()
    }

    override fun onDestroy() {
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    /** Categories this video has segments of come first, with the times of each */
    private fun showCategories() {
        val values = resources.getStringArray(R.array.sponsorblock_settings_values)
        val names = resources.getStringArray(R.array.sponsorblock_settings_entries)
        categoryList.removeAllViews()
        values.zip(names).sortedBy { (value, _) -> found.none { it.category == value } }.forEach { (value, name) ->
            val segments = found.filter { it.category == value }.map { it.segment }
            val row = layoutInflater.inflate(R.layout.sponsorblock_category_item, categoryList, false) as ViewGroup
            row.findViewById<MaterialCheckBox>(R.id.sb_category).apply {
                text = name
                buttonTintList = ColorStateList.valueOf(SegmentsDrawable.color(value))
                alpha = if (segments.isEmpty()) 0.5f else 1f
                isChecked = value in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(value) else selected.remove(value)
                    updateSkips()
                }
            }
            val times = row.findViewById<ChipGroup>(R.id.sb_times)
            times.isVisible = segments.isNotEmpty()
            segments.forEach { segment ->
                val chip = layoutInflater.inflate(R.layout.suggestion_chip, times, false) as Chip
                chip.text = "${segment.start.toStringTimeStamp()} – ${segment.end.toStringTimeStamp()}"
                chip.setOnClickListener {
                    watching = segment
                    player.seekTo(segment.start)
                    stream.play()
                }
                times.addView(chip)
            }
            categoryList.addView(row)
        }
        updateSkips()
    }

    private fun updateSkips() {
        skips = SkipSegments(found.filter { it.category in selected }.map { it.segment })
        seek.invalidate()
        val total = durationMs()
        val cut = skips.toCut(total)
        durationText.text = total.toStringTimeStamp() + if (cut < total) " (${cut.toStringTimeStamp()})" else ""
    }

    private fun durationMs() = if (player.duration > 0) player.duration else item.duration.convertToTimestamp()

    /** Segments that get removed in full color over the faded ones that stay */
    private fun marks() = found.sortedBy { it.category in selected }.map {
        val color = SegmentsDrawable.color(it.category)
        it.segment to if (it.category in selected) color else ColorUtils.setAlphaComponent(color, 70)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun setupPlayer(view: View) {
        player = VideoPlayerUtil.buildPlayer(requireContext())
        if (item.type == DownloadType.audio) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
        } else {
            val videoView = view.findViewById<PlayerView>(R.id.sb_video)
            videoView.player = player
            videoView.setOnClickListener { playBtn.performClick() }
        }

        stream = PreviewStream(requireContext(), player, lifecycleScope, urls,
            fetchUrls = { resultViewModel.getStreamingUrlAndChapters(item.url).first },
            onLoading = { loading ->
                if (loading) frame.isVisible = item.type != DownloadType.audio
                updateLoading()
            },
            onFailed = {
                //the categories can still be picked without it
                frame.isVisible = false
                Toast.makeText(requireContext(), R.string.preview_unavailable, Toast.LENGTH_LONG).show()
            }
        )

        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                VideoPlayerUtil.fitPreviewFrame(frame, videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playBtn.setIconResource(if (isPlaying) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updateLoading()
                if (playbackState == Player.STATE_READY && player.duration > 0) {
                    seek.valueTo = player.duration.toFloat()
                    seek.isEnabled = true
                    updateSkips()
                }
            }
        })

        playBtn.setOnClickListener { if (player.isPlaying) player.pause() else stream.play() }
        //in cut time, rewinding into a skipped segment would only skip forward again
        view.findViewById<View>(R.id.sb_rewind).setOnClickListener {
            watching = null
            player.seekTo(skips.toVideo(max(0, skips.toCut(player.currentPosition) - 10_000)))
        }
        view.findViewById<View>(R.id.sb_forward).setOnClickListener {
            watching = null
            player.seekTo(min(durationMs(), skips.toVideo(skips.toCut(player.currentPosition) + 10_000)))
        }

        seek.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                seeking = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                watching = null
                player.seekTo(slider.value.toLong())
                seeking = false
            }
        })
        seek.addOnChangeListener { _, value, fromUser ->
            if (fromUser) positionText.text = value.toLong().toStringTimeStamp()
        }
        seek.valueTo = max(1L, item.duration.convertToTimestamp()).toFloat()
        seek.trackActiveTintList = SegmentsDrawable.neutralTrack(seek)
        seek.foreground = SegmentsDrawable(seek, { seek.valueTo }, { seek.trackWidth }, { seek.trackHeight }, { seek.trackHeight / 2 }, ::marks)

        lifecycleScope.launch {
            while (isActive) {
                val position = player.currentPosition
                if (watching?.let { position < it.start || position >= it.end } == true) watching = null
                if (player.isPlaying && !seeking && watching == null) skips.skipTo(position)?.let { player.seekTo(it) }
                if (!seeking) {
                    positionText.text = player.currentPosition.toStringTimeStamp()
                    if (seek.isEnabled) seek.value = player.currentPosition.coerceIn(0, seek.valueTo.toLong()).toFloat()
                }
                delay(100)
            }
        }
    }

    private fun updateLoading() {
        loading.isVisible = stream.loading || player.playbackState == Player.STATE_BUFFERING
        playBtn.visibility = if (loading.isVisible) View.INVISIBLE else View.VISIBLE
    }
}
