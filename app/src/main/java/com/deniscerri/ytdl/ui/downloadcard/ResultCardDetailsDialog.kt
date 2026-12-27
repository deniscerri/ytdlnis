package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.receiver.ShareActivity
import android.content.ComponentName
import androidx.appcompat.widget.TooltipCompat
import android.widget.Toast
import android.content.ActivityNotFoundException
import android.annotation.SuppressLint
import android.app.Dialog
import android.app.DownloadManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.provider.Settings
import android.view.Gravity
import android.view.OrientationEventListener
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.ui.DefaultTrackNameProvider
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import androidx.navigation.fragment.findNavController
import androidx.paging.filter
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.work.WorkManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel
import com.deniscerri.ytdl.ui.adapter.ActiveDownloadMinifiedAdapter
import com.deniscerri.ytdl.ui.adapter.GenericDownloadAdapter
import com.deniscerri.ytdl.util.Extensions.setFullScreen
import com.deniscerri.ytdl.util.FloatingNavUtil
import com.deniscerri.ytdl.util.GlassBackdrop
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.deniscerri.ytdl.util.YoutubeThumbnail
import com.deniscerri.ytdl.util.PreviewPlayer
import com.deniscerri.ytdl.util.WorkerEventBus
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.squareup.picasso.Picasso
import it.xabaras.android.recyclerview.swipedecorator.RecyclerViewSwipeDecorator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext


class ResultCardDetailsDialog : BottomSheetDialogFragment(), GenericDownloadAdapter.OnItemClickListener, ActiveDownloadMinifiedAdapter.OnItemClickListener {
    private lateinit var notificationUtil: NotificationUtil
    private lateinit var videoView: PlayerView
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var ytdlpViewModel: YTDLPViewModel
    private lateinit var downloadCardViewModel: DownloadCardViewModel

    private lateinit var activeAdapter: ActiveDownloadMinifiedAdapter
    private lateinit var queuedAdapter: GenericDownloadAdapter

