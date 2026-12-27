package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.util.NameTemplates
import com.deniscerri.ytdl.util.FloatingNavUtil
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.FormatViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel
import com.deniscerri.ytdl.ui.downloadcard.crop.CropVideoBottomSheetDialog
import com.deniscerri.ytdl.util.Extensions.applyFilenameTemplateForCuts
import com.deniscerri.ytdl.util.Extensions.createBadge
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.QuickFormats
import com.deniscerri.ytdl.util.QuickPick
import com.deniscerri.ytdl.util.Subtitles
import com.deniscerri.ytdl.util.SocialMediaUtil
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.TextInputLayout.END_ICON_CUSTOM
import com.google.android.material.textfield.TextInputLayout.END_ICON_NONE
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import com.deniscerri.ytdl.util.extractors.newpipe.YoutubeEarlyInfo
import java.io.File


class DownloadVideoFragment(private var resultItem: ResultItem? = null, private var currentDownloadItem: DownloadItem? = null, private var url: String = "", private var nonSpecific: Boolean = false) : Fragment(), GUISync, GlassContainerHost {
    private var fragmentView: View? = null
    private var activity: Activity? = null
    private lateinit var downloadViewModel : DownloadViewModel
    private lateinit var formatViewModel : FormatViewModel
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var ytdlpViewModel: YTDLPViewModel
    private lateinit var preferences: SharedPreferences
    private lateinit var shownFields: List<String>
    lateinit var title : TextInputLayout
    lateinit var author : TextInputLayout
    private lateinit var saveDir : TextInputLayout
    private lateinit var freeSpace : TextView

    private lateinit var genericVideoFormats: MutableList<Format>
    private lateinit var genericAudioFormats: MutableList<Format>

    lateinit var downloadItem: DownloadItem

    private var disabledCutClicked: Boolean = false
    // YTindir: a quick choice made before the formats were read, made again on the real ones when they arrive
    private var pendingQuickPick: QuickPick? = null
    private var disabledCropClicked: Boolean = false
    // YTindir: the card's round option buttons, the file type button's choice and the quick choices' listener
    private var glassToggles: List<Pair<View, GlassCard.Toggle>> = listOf()
    private var containerPick: ((Int) -> Unit)? = null
    private var quickPickJob: kotlinx.coroutines.Job? = null
    private var originalJob: kotlinx.coroutines.Job? = null


    @SuppressLint("RestrictedApi")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        fragmentView = inflater.inflate(R.layout.fragment_download_video, container, false)
        activity = getActivity()
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
        formatViewModel = ViewModelProvider(requireActivity())[FormatViewModel::class.java]
        ytdlpViewModel = ViewModelProvider(requireActivity())[YTDLPViewModel::class.java]
        val formatUtil = FormatUtil(requireContext())
        genericVideoFormats = formatUtil.getGenericVideoFormats(requireContext().resources)
        genericAudioFormats = formatUtil.getGenericAudioFormats(requireContext().resources)
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        shownFields = preferences.getStringSet("modify_download_card", requireContext().resources.getStringArray(R.array.modify_download_card_values).toSet())!!.toList()
        // YTindir: the incognito button of the option row follows the card's incognito
        viewLifecycleOwner.lifecycleScope.launch {
            formatViewModel.cardIncognito.collect { refreshToggles() }
        }
        return fragmentView
    }


    /** YTindir: set by the card before [updateUI]: this data is only YouTube's first answer */
    var dataIsEarly = false
    // the formats shown now are from that first answer
    private var formatsAreEarly = false
    // the user picked a format: later data keeps it (a format picked by the settings is picked again on it)
    private var formatChosen = false
    // the title and author of the first answer: still in their fields, they give way to yt-dlp's
    private var earlyTitle: String? = null
    private var earlyAuthor: String? = null

    @SuppressLint("SetTextI18n")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        lifecycleScope.launch {
            // the first answer can be faster than the page itself
            if (savedInstanceState?.containsKey("updated") == true) {
                withTimeoutOrNull(5000) { while (!this@DownloadVideoFragment::downloadItem.isInitialized) delay(16); true } ?: return@launch
            }
            downloadItem = withContext(Dispatchers.IO){
                if (savedInstanceState?.containsKey("updated") == true) {
                    downloadItem.apply {
                        // YTindir: the user's choice stays when the new data still has it (the data and the
                        // formats can arrive one after the other); the preferred format only otherwise
                        val previousFormat = format
                        val wasEarly = formatsAreEarly
                        formatsAreEarly = dataIsEarly
                        val mayKeep = !wasEarly || formatChosen
                        val previousAudioIDs = videoPreferences.audioFormatIDs.toList()
                        val previousAudio = videoPreferences.audioFormatIDs.mapNotNull { id -> allFormats.firstOrNull { it.format_id == id } }
                        title = resultItem!!.title
                        author = resultItem!!.author
                        allFormats = resultItem!!.formats.toMutableList()
                        val kept = if (!mayKeep) null else YoutubeEarlyInfo.sameStream(previousFormat, wasEarly, allFormats)
                            // the chosen quality when yt-dlp's list has it in another stream only
                            ?: if (!wasEarly) null else QuickFormats.realVideoChoices(allFormats, 144)
                                .firstOrNull { QuickFormats.qualityHeight(it) == QuickFormats.qualityHeight(previousFormat) }
                        format = kept ?: downloadViewModel.getFormat(allFormats, DownloadType.video, url)
                        duration = resultItem!!.duration
                        playlistIndex = resultItem!!.playlistIndex
                        playlistURL = resultItem!!.playlistURL
                        playlistTitle = resultItem!!.playlistTitle
                        thumb = resultItem!!.thumb
                        website = resultItem!!.website
                        url = resultItem!!.url
                        videoPreferences.apply {
                            val sameAudio = previousAudio.mapNotNull { YoutubeEarlyInfo.sameStream(it, wasEarly, allFormats)?.format_id }
                            val keepAudio = kept != null && sameAudio.isNotEmpty() && sameAudio.size == previousAudioIDs.size
                            audioFormatIDs = if (keepAudio) ArrayList(sameAudio) else downloadViewModel.getPreferredAudioFormats(allFormats)
                        }
                    }
                }else if (currentDownloadItem != null){
                    val string = Gson().toJson(currentDownloadItem, DownloadItem::class.java)
                    Gson().fromJson(string, DownloadItem::class.java)
                }else{
                    formatsAreEarly = dataIsEarly
                    downloadViewModel.createDownloadItemFromResult(resultItem, url, DownloadType.video)
                }
            }

            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
            try {
                title = view.findViewById(R.id.title_textinput)
                title.visibility = if (shownFields.contains("title") && !nonSpecific) View.VISIBLE else View.GONE
                if (title.editText?.text?.isEmpty() == true){
                    title.editText!!.setText(downloadItem.title)
                    title.endIconMode = END_ICON_NONE
                }
                title.editText!!.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun afterTextChanged(p0: Editable?) {
                        downloadItem.title = p0.toString()
                    }
                })

                FloatingNavUtil.keepHorizontalDrag(title.editText)
                author = view.findViewById(R.id.author_textinput)
                author.visibility = if (shownFields.contains("author") && !nonSpecific) View.VISIBLE else View.GONE
                if (author.editText?.text?.isEmpty() == true){
                    author.editText!!.setText(downloadItem.author)
                    author.endIconMode = END_ICON_NONE
                }
                author.editText!!.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun afterTextChanged(p0: Editable?) {
                        downloadItem.author = p0.toString()
                    }
                })
                FloatingNavUtil.keepHorizontalDrag(author.editText)

                if (savedInstanceState?.containsKey("updated") == true){
                    val newTitle = downloadItem.title
                    val newAuthor = downloadItem.author
                    if (earlyTitle != null && title.editText?.text.toString() == earlyTitle) title.editText?.setText(newTitle)
                    if (earlyAuthor != null && author.editText?.text.toString() == earlyAuthor) author.editText?.setText(newAuthor)
                }
                earlyTitle = resultItem?.title?.takeIf { formatsAreEarly }
                earlyAuthor = resultItem?.author?.takeIf { formatsAreEarly }

                if (savedInstanceState?.containsKey("updated") == true){
                    if (!listOf(resultItem?.title, downloadItem.title).contains(title.editText?.text.toString())){
                        title.endIconMode = END_ICON_CUSTOM
                        title.endIconDrawable = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_refresh)
                        downloadItem.title = title.editText?.text.toString()
                    }

                    if (!listOf(resultItem?.author, downloadItem.author).contains(author.editText?.text.toString())){
                        author.endIconMode = END_ICON_CUSTOM
                        author.endIconDrawable = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_refresh)
                        downloadItem.author = author.editText?.text.toString()
                    }
                }

                title.setEndIconOnClickListener {
                    if (resultItem != null){
                        title.editText?.setText(resultItem?.title)
                    }
                    title.endIconMode = END_ICON_NONE
                }

                author.setEndIconOnClickListener {
                    if (resultItem != null){
                        author.editText?.setText(resultItem?.author)
                    }
                    author.endIconMode = END_ICON_NONE
                }

                saveDir = view.findViewById(R.id.outputPath)
                saveDir.editText!!.setText(
                    FileUtil.formatPath(downloadItem.downloadPath)
                )
                saveDir.editText!!.isFocusable = false
                saveDir.editText!!.isClickable = true
                saveDir.editText!!.setOnClickListener {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    pathResultLauncher.launch(intent)
                }

                freeSpace = view.findViewById(R.id.freespace)
                val free = FileUtil.convertFileSize(
                    File(FileUtil.formatPath(downloadItem.downloadPath)).freeSpace)
                freeSpace.text = String.format( getString(R.string.freespace) + ": " + free)
                if (free == "?") freeSpace.visibility = View.GONE
                // YTindir: the folder under the options, with a pencil; a tap picks another folder
                view.findViewById<TextView>(R.id.folder_line).apply {
                    text = GlassCard.folderLine(downloadItem.downloadPath)
                    setOnClickListener {
                        UiUtil.pickDownloadFolder(context, downloadItem.downloadPath, { setDownloadPath(it) }) { saveDir.editText?.performClick() }
                    }
                }


                var formats = mutableListOf<Format>()
                if (currentDownloadItem == null) {
                    formats.addAll(resultItem?.formats ?: listOf())
                }else{
                    //if its updating a present downloaditem and its the wrong category
                    if (currentDownloadItem!!.type != DownloadType.video){
                        downloadItem.type = DownloadType.video
                        runCatching {
                            downloadItem.format = downloadViewModel.getFormat(downloadItem.allFormats, DownloadType.video, downloadItem.url)
                            if (downloadItem.videoPreferences.audioFormatIDs.isEmpty()){
                                // YTindir: the audio picked for a video download, not the audio tab's choice
                                downloadItem.videoPreferences.audioFormatIDs.addAll(
                                    downloadViewModel.getPreferredAudioFormats(downloadItem.allFormats)
                                )
                            }
                        }.onFailure {
                            downloadItem.format = genericVideoFormats.last()
                        }
                    }
                }
                if (formats.isEmpty()) formats.addAll(downloadItem.allFormats)

                val containers = requireContext().resources.getStringArray(R.array.video_containers)
                val container = view.findViewById<TextInputLayout>(R.id.downloadContainer)
                container.visibility = if (shownFields.contains("container")) View.VISIBLE else View.GONE
                if (nonSpecific){
                    val param = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1.0f
                    )
                    container.layoutParams = param
                    container.setPadding(0)
                }
                val containerAutoCompleteTextView =
                    view.findViewById<AutoCompleteTextView>(R.id.container_textview)
                var containerPreference = sharedPreferences.getString("video_format", "Default")
                if (containerPreference == "Default") containerPreference = getString(R.string.defaultValue)

                if (formats.isEmpty()) formats = genericVideoFormats

                val formatCard = view.findViewById<MaterialCardView>(R.id.format_card_constraintLayout)

                // YTindir: without the formats (quick download), the generic quality is the quick card's choice
                // for it: "1080p HD, H.264" instead of "~1080p" in the codec setting
                if (currentDownloadItem == null && QuickFormats.hasNoRealFormats(downloadItem)) {
                    QuickFormats.toQuickVideo(downloadItem.format, downloadItem.format.container)?.let { downloadItem.format = it }
                }

                val chosenFormat = downloadItem.format
                val chosenAudioFormats = downloadItem.allFormats.filter { downloadItem.videoPreferences.audioFormatIDs.contains(it.format_id) }
                val filesize = UiUtil.populateFormatCard(
                    requireContext(),
                    formatCard,
                    chosenFormat,
                    chosenAudioFormats,
                    showSize = downloadItem.downloadSections.isEmpty()
                )
                onFormatChanged(filesize)

                val listener = object : OnFormatClickListener {
                    override fun onFormatClick(formatTuple: FormatTuple) {
                        // a choice of its own: an earlier quick choice is not made again
                        pendingQuickPick = null
                        formatChosen = true
                        formatTuple.format?.apply {
                            downloadItem.format = this
                        }
                        downloadItem.videoPreferences.audioFormatIDs.clear()
                        formatTuple.audioFormats?.map { it.format_id }?.let {
                            downloadItem.videoPreferences.audioFormatIDs.addAll(it)
                        }
                        val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, downloadItem.format,
                            if(downloadItem.videoPreferences.removeAudio) listOf() else formatTuple.audioFormats,
                            showSize = downloadItem.downloadSections.isEmpty()
                        )
                        onFormatChanged(filesize)
                    }

                    override fun onFormatsUpdated(allFormats: List<Format>) {
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO){
                                resultItem?.apply {
                                    this.formats = allFormats.filter { !genericVideoFormats.contains(it) }
                                    resultViewModel.update(this)
                                }

                                currentDownloadItem?.apply {
                                    downloadViewModel.updateDownloadItemFormats(this.id, allFormats.filter { !genericVideoFormats.contains(it) })
                                }
                            }
                        }
                        formats = allFormats.filter { !genericVideoFormats.contains(it) }.toMutableList()
                        val preferredFormat = downloadViewModel.getFormat(formats, DownloadType.video, downloadItem.url)
                        val preferredAudioFormats = downloadViewModel.getPreferredAudioFormats(formats)
                        downloadItem.format = preferredFormat
                        downloadItem.allFormats = formats
                        val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, preferredFormat,
                            if(downloadItem.videoPreferences.removeAudio) listOf() else formats.filter { preferredAudioFormats.contains(it.format_id) },
                            showSize = downloadItem.downloadSections.isEmpty()
                        )
                        onFormatChanged(filesize)
                    }

                }
                fun showFormatSheet() {
                    if (parentFragmentManager.findFragmentByTag("formatSheet") == null){
                        formatViewModel.setItem(downloadItem, !nonSpecific)
                        val bottomSheet = FormatSelectionBottomSheetDialog(listener)
                        bottomSheet.show(parentFragmentManager, "formatSheet")
                    }
                }
                // YTindir: the list like YouTube's download menu (video qualities, audio only, thumbnail),
                // for YouTube links (unless turned off in the settings); other sites keep the full list,
                // and so does a card the user came to with All options in the quick list
                fun openQuickOrFullList() {
                    val quickList = PreferenceManager.getDefaultSharedPreferences(requireContext())
                        .getBoolean("youtube_quick_format_list", true)
                    if (!nonSpecific && quickList && downloadItem.url.isYoutubeURL() && !formatViewModel.quickListSkipped.value) {
                        if (parentFragmentManager.findFragmentByTag("quickFormatSheet") == null) {
                            QuickFormatBottomSheetDialog().apply {
                                itemProvider = { if (this@DownloadVideoFragment::downloadItem.isInitialized) downloadItem else null }
                            }.show(parentFragmentManager, "quickFormatSheet")
                        }
                    } else {
                        showFormatSheet()
                    }
                }
                formatCard.setOnClickListener { openQuickOrFullList() }

                // YTindir: a new YouTube download opens with the quick list over the card (once; the data
                // arriving runs this again with "updated")
                if (savedInstanceState?.containsKey("updated") != true && formatViewModel.quickAutoOpen.value == DownloadType.video) {
                    formatViewModel.quickAutoOpen.value = null
                    view.post { if (isAdded && this@DownloadVideoFragment::downloadItem.isInitialized) openQuickOrFullList() }
                }

                // YTindir: a video choice from a capsule or the quick list (one listener: the data arriving
                // runs this again)
                quickPickJob?.cancel()
                quickPickJob = launch {
                    formatViewModel.quickPick.collect { picked ->
                        if (picked == null || picked.type != DownloadType.video) return@collect
                        formatViewModel.quickPick.value = null
                        val format = if (QuickFormats.isQuickVideo(picked.format)) {
                            picked.format.copy(container = downloadItem.container.ifEmpty { picked.format.container })
                        } else picked.format
                        listener.onFormatClick(FormatTuple(format, picked.audioFormats))
                        // only a placeholder (picked before the formats were read) is made again on the real ones
                        pendingQuickPick = picked.takeIf { QuickFormats.isQuickVideo(it.format) }
                    }
                }

                // YTindir: a quick choice made before the data arrived stays chosen, on the link's real formats now
                if (savedInstanceState?.containsKey("updated") == true) {
                    pendingQuickPick?.let { picked ->
                        pendingQuickPick = null
                        val real = QuickFormats.resolveVideoPick(picked, downloadItem.allFormats) {
                            downloadViewModel.getPreferredAudioFormats(it)
                        }
                        formatViewModel.quickPick.value = real
                    }
                }
                formatViewModel.quickItemVersion.value++
                readTikTokOriginal()

                formatCard.setOnLongClickListener {
                    UiUtil.showFormatDetails(downloadItem.format, requireActivity())
                    true
                }
                // YTindir: the card shows the qualities itself (capsules); the line under them opens
                // the full format list, a long tap shows the chosen format's details
                view.findViewById<TextView>(R.id.format_line).apply {
                    setOnClickListener { showFormatSheet() }
                    setOnLongClickListener {
                        UiUtil.showFormatDetails(downloadItem.format, requireActivity())
                        true
                    }
                }

                container?.isEnabled = !downloadItem.videoPreferences.compatibilityMode
                containerAutoCompleteTextView?.setAdapter(
                    ArrayAdapter(
                        requireContext(),
                        android.R.layout.simple_dropdown_item_1line,
                        containers
                    )
                )
                // YTindir: not again when the data arrives, that would undo the user's choice
                val isUpdate = savedInstanceState?.containsKey("updated") == true
                if ((currentDownloadItem == null && !isUpdate) || !containers.contains(downloadItem.container.ifEmpty { getString(R.string.defaultValue) })){
                    downloadItem.container = if (containerPreference == getString(R.string.defaultValue)) "" else containerPreference!!
                }
                containerAutoCompleteTextView!!.setText(
                    downloadItem.container.ifEmpty { getString(R.string.defaultValue) },
                    false)

                (container!!.editText as AutoCompleteTextView?)!!.onItemClickListener =
                    AdapterView.OnItemClickListener { _: AdapterView<*>?, _: View?, index: Int, _: Long ->
                        downloadItem.container = containers[index]
                        if (containers[index] == getString(R.string.defaultValue)) downloadItem.container = ""
                        if (containers[index] == "gif") {
                            view.findViewById<Chip>(R.id.adjust_audio).isEnabled = false
                            downloadItem.videoPreferences.removeAudio = true
                            view.findViewById<Chip>(R.id.recode_video).isEnabled = false
                            downloadItem.videoPreferences.recodeVideo = true
                            view.findViewById<Chip>(R.id.recode_video)?.createBadge(requireContext(), 1)
                        }else {
                            view.findViewById<Chip>(R.id.adjust_audio).isEnabled = true
                            downloadItem.videoPreferences.removeAudio = false
                            view.findViewById<Chip>(R.id.recode_video).isEnabled = true
                            downloadItem.videoPreferences.recodeVideo = false
                            view.findViewById<Chip>(R.id.recode_video)?.createBadge(requireContext(), 0)
                        }
                    }
                if (downloadItem.videoPreferences.compatibilityMode) {
                    containerAutoCompleteTextView.setText("mp4",false)
                    downloadItem.container = "mp4"
                }
                // YTindir: the file type button next to Download picks from the same list
                containerPick = { index ->
                    if (index in containers.indices) {
                        containerAutoCompleteTextView.onItemClickListener?.onItemClick(null, null, index, 0)
                        containerAutoCompleteTextView.setText(containers[index], false)
                        refreshGlass()
                    }
                }
                view.findViewById<LinearLayout>(R.id.adjust).apply {
                    // YTindir: always: the card's round buttons open these options
                    visibility = View.VISIBLE
                    if (isVisible){
                        UiUtil.configureVideo(
                            view,
                            requireActivity(),
                            ytdlpViewModel,
                            listOf(downloadItem),
                            metadataClicked = { changed ->
                                if (parentFragmentManager.findFragmentByTag("metadataSheet") == null) {
                                    MetadataBottomSheetDialog(listOf(downloadItem), nonSpecific, changed).show(parentFragmentManager, "metadataSheet")
                                }
                            },
                            embedSubsClicked = {
                                downloadItem.videoPreferences.embedSubs = it
                            },
                            addChaptersClicked = {
                                downloadItem.videoPreferences.addChapters = it
                                refreshToggles()
                            },
                            splitByChaptersClicked = {
                                downloadItem.videoPreferences.splitByChapters = it
                                refreshToggles()
                            },
                            embedThumbnailClicked = {
                                downloadItem.videoPreferences.embedThumbnail = it
                                refreshToggles()
                            },
                            saveThumbnailClicked = {
                                downloadItem.SaveThumb = it
                                refreshToggles()
                            },
                            sponsorBlockClicked = { changed ->
                                if (parentFragmentManager.findFragmentByTag("sponsorBlockSheet") == null) {
                                    val bottomSheet = SponsorBlockBottomSheetDialog(downloadItem, resultItem?.urls ?: "", changed)
                                    bottomSheet.show(parentFragmentManager, "sponsorBlockSheet")
                                }
                            },
                            sponsorBlockItemsSet = { values, checkedItems ->
                                downloadItem.videoPreferences.sponsorBlockFilters.clear()
                                for (i in checkedItems.indices) {
                                    if (checkedItems[i]) {
                                        downloadItem.videoPreferences.sponsorBlockFilters.add(values[i])
                                    }
                                }
                                refreshToggles()
                            },
                            cutClicked = { cutVideoListener ->
                                if (parentFragmentManager.findFragmentByTag("cutVideoSheet") == null){
                                    val bottomSheet = CutVideoBottomSheetDialog(downloadItem, resultItem?.urls ?: "", resultItem?.chapters ?: listOf(), cutVideoListener)
                                    bottomSheet.show(parentFragmentManager, "cutVideoSheet")
                                }
                            },
                            cutDisabledClicked = {
                                val isUpdatingData = ViewModelProvider(requireActivity())[ResultViewModel::class.java].updatingData.value
                                if(isUpdatingData){
                                    val snack = Snackbar.make(view, context.getString(R.string.please_wait), Snackbar.LENGTH_SHORT)
                                    snack.show()
                                }else if (downloadItem.duration == "0:00" || downloadItem.duration == "-1"){
                                    val snack = Snackbar.make(view, context.getString(R.string.cut_unsupported), Snackbar.LENGTH_SHORT).setTextMaxLines(10)
                                    snack.show()
                                }else if (!nonSpecific){
                                    val snack = Snackbar.make(view, context.getString(R.string.cut_unavailable_please_update_item), Snackbar.LENGTH_LONG).setTextMaxLines(10)
                                    snack.setAction(R.string.update){
                                        CoroutineScope(SupervisorJob()).launch(Dispatchers.IO) {
                                            resultItem?.apply {
                                                val rsVM = ViewModelProvider(requireActivity())[ResultViewModel::class.java]
                                                rsVM.updateItemData(this)
                                                disabledCutClicked = true
                                            }
                                        }
                                    }
                                    snack.show()
                                }
                            },
                            cutValueChanged = {
                                downloadItem.downloadSections = it
                                val filesize = UiUtil.populateFormatCard(
                                    requireContext(),
                                    formatCard,
                                    downloadItem.format,
                                    if(downloadItem.videoPreferences.removeAudio) listOf()
                                    else downloadItem.allFormats.filter { f -> downloadItem.videoPreferences.audioFormatIDs.contains(f.format_id) },
                                    showSize = downloadItem.downloadSections.isEmpty()
                                )
                                onFormatChanged(filesize)

                                if (it.isNotBlank()){
                                    downloadItem.customFileNameTemplate = downloadItem.customFileNameTemplate.applyFilenameTemplateForCuts()
                                }else{
                                    downloadItem.customFileNameTemplate = downloadViewModel.applySubdirectoryPreferences(sharedPreferences.getString("file_name_template", NameTemplates.DEFAULT)!!)
                                }
                            },
                            mergeCutsChanged = { mergeCuts ->
                                downloadItem.mergeCuts = mergeCuts
                            },
                            cropClicked = { cropVideoListener ->
                                if (parentFragmentManager.findFragmentByTag("cropVideoSheet") == null){
                                    val bottomSheet = CropVideoBottomSheetDialog(
                                        downloadItem,
                                        resultItem?.urls ?: "",
                                        cropVideoListener
                                    )
                                    bottomSheet.show(parentFragmentManager, "cropVideoSheet")
                                }
                            },
                            cropDisabledClicked = {
                                val isUpdatingData = ViewModelProvider(requireActivity())[ResultViewModel::class.java].updatingData.value
                                if(isUpdatingData){
                                    val snack = Snackbar.make(view, context.getString(R.string.please_wait), Snackbar.LENGTH_SHORT)
                                    snack.show()
                                }else if (downloadItem.duration == "0:00" || downloadItem.duration == "-1"){
                                    val snack = Snackbar.make(view, context.getString(R.string.crop_unsupported), Snackbar.LENGTH_SHORT).setTextMaxLines(10)
                                    snack.show()
                                }else if (!nonSpecific){
                                    val snack = Snackbar.make(view, context.getString(R.string.crop_unavailable_please_update_item), Snackbar.LENGTH_LONG).setTextMaxLines(10)
                                    snack.setAction(R.string.update){
                                        CoroutineScope(SupervisorJob()).launch(Dispatchers.IO) {
                                            resultItem?.apply {
                                                val rsVM = ViewModelProvider(requireActivity())[ResultViewModel::class.java]
                                                rsVM.updateItemData(this)
                                                disabledCropClicked = true
                                            }
                                        }
                                    }
                                    snack.show()
                                }
                            },
                            cropValueChanged = {
                                downloadItem.videoPreferences.cropValues = it
                                container.isEnabled = it.isBlank()
                                refreshGlass()
                                view.findViewById<Chip>(R.id.recode_video)?.isEnabled = it.isBlank()
                                if (it.isNotBlank()) {
                                    downloadItem.videoPreferences.recodeVideo = false
                                }
                            },
                            filenameTemplateSet = {
                                downloadItem.customFileNameTemplate = it
                            },
                            saveSubtitlesClicked = {
                                downloadItem.videoPreferences.writeSubs = it
                            },
                            saveAutoSubtitlesClicked = {
                                downloadItem.videoPreferences.writeAutoSubs = it
                            },
                            burnSubtitlesClicked = {
                                downloadItem.videoPreferences.burnSubs = it
                            },
                            subtitleLanguagesSet = {
                                downloadItem.videoPreferences.subsLanguages = it
                                refreshToggles()
                            },
                            removeAudioClicked = {
                                downloadItem.videoPreferences.removeAudio = it
                                refreshToggles()
                                val filesize = UiUtil.populateFormatCard(
                                    requireContext(),
                                    formatCard,
                                    downloadItem.format,
                                    if (it) listOf() else downloadItem.allFormats.filter { downloadItem.videoPreferences.audioFormatIDs.contains(it.format_id) },
                                    showSize = downloadItem.downloadSections.isEmpty()
                                )
                                onFormatChanged(filesize)
                            },
                            recodeVideoClicked = {
                                downloadItem.videoPreferences.recodeVideo = it
                                refreshToggles()
                            },
                            compatibilityModeClicked = {
                                downloadItem.videoPreferences.compatibilityMode = it
                                container.isEnabled = !it && downloadItem.videoPreferences.cropValues.isBlank()
                                refreshGlass()
                                if (it) {
                                    containerAutoCompleteTextView.setText("mp4",false)
                                    downloadItem.container = "mp4"
                                    downloadItem.format = downloadViewModel.getFormat(downloadItem.allFormats, DownloadType.video, downloadItem.url, downloadItemContext = downloadItem)

                                    onFormatChanged(UiUtil.populateFormatCard(
                                        requireContext(),
                                        formatCard,
                                        downloadItem.format,
                                        chosenAudioFormats,
                                        showSize = downloadItem.downloadSections.isEmpty()
                                    ))
                                }
                            },
                            alsoDownloadAsAudioClicked = {
                                downloadItem.videoPreferences.alsoDownloadAsAudio = it
                                refreshToggles()
                            },
                            extraCommandsClicked = { returnValue ->
                                val callback = object : ExtraCommandsListener {
                                    override fun onChangeExtraCommand(c: String) {
                                        downloadItem.extraCommands = c
                                        returnValue(c)
                                        refreshToggles()
                                    }
                                }

                                val bottomSheetDialog = AddExtraCommandsDialog(downloadItem, callback)
                                bottomSheetDialog.show(parentFragmentManager, "extraCommands")
                            },
                            liveFromStart = {
                                downloadItem.videoPreferences.liveFromStart = it
                                refreshToggles()
                            },
                            waitForVideo = { wait, value ->
                                downloadItem.videoPreferences.waitForVideoMinutes = if (wait) value else 0
                                refreshToggles()
                            }
                        )
                    }
                }
                setupToggles(view)
                refreshGlass()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            view.findViewById<Chip>(R.id.cut).apply {
                if (this.isEnabled && savedInstanceState?.containsKey("click_cut") == true) {
                    this.performClick()
                }
            }

            view.findViewById<Chip>(R.id.crop).apply {
                if (this.isEnabled && savedInstanceState?.containsKey("crop_cut") == true) {
                    this.performClick()
                }
            }
        }

    }

    override fun updateTitleAuthor(t: String, a: String){
        downloadItem.title = t
        downloadItem.author = a
        title.editText?.setText(t)
        title.endIconMode = END_ICON_NONE
        author.editText?.setText(a)
        title.endIconMode = END_ICON_NONE
    }

    override fun updateUI(res: ResultItem?) {
        resultItem = res
        val state = Bundle()
        state.putBoolean("updated", true)

        if (disabledCutClicked) {
            state.putBoolean("click_cut", true)
            disabledCutClicked = false
        }
        if(disabledCropClicked) {
            state.putBoolean("crop_cut", true)
            disabledCropClicked = false
        }

        onViewCreated(requireView(),savedInstanceState = state)
    }

    @SuppressLint("RestrictedApi")
    fun updateSelectedAudioFormat(format: Format){
        if (downloadItem.videoPreferences.audioFormatIDs.contains(format.format_id)) {
            return
        }

        downloadItem.videoPreferences.audioFormatIDs.clear()
        downloadItem.videoPreferences.audioFormatIDs.addAll(arrayListOf(format.format_id))
        val formatCard = requireView().findViewById<MaterialCardView>(R.id.format_card_constraintLayout)
        val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, downloadItem.format,
            if(downloadItem.videoPreferences.removeAudio) listOf() else listOf(format),
            showSize = downloadItem.downloadSections.isEmpty()
        )
        onFormatChanged(filesize)
    }

    private var pathResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let {
                activity?.contentResolver?.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }

            setDownloadPath(result.data?.data.toString())
        }
    }

    private fun setDownloadPath(path: String) {
        downloadItem.downloadPath = path
        saveDir.editText?.setText(FileUtil.formatPath(path), TextView.BufferType.EDITABLE)

        val free = FileUtil.convertFileSize(
            File(FileUtil.formatPath(downloadItem.downloadPath)).freeSpace)
        freeSpace.text = String.format( getString(R.string.freespace) + ": " + free)
        if (free == "?") freeSpace.visibility = View.GONE
        refreshGlass()
    }

    /**
     * YTindir: TikTok's original: its quality and size aren't in TikTok's list, they come from the file itself, the
     * one the download then takes. It can take some seconds to be ready; the card is used as usual meanwhile.
     */
    private fun readTikTokOriginal() {
        if (nonSpecific || originalJob?.isActive == true || SocialMediaUtil.siteOf(downloadItem.url) != SocialMediaUtil.Site.TIKTOK) return
        val original = downloadItem.allFormats.firstOrNull { SocialMediaUtil.isTikTokOriginal(it.format_id) } ?: return
        if (original.filesize > 0L) return
        originalJob = viewLifecycleOwner.lifecycleScope.launch {
            val url = downloadItem.url
            val found = withContext(Dispatchers.IO) { runCatching { SocialMediaUtil.getTikTokOriginal(url) }.getOrNull() } ?: return@launch
            if (downloadItem.url != url) return@launch
            val formats = SocialMediaUtil.withTikTokOriginal(downloadItem.allFormats, found)
            val known = formats.firstOrNull { SocialMediaUtil.isTikTokOriginal(it.format_id) } ?: return@launch
            downloadItem.allFormats = formats.toMutableList()
            if (SocialMediaUtil.isTikTokOriginal(downloadItem.format.format_id)) downloadItem.format = known
            refreshGlass()
        }
    }

    /** YTindir: the chosen format or its size changed: the free space check and the card */
    private fun onFormatChanged(@Suppress("UNUSED_PARAMETER") filesize: Long) {
        // (the free space warning is on the folder line now, see refreshGlass)
        refreshGlass()
    }

    /**
     * YTindir: the quality capsules, the format line, the round buttons and the buttons at the bottom
     * (the size on Download, the file type next to it), all from the item as it is now
     */
    private fun refreshGlass() {
        val view = view ?: return
        if (!this::downloadItem.isInitialized) return
        val context = context ?: return
        val item = downloadItem
        val audio = if (item.videoPreferences.removeAudio || QuickFormats.hasOwnSound(item.format)) listOf()
            else item.allFormats.filter { item.videoPreferences.audioFormatIDs.contains(it.format_id) }
        GlassCard.renderCapsules(view.findViewById(R.id.quality_scroll), view.findViewById(R.id.quality_row), videoCapsules())
        view.findViewById<TextView>(R.id.format_line).text =
            GlassCard.formatLines(context, GlassCard.videoFormatParts(context, item, audio))
        refreshToggles()

        // the size of what downloads: the chosen video stream and its audio
        val size = if (item.downloadSections.isEmpty() && item.format.filesize > 10L) {
            item.format.filesize + audio.sumOf { it.filesize.coerceAtLeast(0L) }
        } else 0L
        formatViewModel.setSelectedSize(DownloadType.video, size)
        GlassCard.bindFolderLine(view.findViewById(R.id.folder_line), item.downloadPath, size)
        val containerField = view.findViewById<TextInputLayout>(R.id.downloadContainer)
        formatViewModel.setSelectedContainer(DownloadType.video, FormatViewModel.ContainerState(
            item.container.ifBlank { getString(R.string.defaultValue) }.let { if (it == getString(R.string.defaultValue)) it else it.uppercase() },
            containerField?.isEnabled != false
        ))
    }

    /** YTindir: the file types, from the button next to Download */
    override fun showContainerMenu(anchor: View) {
        val view = view ?: return
        val containerField = view.findViewById<TextInputLayout>(R.id.downloadContainer)
        if (containerField?.isEnabled == false) {
            Snackbar.make(anchor, R.string.download_card_container_locked, Snackbar.LENGTH_SHORT).show()
            return
        }
        val containers = requireContext().resources.getStringArray(R.array.video_containers)
        GlassCard.showContainerMenu(anchor, containers.toList(), downloadItem.container) { containerPick?.invoke(it) }
    }

    /**
     * YTindir: one capsule per quality, down to 240p, like the quick list: the link's real formats (H.264 up to
     * 1080p, AV1 or VP9 above) with their frame rate and size (the chosen format itself for its own quality, so
     * the capsule and Download say the same), else the qualities yt-dlp picks when the download starts
     */
    private fun videoCapsules(): List<GlassCard.Capsule> {
        val item = downloadItem
        val chosenHeight = if (SocialMediaUtil.isTikTokOriginal(item.format.format_id)) null else QuickFormats.qualityHeight(item.format)
        val showSize = item.downloadSections.isEmpty()
        val real = if (QuickFormats.hasNoRealFormats(item)) listOf() else item.allFormats.toList()
        val choices = QuickFormats.realVideoChoices(real, lowest = 240)
        // TikTok's original upload has a capsule of its own, before the qualities ("Original" over "source")
        val original = real.firstOrNull { SocialMediaUtil.isTikTokOriginal(it.format_id) }?.let { source ->
            val name = getString(R.string.original_source_quality)
            val selected = SocialMediaUtil.isTikTokOriginal(item.format.format_id)
            // its quality and size, once they are known (see readTikTokOriginal)
            val known = listOfNotNull(QuickFormats.qualityHeight(source)?.let { GlassCard.qualityLabel(it) },
                if (showSize) GlassCard.sizeLabel(source.filesize) else null).joinToString(" · ")
            GlassCard.Capsule(name.substringBefore("(").trim(),
                known.ifBlank { name.substringAfter("(", "").substringBefore(")").trim() }, selected) {
                if (!selected) formatViewModel.quickPick.value = QuickPick(DownloadType.video, source)
            }
        }
        if (choices.isNotEmpty()) {
            val audioIDs = downloadViewModel.getPreferredAudioFormats(real)
            val preferredAudio = real.filter { audioIDs.contains(it.format_id) }
            val chosenAudio = if (item.videoPreferences.removeAudio) listOf()
                else real.filter { item.videoPreferences.audioFormatIDs.contains(it.format_id) }
            val chosenIsReal = real.any { it.format_id == item.format.format_id }
            return listOfNotNull(original) + choices.map { choice ->
                val height = QuickFormats.qualityHeight(choice) ?: 0
                val selected = height == chosenHeight
                // the chosen quality shows the chosen stream (it may be another codec than the capsule's own)
                val shown = if (selected && chosenIsReal) item.format else choice
                val audio = if (QuickFormats.hasOwnSound(shown)) listOf()
                    else if (selected && chosenIsReal) chosenAudio
                    else if (item.videoPreferences.removeAudio) listOf() else preferredAudio
                val size = if (showSize && shown.filesize > 10L) {
                    GlassCard.sizeLabel(shown.filesize + audio.sumOf { it.filesize.coerceAtLeast(0L) })
                } else null
                GlassCard.Capsule(GlassCard.qualityLabel(height), size ?: GlassCard.qualityHint(height), selected,
                    fps = GlassCard.fpsOf(shown)) {
                    if (!selected) formatViewModel.quickPick.value =
                        QuickPick(DownloadType.video, choice, if (QuickFormats.hasOwnSound(choice)) listOf() else preferredAudio)
                }
            }
        }
        if (original != null) return listOf(original)
        val placeholders = if (!nonSpecific && item.url.isYoutubeURL()) QuickFormats.videoFormats(item.container, lowest = 240)
            else genericVideoFormats.filter { QuickFormats.heightOf(it) != null }
        return placeholders.map { format ->
            val height = QuickFormats.heightOf(format) ?: 0
            val selected = height == chosenHeight
            GlassCard.Capsule(GlassCard.qualityLabel(height), GlassCard.qualityHint(height), selected) {
                if (!selected) formatViewModel.quickPick.value = QuickPick(DownloadType.video, format)
            }
        }
    }

    /**
     * YTindir: the round option buttons, all in one row that scrolls: Cover, Subtitles, Cut, Crop, Audio,
     * SponsorBlock and extra commands (when they are on in the settings) click their chips; Incognito is the card's
     */
    private fun setupToggles(view: View) {
        val prefs = { downloadItem.videoPreferences }
        glassToggles = GlassCard.buildToggles(view, view.findViewById(R.id.toggle_row), listOf(
            GlassCard.Toggle(R.drawable.ic_image, R.string.download_card_cover, R.id.thumbnail,
                { downloadItem.SaveThumb || prefs().embedThumbnail }),
            GlassCard.Toggle(R.drawable.ic_subtitles, R.string.download_card_subtitles, R.id.adjust_subtitles,
                { Subtitles.isOn(prefs()) }),
            GlassCard.Toggle(R.drawable.ic_cut, R.string.cut, R.id.cut, { downloadItem.downloadSections.isNotBlank() }),
            GlassCard.Toggle(R.drawable.ic_crop, R.string.crop, R.id.crop, { prefs().cropValues.isNotBlank() }),
            GlassCard.Toggle(R.drawable.ic_music, R.string.audio, R.id.adjust_audio,
                { prefs().removeAudio || prefs().alsoDownloadAsAudio }),
            GlassCard.Toggle(R.drawable.ic_chapters, R.string.chapters, R.id.chapters,
                { prefs().addChapters || prefs().splitByChapters }),
            GlassCard.Toggle(R.drawable.baseline_video_metadata, R.string.download_card_recode, R.id.recode_video,
                { prefs().recodeVideo || prefs().compatibilityMode }),
            GlassCard.Toggle(R.drawable.baseline_live_tv_24, R.string.download_card_live, R.id.adjust_live_stream,
                { prefs().liveFromStart || prefs().waitForVideoMinutes > 0 }),
            GlassCard.Toggle(R.drawable.ic_money, R.string.download_card_sponsor, R.id.sponsorblock_filters,
                { prefs().sponsorBlockFilters.any { it.isNotBlank() } }),
            GlassCard.Toggle(R.drawable.ic_label, R.string.download_card_tags, R.id.metadata_chip,
                { prefs().metadataTags.isNotEmpty() }),
            GlassCard.Toggle(R.drawable.ic_terminal, R.string.download_card_commands, R.id.extra_commands,
                { downloadItem.extraCommands.isNotBlank() }),
            GlassCard.Toggle(R.drawable.ic_incognito, R.string.download_card_incognito, null,
                { formatViewModel.cardIncognito.value }) {
                formatViewModel.cardIncognito.value = !formatViewModel.cardIncognito.value
            }
        ))
    }

    /** YTindir: green buttons for the options that are on */
    private fun refreshToggles() {
        val view = view ?: return
        if (!this::downloadItem.isInitialized) return
        GlassCard.refreshToggles(view, glassToggles)
    }
}