    private lateinit var downloadManager: DownloadManager

    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var dialogView : View
    private lateinit var item: ResultItem
    // YTindir: the blurred cover behind the card's top
    private var backdrop: GlassBackdrop? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationUtil = NotificationUtil(requireActivity())
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
        ytdlpViewModel = ViewModelProvider(this)[YTDLPViewModel::class.java]
        downloadCardViewModel = ViewModelProvider(requireActivity())[DownloadCardViewModel::class.java]
        downloadManager = requireContext().getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        // Inflate the layout to use as dialog or embedded fragment
        dialogView =  inflater.inflate(R.layout.result_card_details, container, false)
        return dialogView
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        return dialog
    }


    @SuppressLint("RestrictedApi", "SetTextI18n", "UseGetLayoutInflater")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        val view = LayoutInflater.from(context).inflate(R.layout.result_card_details, null)
        dialog.setContentView(view)
        // YTindir: the navigation bar in the glass card's colour
        dialog.window?.navigationBarColor = ContextCompat.getColor(requireContext(), R.color.glass_sheet_bg)

        dialog.setOnShowListener {
            // YTindir: shown just as the screen was turned: this one is gone already
            if (!isAdded) return@setOnShowListener
            val sheet = dialogView.parent as View
            val behavior = BottomSheetBehavior.from(sheet)
            // YTindir: the glass card's colour, round top corners and the blurred cover behind its top
            backdrop = FloatingNavUtil.styleGlassSheet(sheet, dialogView).also { b ->
                if (::item.isInitialized) b.load(item.thumb)
            }
            val displayMetrics = DisplayMetrics()
            requireActivity().windowManager.defaultDisplay.getMetrics(displayMetrics)
            if(resources.getBoolean(R.bool.isTablet) || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE){
                dialog.setFullScreen()
            } else {
                // the whole card at once, under the app's top bar; a swipe down closes it
                behavior.skipCollapsed = true
                behavior.maxHeight = FloatingNavUtil.glassSheetMaxHeight(requireActivity())
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                sheet.requestLayout()
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val i = if (Build.VERSION.SDK_INT >= 33){
            arguments?.getParcelable("result", ResultItem::class.java)
        }else{
            arguments?.getParcelable<ResultItem>("result")
        }

        if (i == null) {
            dismiss()
            return
        }

        item = i

        //remove outdated player url of 1hr so it can refetch it in the player
        // YTindir: creationTime is in seconds; a link older than an hour has expired
        if (item.creationTime < System.currentTimeMillis() / 1000 - 3600) item.urls = ""

        activeAdapter = ActiveDownloadMinifiedAdapter(this,requireActivity())
        queuedAdapter = GenericDownloadAdapter(this,requireActivity())

        val downloadThumb = view.findViewById<Chip>(R.id.download_thumb)
        val shareLink = view.findViewById<Chip>(R.id.share_link)
        videoView = view.findViewById(R.id.video_view)
        // YTindir: the cover in the player's overlay: over the video's surface (a SurfaceView shows black
        // until its first frame, even under a view behind it) and under the controls. It never sizes the
        // player, so hiding it can't fold the player up.
        val cover = ImageView(requireContext()).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        videoView.overlayFrameLayout?.addView(cover, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val playerError = view.findViewById<TextView>(R.id.player_error)
        val title = view.findViewById<TextView>(R.id.title)
        val bottomInfo = view.findViewById<TextView>(R.id.bottom_info)
        val downloadMusic = view.findViewById<Button>(R.id.download_music)
        val downloadVideo = view.findViewById<Button>(R.id.download_video)

        val runningRecycler = view.findViewById<RecyclerView>(R.id.running_recycler)
        val running = view.findViewById<TextView>(R.id.running)
        val queuedRecycler = view.findViewById<RecyclerView>(R.id.queued_recycler)
        val queued = view.findViewById<TextView>(R.id.queued)

        runningRecycler.adapter = activeAdapter
        runningRecycler.layoutManager = GridLayoutManager(context, 1)

        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        if (preferences.getBoolean("swipe_gestures", true)){
            val itemTouchHelper = ItemTouchHelper(simpleCallback)
            itemTouchHelper.attachToRecyclerView(queuedRecycler)
        }

        queuedRecycler.adapter = queuedAdapter
        queuedRecycler.layoutManager = GridLayoutManager(context, resources.getInteger(R.integer.grid_size))

        lifecycleScope.launch {
            downloadViewModel.activeDownloads.map { it.filter { d -> d.url == item.url } }.collectLatest {
                delay(500)
                activeAdapter.submitList(it)
                if (it.isEmpty()){
                    running.visibility = View.GONE
                    runningRecycler.visibility = View.GONE
                }else{
                    running.visibility = View.VISIBLE
                    runningRecycler.visibility = View.VISIBLE
                }
            }
        }

        WorkManager.getInstance(requireContext())
            .getWorkInfosByTagLiveData("download")
            .observe(viewLifecycleOwner){ list ->
                list.forEach {work ->
                    if (work == null) return@forEach
                    val id = work.progress.getLong("id", 0L)
                    if(id == 0L) return@forEach

                    val progress = work.progress.getInt("progress", 0)
                    val progressBar = view.findViewWithTag<LinearProgressIndicator>("$id##progress")
                    requireActivity().runOnUiThread {
                        try {
                            progressBar?.setProgressCompat(progress, true)
                        }catch (ignored: Exception) {}
                    }
                }
            }

        lifecycleScope.launch {
            downloadViewModel.queuedDownloads.map { it.filter { d -> d.url == item.url } }.collectLatest {
                queuedAdapter.submitData(it)
            }
        }

        queuedAdapter.addLoadStateListener { loadState ->
            lifecycleScope.launch {
                if (loadState.append.endOfPaginationReached )
                {
                    if (queuedAdapter.itemCount < 1){
                        queued.visibility = View.GONE
                        queuedRecycler.visibility = View.GONE
                    }else{
                        queued.visibility = View.VISIBLE
                        queuedRecycler.visibility = View.VISIBLE
                    }
                }
            }
        }


        downloadThumb.isVisible = item.thumb.isNotBlank()
        // YTindir: the largest cover the video has (maxresdefault, else the next size), not the list's small one
        downloadThumb.setOnClickListener {
            lifecycleScope.launch {
                val largest = withContext(Dispatchers.IO) {
                    YoutubeThumbnail.largestUrl(item.url) ?: YoutubeThumbnail.largestUrl(item.thumb)
                }
                runCatching { UiUtil.openLinkIntent(requireContext(), largest ?: item.thumb) }
            }
        }

        shareLink.isVisible = item.url.isNotBlank()
        shareLink.setOnClickListener {
            runCatching {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, item.url)
                    if (item.title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, item.title)
                }
                startActivity(Intent.createChooser(send, getString(R.string.share)))
            }
        }

        // YTindir: the title and "channel · site 🔗" centred, as on the download card: the site opens the
        // link, the link icon copies it
        title.text = item.title.ifBlank { item.url }
        GlassCard.bindMeta(bottomInfo, item.author, item.url, showLink = true)
        bottomInfo.isVisible = bottomInfo.text.isNotBlank()

        // the cover until the video's first frame (it stays for a sound-only stream)
        if (item.thumb.isNotBlank()) {
            runCatching { Picasso.get().load(item.thumb).fit().centerCrop().into(cover) }
        }
        backdrop?.load(item.thumb)

        downloadMusic.setOnClickListener {
            onButtonClick(DownloadType.audio)
        }
        downloadMusic.setOnLongClickListener {
            onButtonClick(DownloadType.audio)
            true
        }

        downloadVideo.setOnClickListener {
            onButtonClick(DownloadType.video)
        }
        downloadVideo.setOnLongClickListener {
            onButtonClick(DownloadType.video)
            true
        }


        val player = VideoPlayerUtil.buildPlayer(requireContext(), seekIncrementMs = 10_000L)
        videoView.player = player

        val loading = view.findViewById<View>(R.id.loading)
        // looked up on first tap (progressive first, the preview stream is often HLS which fewer players open), then reused
        var muxedUrl: String? = null
        val openExternal = view.findViewById<Chip>(R.id.open_external_player)
        TooltipCompat.setTooltipText(openExternal, getString(R.string.open_in_external_player))
        openExternal.setOnClickListener {
            openExternal.isEnabled = false
            lifecycleScope.launch {
                val streamUrl = muxedUrl ?: withContext(Dispatchers.IO) {
                    resultViewModel.getMuxedStreamUrl(item.url).getOrNull()
                }
                openExternal.isEnabled = true
                if (streamUrl.isNullOrBlank()) {
                    Toast.makeText(requireContext(), getString(R.string.errored), Toast.LENGTH_SHORT).show()
                    return@launch
                }
                muxedUrl = streamUrl
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(streamUrl), "video/*")
                    .putExtra(Intent.EXTRA_TITLE, item.title)
                    .putExtra("title", item.title) // VLC, mpv and MX Player read this one
                try {
                    videoView.player?.pause()
                    val chooser = Intent.createChooser(intent, getString(R.string.open_in_external_player))
                        // ShareActivity accepts video links to download them, it shouldn't show up as a player
                        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(requireContext(), ShareActivity::class.java)))
                    startActivity(chooser)
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(requireContext(), getString(R.string.no_external_player), Toast.LENGTH_SHORT).show()
                }
            }
        }

        // YTindir: the links to play: the ones the result already has, else NewPipe's (YouTube) or yt-dlp's.
        // A stream that won't play gets one more try with fresh links from yt-dlp before the note shows.
        var retried = false
        fun play(fresh: Boolean, startAt: Long = 0L) {
            playerError.isVisible = false
            loading.isVisible = true
            lifecycleScope.launch {
                try {
                    val data = withContext(Dispatchers.IO) {
                        if (fresh || item.urls.isBlank()) {
                            resultViewModel.getStreamingUrlAndChapters(item.url, skipNewPipe = fresh)
                        } else {
                            Pair(item.urls.split("\n"), null)
                        }
                    }

                    val urls = data.first.filter { it.isNotBlank() }
                    if (urls.isEmpty()) throw Exception("No Data found!")

                    val factory = DefaultMediaSourceFactory(requireContext())
                    if (urls.size >= 2) {
                        val first: MediaSource = factory.createMediaSource(MediaItem.fromUri(Uri.parse(urls[0])))
                        val second: MediaSource = factory.createMediaSource(MediaItem.fromUri(Uri.parse(urls[1])))
                        player.setMediaSource(MergingMediaSource(first, second))
                    } else {
                        player.setMediaItem(MediaItem.fromUri(Uri.parse(urls[0])))
                    }

                    if (startAt > 0) player.seekTo(startAt)
                    player.prepare()
                    player.play()
                } catch (e: Exception) {
                    e.printStackTrace()
                    if (!fresh && !retried) {
                        retried = true
                        play(fresh = true)
                    } else {
                        loading.isVisible = false
                        playerError.isVisible = true
                    }
                }
            }
        }

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> loading.isVisible = true
                    Player.STATE_READY, Player.STATE_ENDED -> loading.isVisible = false
                    else -> {}
                }
            }

            override fun onRenderedFirstFrame() {
                cover.isVisible = false
            }

            // a video stream that came without its sound (the saved or NewPipe's links): one more try with
            // yt-dlp's, which give the picture and the sound together
            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.groups.isEmpty() || retried) return
                if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.containsType(C.TRACK_TYPE_AUDIO)) {
                    retried = true
                    item.urls = ""
                    val position = player.currentPosition
                    player.stop()
                    player.clearMediaItems()
                    play(fresh = true, startAt = position)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                error.printStackTrace()
                cover.isVisible = true
                if (!retried) {
                    retried = true
                    item.urls = ""
                    player.stop()
                    player.clearMediaItems()
                    play(fresh = true)
                } else {
                    loading.isVisible = false
                    playerError.isVisible = true
                }
            }
        })

        // YTindir: full screen: the same player in a black window over everything
        videoView.setFullscreenButtonClickListener { full ->
            if (full) enterFullscreen()
        }

        play(fresh = false)

        startOrientationWatch()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WorkerEventBus.events.collectLatest { event ->
                    val progressBar = requireView().findViewWithTag<LinearProgressIndicator>("${event.downloadItemID}##progress")
                    val outputText = requireView().findViewWithTag<TextView>("${event.downloadItemID}##output")

                    requireActivity().runOnUiThread {
                        try {
                            progressBar?.setProgressCompat(event.progress, true)
                            outputText?.text = event.output
                        }catch (ignored: Exception) {}
                    }
                }
            }
        }
    }

    private fun onButtonClick(type: DownloadType){
        if (sharedPreferences.getBoolean("download_card", true)) {
            val bundle = Bundle()
            downloadCardViewModel.setResultItem(item)
            downloadCardViewModel.setDownloadItem(null)
            bundle.putSerializable("type", type)
            findNavController().navigateUp()
            findNavController().navigate(R.id.downloadBottomSheetDialog, bundle)
        } else {
            lifecycleScope.launch{
                val downloadItem = withContext(Dispatchers.IO){
                    downloadViewModel.createDownloadItemFromResult(
                        result = item,
                        givenType = type)
                }
                downloadViewModel.queueDownloads(listOf(downloadItem))
                findNavController().navigateUp()
            }
        }
    }

    override fun onDestroyView() {
        stopOrientationWatch()
        super.onDestroyView()
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        cleanUp()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        cleanUp()
    }


    private fun cleanUp(){
        stopOrientationWatch()
        kotlin.runCatching {
            val player = videoView.player ?: PreviewPlayer.player
            if (PreviewPlayer.player === player) PreviewPlayer.player = null
            player?.stop()
            player?.release()
        }
    }

    // YTindir: full screen is a screen of its own (FullscreenPlayerActivity) that really turns to the
    // side, so the back gesture and the home bar follow the turned screen; this card's screen stays as it is
    private var inFullscreen = false

    private var orientationListener: OrientationEventListener? = null
    private var savedOrientation: Int? = null
    private var sensorTurn = 0f
    private var pendingTurn: Float? = null
    private var pendingSince = 0L

    /**
     * YTindir: the activity is rebuilt when the screen turns, which would close the player (and crashed
     * the app). While the card is open on an upright phone the screen keeps its orientation, and turning
     * the phone sideways (with auto-rotate on) opens a wide video in full screen.
     */
    private fun startOrientationWatch() {
        val activity = activity ?: return
        if (resources.getBoolean(R.bool.isTablet) ||
            resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return
        if (savedOrientation == null) {
            savedOrientation = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (orientationListener != null) return
        orientationListener = object : OrientationEventListener(requireContext()) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val turn = when (orientation) {
                    in 0..25, in 335..359 -> 0f
                    in 60..120 -> -90f
                    in 240..300 -> 90f
                    else -> return
                }
                val now = System.currentTimeMillis()
                if (turn != pendingTurn) {
                    pendingTurn = turn
                    pendingSince = now
                    return
                }
                // the same side for a moment, not a shake
                if (now - pendingSince < 350 || turn == sensorTurn) return
                sensorTurn = turn
                onPhoneTurned(turn)
            }
        }.also { if (it.canDetectOrientation()) it.enable() }
    }

    private fun stopOrientationWatch() {
        orientationListener?.disable()
        orientationListener = null
        savedOrientation?.let { saved -> runCatching { activity?.requestedOrientation = saved } }
        savedOrientation = null
    }

    private fun autoRotateOn(): Boolean = runCatching {
        Settings.System.getInt(requireContext().contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    }.getOrDefault(false)

    private fun onPhoneTurned(turn: Float) {
        // in full screen, its own screen follows the phone
        if (!isAdded || inFullscreen || turn == 0f || !autoRotateOn()) return
        val player = videoView.player ?: return
        if (isWide(player)) videoView.setFullscreenButtonState(true)
    }

    private fun isWide(player: Player): Boolean {
        val size = player.videoSize
        return size.width > 0 && size.height > 0 && size.width * size.pixelWidthHeightRatio > size.height
    }

    private fun enterFullscreen() {
        val player = videoView.player ?: return
        if (inFullscreen) return
        inFullscreen = true
        PreviewPlayer.player = player
        // the picture goes to the full screen's player view
        videoView.player = null
        runCatching {
            startActivity(Intent(requireContext(), FullscreenPlayerActivity::class.java)
                .putExtra(FullscreenPlayerActivity.EXTRA_WIDE, isWide(player)))
            activity?.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }.onFailure {
            inFullscreen = false
            videoView.player = player
            videoView.setFullscreenButtonState(false)
        }
    }

    override fun onResume() {
        super.onResume()
        // back from full screen: the picture and the controls on the card again
        if (inFullscreen) {
            inFullscreen = false
            val player = PreviewPlayer.player
            if (player != null && ::videoView.isInitialized) {
                videoView.player = player
                videoView.setFullscreenButtonState(false)
            }
        }
    }

    private fun removeQueuedItem(id: Long){
        lifecycleScope.launch {
            val item = withContext(Dispatchers.IO){
                downloadViewModel.getItemByID(id)
            }
            val deleteDialog = MaterialAlertDialogBuilder(requireContext())
            deleteDialog.setTitle(getString(R.string.you_are_going_to_delete) + " \"" + item.title + "\"!")
            deleteDialog.setNegativeButton(getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
            deleteDialog.setPositiveButton(getString(R.string.ok)) { _: DialogInterface?, _: Int ->
                item.status = DownloadRepository.Status.Cancelled.toString()
                lifecycleScope.launch(Dispatchers.IO){
                    downloadViewModel.updateDownload(item)
                }

                Snackbar.make(requireView().rootView, getString(R.string.cancelled) + ": " + item.title, Snackbar.LENGTH_LONG)
                    .setAction(getString(R.string.undo)) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            downloadViewModel.deleteDownload(item.id)
                            downloadViewModel.queueDownloads(listOf(item))
                        }
                    }.show()
            }
            deleteDialog.show()
        }
    }

    private var simpleCallback: ItemTouchHelper.SimpleCallback =
        object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
            ): Boolean {
                return false
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val itemID = viewHolder.itemView.tag.toString().toLong()
                when (direction) {
                    ItemTouchHelper.LEFT -> {
                        lifecycleScope.launch {
                            val deletedItem = withContext(Dispatchers.IO){
                                downloadViewModel.getItemByID(itemID)
                            }
                            queuedAdapter.notifyItemChanged(viewHolder.bindingAdapterPosition)
                            removeQueuedItem(deletedItem.id)
                        }
                    }

                }
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                RecyclerViewSwipeDecorator.Builder(
                    requireContext(),
                    c,
                    recyclerView,
                    viewHolder,
                    dX,
                    dY,
                    actionState,
                    isCurrentlyActive
                )
                    .addSwipeLeftBackgroundColor(Color.RED)
                    .addSwipeLeftActionIcon(R.drawable.baseline_delete_24)
                    .addSwipeRightBackgroundColor(
                        MaterialColors.getColor(
                            requireContext(),
                            R.attr.colorOnSurfaceInverse, Color.TRANSPARENT
                        )
                    )
                    .create()
                    .decorate()
                super.onChildDraw(
                    c,
                    recyclerView,
                    viewHolder,
                    dX,
                    dY,
                    actionState,
                    isCurrentlyActive
                )
            }
        }

    override fun onActionButtonClick(itemID: Long) {
        removeQueuedItem(itemID)
    }

    override fun onCardClick(itemID: Long) {
        lifecycleScope.launch {
            val item = withContext(Dispatchers.IO){
                downloadViewModel.getItemByID(itemID)
            }

            UiUtil.showDownloadItemDetailsCard(
                item,
                requireActivity(),
                DownloadRepository.Status.valueOf(item.status),
                ytdlpViewModel,
                sharedPreferences,
                removeItem = { it: DownloadItem, sheet: BottomSheetDialog ->
                    sheet.hide()
                    removeQueuedItem(itemID)
                },
                downloadItem = {
                    runBlocking{
                        downloadViewModel.queueDownloads(listOf(it))
                    }
                },
                longClickDownloadButton = {
                    downloadCardViewModel.setResultItem(downloadViewModel.createResultItemFromDownload(it))
                    downloadCardViewModel.setDownloadItem(it)

                    findNavController().navigate(R.id.downloadBottomSheetDialog, bundleOf(
                        Pair("type", it.type)
                    )
                    )
                },
                scheduleButtonClick = {}
            )
        }
    }

    override fun onCardSelect(isChecked: Boolean, position: Int) {}

    override fun onCancelClick(itemID: Long) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO){
                downloadViewModel.cancelDownload(itemID)
            }
        }
    }

    override fun onPauseClick(itemID: Long, position: Int) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO){
                downloadViewModel.pauseDownload(itemID)
            }
            activeAdapter.notifyItemChanged(position)
        }
    }

    override fun onResumeClick(itemID: Long, position: Int) {
        downloadViewModel.resumeDownload(itemID)
    }

    override fun onCardClick() {
        this.dismiss()
        findNavController().navigate(
            R.id.downloadQueueMainFragment
        )
    }
}
