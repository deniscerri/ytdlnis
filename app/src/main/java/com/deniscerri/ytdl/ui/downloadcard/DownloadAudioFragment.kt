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
import com.deniscerri.ytdl.util.Extensions.applyFilenameTemplateForCuts
import com.deniscerri.ytdl.util.Extensions.createBadge
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.QuickFormats
import com.deniscerri.ytdl.util.QuickPick
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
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


class DownloadAudioFragment(private var resultItem: ResultItem? = null, private var currentDownloadItem: DownloadItem? = null, private var url: String = "", private var nonSpecific: Boolean = false) : Fragment(), GUISync, GlassContainerHost {
    private var fragmentView: View? = null
    private var activity: Activity? = null
    private lateinit var downloadViewModel : DownloadViewModel
    private lateinit var resultViewModel : ResultViewModel
    private lateinit var ytdlpViewModel : YTDLPViewModel
    private lateinit var formatViewModel : FormatViewModel
    private lateinit var saveDir : TextInputLayout
    private lateinit var freeSpace : TextView
    private lateinit var genericAudioFormats: MutableList<Format>

    lateinit var downloadItem : DownloadItem
    lateinit var title : TextInputLayout
    lateinit var author : TextInputLayout
    lateinit var preferences: SharedPreferences
    private lateinit var shownFields: List<String>

    private var disabledCutClicked: Boolean = false
    private var selectedThumbnailPrefs: Pair<Boolean, Boolean?>? = null
    // YTindir: the card's round option buttons, the file type button's choice and the quick choices' listener
    private var glassToggles: List<Pair<View, GlassCard.Toggle>> = listOf()
    private var containerPick: ((Int) -> Unit)? = null
    private var quickPickJob: kotlinx.coroutines.Job? = null

    @SuppressLint("RestrictedApi")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        fragmentView = inflater.inflate(R.layout.fragment_download_audio, container, false)
        activity = getActivity()
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
        ytdlpViewModel = ViewModelProvider(requireActivity())[YTDLPViewModel::class.java]
        formatViewModel = ViewModelProvider(requireActivity())[FormatViewModel::class.java]
        genericAudioFormats = FormatUtil(requireContext()).getGenericAudioFormats(requireContext().resources)
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        shownFields = preferences.getStringSet("modify_download_card", requireContext().resources.getStringArray(R.array.modify_download_card_values).toSet())!!.toList()
        // YTindir: the incognito button of the option row follows the card's incognito
        viewLifecycleOwner.lifecycleScope.launch {
            formatViewModel.cardIncognito.collect { refreshToggles() }
        }
        return fragmentView
    }

    // YTindir: a quick choice made before the formats were read, made again on the real ones when they arrive
    private var pendingQuickPick: QuickPick? = null

    /** YTindir: set by the card before [updateUI]: this data is only YouTube's first answer */
    var dataIsEarly = false
    // the formats shown now are from that first answer
    private var formatsAreEarly = false
    // the user picked a format: later data keeps it (a format picked by the settings is picked again on it)
    private var formatChosen = false
    // the title and author of the first answer: still in their fields, they give way to yt-dlp's
    private var earlyTitle: String? = null
    private var earlyAuthor: String? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        lifecycleScope.launch {
            // the first answer can be faster than the page itself
            if (savedInstanceState?.containsKey("updated") == true) {
                withTimeoutOrNull(5000) { while (!this@DownloadAudioFragment::downloadItem.isInitialized) delay(16); true } ?: return@launch
            }
            downloadItem = withContext(Dispatchers.IO) {
                if (savedInstanceState?.containsKey("updated") == true) {
                    downloadItem.apply {
                        // YTindir: the user's choice stays when the new data still has it
                        val previousFormat = format
                        val wasEarly = formatsAreEarly
                        formatsAreEarly = dataIsEarly
                        val mayKeep = !wasEarly || formatChosen
                        title = resultItem!!.title
                        author = resultItem!!.author
                        allFormats = resultItem!!.formats.toMutableList()
                        // YTindir: and a quick list choice (MP3, M4A) is not one of the link's formats: it stays
                        format = (if (mayKeep) YoutubeEarlyInfo.sameStream(previousFormat, wasEarly, allFormats) else null) ?: previousFormat.takeIf { QuickFormats.isQuickAudio(it) }
                            ?: downloadViewModel.getFormat(allFormats, DownloadType.audio, url)
                        duration = resultItem!!.duration
                        playlistIndex = resultItem!!.playlistIndex
                        playlistURL = resultItem!!.playlistURL
                        playlistTitle = resultItem!!.playlistTitle
                        thumb = resultItem!!.thumb
                        website = resultItem!!.website
                        url = resultItem!!.url
                    }
                }else if (currentDownloadItem != null){
                    //object cloning
                    val string = Gson().toJson(currentDownloadItem, DownloadItem::class.java)
                    Gson().fromJson(string, DownloadItem::class.java)
                }else{
                    formatsAreEarly = dataIsEarly
                    downloadViewModel.createDownloadItemFromResult(resultItem, url, DownloadType.audio)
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
                        title.endIconMode = TextInputLayout.END_ICON_CUSTOM
                        title.endIconDrawable = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_refresh)
                        downloadItem.title = title.editText?.text.toString()
                    }

                    if (!listOf(resultItem?.author, downloadItem.author).contains(author.editText?.text.toString())){
                        author.endIconMode = TextInputLayout.END_ICON_CUSTOM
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
                    formats.addAll(resultItem?.formats?.filter { it.format_note.contains("audio", ignoreCase = true) } ?: listOf())
                }else{
                    //if its updating a present downloaditem and its the wrong category
                    if (currentDownloadItem!!.type != DownloadType.audio){
                        downloadItem.type = DownloadType.audio
                        runCatching {
                            downloadItem.format = downloadViewModel.getFormat(downloadItem.allFormats, DownloadType.audio, downloadItem.url)
                        }.onFailure {
                            downloadItem.format = genericAudioFormats.last()
                        }
                    }
                }
                if (formats.isEmpty()) formats.addAll(downloadItem.allFormats.filter { it.vcodec.isBlank() || it.vcodec == "none"})

                val containers = requireContext().resources.getStringArray(R.array.audio_containers)
                var containerPreference = sharedPreferences.getString("audio_format", "Default")
                if (containerPreference == "Default") containerPreference = getString(R.string.defaultValue)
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

                if (formats.isEmpty()) formats = genericAudioFormats

                val formatCard = view.findViewById<MaterialCardView>(R.id.format_card_constraintLayout)
                val chosenFormat = downloadItem.format
                val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, chosenFormat, null, showSize = downloadItem.downloadSections.isEmpty())
                onFormatChanged(filesize)
                val listener = object : OnFormatClickListener {
                    override fun onFormatClick(formatTuple: FormatTuple) {
                        // a choice of its own: an earlier quick choice is not made again
                        pendingQuickPick = null
                        formatChosen = true
                        formatTuple.format?.apply {
                            downloadItem.format = this
                            val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, this, null, showSize = downloadItem.downloadSections.isEmpty())
                            onFormatChanged(filesize)
                        }
                    }

                    override fun onFormatsUpdated(allFormats: List<Format>) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            resultItem?.apply {
                                this.formats = allFormats.filter { !genericAudioFormats.contains(it) }
                                resultViewModel.update(this)
                            }

                            currentDownloadItem?.apply {
                                downloadViewModel.updateDownloadItemFormats(this.id, allFormats.filter { !genericAudioFormats.contains(it) })
                            }
                        }
                        formats = allFormats.filter { !genericAudioFormats.contains(it) }.toMutableList()
                        formats.removeAll(genericAudioFormats)
                        // YTindir: the quick list's MP3 stays chosen when the formats are read again
                        val preferredFormat = downloadItem.format.takeIf { it.format_id == QuickFormats.AUDIO_MP3 }
                            ?: downloadViewModel.getFormat(formats, DownloadType.audio, downloadItem.url)
                        downloadItem.format = preferredFormat
                        downloadItem.allFormats = formats
                        val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, preferredFormat, null, showSize = downloadItem.downloadSections.isEmpty())
                        onFormatChanged(filesize)
                    }
                }
                fun showFormatSheet() {
                    if (parentFragmentManager.findFragmentByTag("formatSheet") == null){
                        formatViewModel.setItem(downloadItem, !nonSpecific)
                        // YTindir: a format from the full list also sets its file type (Opus → OPUS, AAC → M4A,
                        // anything else the default), so the card's capsules follow the choice
                        val sheetListener = object : OnFormatClickListener by listener {
                            override fun onFormatClick(formatTuple: FormatTuple) {
                                val format = formatTuple.format ?: return listener.onFormatClick(formatTuple)
                                val codec = format.acodec.lowercase()
                                val type = when {
                                    codec.startsWith("opus") -> "opus"
                                    codec.startsWith("mp4a") || codec.startsWith("aac") || format.container.equals("m4a", true) -> "m4a"
                                    else -> getString(R.string.defaultValue)
                                }
                                formatViewModel.quickPick.value = QuickPick(DownloadType.audio, format, audioContainer = type)
                            }
                        }
                        val bottomSheet = FormatSelectionBottomSheetDialog(sheetListener)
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
                                itemProvider = { if (this@DownloadAudioFragment::downloadItem.isInitialized) downloadItem else null }
                            }.show(parentFragmentManager, "quickFormatSheet")
                        }
                    } else {
                        showFormatSheet()
                    }
                }
                formatCard.setOnClickListener { openQuickOrFullList() }

                // YTindir: a new YouTube download opens with the quick list over the card (once; the data
                // arriving runs this again with "updated")
                if (savedInstanceState?.containsKey("updated") != true && formatViewModel.quickAutoOpen.value == DownloadType.audio) {
                    formatViewModel.quickAutoOpen.value = null
                    view.post { if (isAdded && this@DownloadAudioFragment::downloadItem.isInitialized) openQuickOrFullList() }
                }
                formatCard.setOnLongClickListener {
                    UiUtil.showFormatDetails(downloadItem.format, requireActivity())
                    true
                }
                // YTindir: the card shows the choices itself (capsules); the line under them opens
                // the full format list, a long tap shows the chosen format's details
                view.findViewById<TextView>(R.id.format_line).apply {
                    setOnClickListener { showFormatSheet() }
                    setOnLongClickListener {
                        UiUtil.showFormatDetails(downloadItem.format, requireActivity())
                        true
                    }
                }


                container?.isEnabled = true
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
                containerAutoCompleteTextView.setText(downloadItem.container.ifEmpty { getString(R.string.defaultValue) }, false)

                val containerClickListener =
                    AdapterView.OnItemClickListener { _: AdapterView<*>?, _: View?, index: Int, _: Long ->
                        downloadItem.container = containers[index]
                        if (containers[index] == getString(R.string.defaultValue)) downloadItem.container = ""
                        if (downloadItem.container == "wav") {
                            if (selectedThumbnailPrefs == null) {
                                selectedThumbnailPrefs = downloadItem.audioPreferences.embedThumb to downloadItem.audioPreferences.cropThumb
                            }
                            downloadItem.audioPreferences.embedThumb = false
                            downloadItem.audioPreferences.cropThumb = false
                            view.findViewById<Chip>(R.id.thumbnail).apply {
                                isEnabled = false
                                isChecked = false
                                createBadge(requireContext(), 0)
                            }
                        }else {
                            val chip = view.findViewById<Chip>(R.id.thumbnail)
                            chip.isEnabled = true
                            selectedThumbnailPrefs?.let { (embed, crop) ->
                                downloadItem.audioPreferences.embedThumb = embed
                                downloadItem.audioPreferences.cropThumb = crop
                                chip.createBadge(requireContext(), listOf(embed, crop).count { it == true })
                            }
                            selectedThumbnailPrefs = null
                        }
                        refreshGlass()
                    }
                (container!!.editText as AutoCompleteTextView?)!!.onItemClickListener = containerClickListener
                // YTindir: the file type button next to Download picks from the same list
                containerPick = { index ->
                    if (index in containers.indices) {
                        containerClickListener.onItemClick(null, null, index, 0)
                        containerAutoCompleteTextView.setText(containers[index], false)
                    }
                }

                // YTindir: an audio choice from the quick list (Opus, M4A, MP3), made here or in the video
                // tab: its codec, and its file type in the container field (one listener: the data arriving runs
                // this again)
                quickPickJob?.cancel()
                quickPickJob = launch {
                    formatViewModel.quickPick.collect { picked ->
                        if (picked == null || picked.type != DownloadType.audio) return@collect
                        formatViewModel.quickPick.value = null
                        val index = containers.indexOf(picked.audioContainer ?: picked.format.container)
                        if (index >= 0) {
                            containerClickListener.onItemClick(null, null, index, 0)
                            containerAutoCompleteTextView.setText(containers[index], false)
                        }
                        listener.onFormatClick(FormatTuple(picked.format, null))
                        // only a placeholder (picked before the formats were read) is made again on the real ones
                        pendingQuickPick = picked.takeIf { QuickFormats.isQuickAudio(it.format) }
                    }
                }

                // YTindir: a quick choice made before the data arrived stays chosen, on the link's real formats now
                if (savedInstanceState?.containsKey("updated") == true) {
                    pendingQuickPick?.let { picked ->
                        pendingQuickPick = null
                        formatViewModel.quickPick.value = QuickFormats.resolveAudioPick(picked, downloadItem.allFormats) {
                            FormatUtil(requireContext()).sortAudioFormats(it, url = downloadItem.url)
                        }
                    }
                }
                formatViewModel.quickItemVersion.value++



                view.findViewById<LinearLayout>(R.id.adjust).apply {
                    // YTindir: always: the card's round buttons open these options
                    visibility = View.VISIBLE
                    if (isVisible){
                        UiUtil.configureAudio(
                            view,
                            requireActivity(),
                            ytdlpViewModel,
                            listOf(downloadItem),
                            metadataClicked = { changed ->
                                if (parentFragmentManager.findFragmentByTag("metadataSheet") == null) {
                                    MetadataBottomSheetDialog(listOf(downloadItem), nonSpecific, changed).show(parentFragmentManager, "metadataSheet")
                                }
                            },
                            embedThumbClicked = {
                                downloadItem.audioPreferences.embedThumb = it
                                refreshToggles()
                            },
                            cropThumbClicked = {
                                downloadItem.audioPreferences.cropThumb = it
                                refreshToggles()
                            },
                            splitByChaptersClicked = {
                                downloadItem.audioPreferences.splitByChapters = it
                                refreshToggles()
                            },
                            bitrateSet = {
                                downloadItem.audioPreferences.bitrate = it
                                refreshGlass()
                            },
                            filenameTemplateSet = {
                                downloadItem.customFileNameTemplate = it
                            },
                            sponsorBlockClicked = { changed ->
                                if (parentFragmentManager.findFragmentByTag("sponsorBlockSheet") == null) {
                                    val bottomSheet = SponsorBlockBottomSheetDialog(downloadItem, resultItem?.urls ?: "", changed)
                                    bottomSheet.show(parentFragmentManager, "sponsorBlockSheet")
                                }
                            },
                            sponsorBlockItemsSet = { values, checkedItems ->
                                downloadItem.audioPreferences.sponsorBlockFilters.clear()
                                for (i in checkedItems.indices) {
                                    if (checkedItems[i]) {
                                        downloadItem.audioPreferences.sponsorBlockFilters.add(values[i])
                                    }
                                }
                                refreshToggles()
                            },
                            cutClicked = {cutVideoListener ->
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
                                val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, downloadItem.format, showSize = downloadItem.downloadSections.isEmpty())
                                onFormatChanged(filesize)

                                if (it.isNotBlank()){
                                    downloadItem.customFileNameTemplate = downloadItem.customFileNameTemplate.applyFilenameTemplateForCuts()
                                }else{
                                    downloadItem.customFileNameTemplate = downloadViewModel.applySubdirectoryPreferences(
                                        sharedPreferences.getString("file_name_template_audio", NameTemplates.DEFAULT)!!
                                    )
                                }

                            },
                            mergeCutsChanged = { mergeCuts ->
                                downloadItem.mergeCuts = mergeCuts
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
                            lyricsClicked = { changed ->
                                if (parentFragmentManager.findFragmentByTag("lyricsSheet") == null) {
                                    val bottomSheet = LyricsBottomSheetDialog(downloadItem, resultItem?.urls ?: "") {
                                        changed()
                                        refreshToggles()
                                    }
                                    bottomSheet.show(parentFragmentManager, "lyricsSheet")
                                }
                            }
                        )
                    }
                }
                setupToggles(view)
                refreshGlass()
            }catch (e : Exception){
                e.printStackTrace()
            }
            super.onViewCreated(view, savedInstanceState)

            view.findViewById<Chip>(R.id.cut).apply {
                if (this.isEnabled && savedInstanceState?.containsKey("click_cut") == true) {
                    this.performClick()
                }
            }
        }

    }

    @SuppressLint("RestrictedApi")
    fun updateSelectedAudioFormat(formatID: String){
        val formats = (resultItem?.formats ?: listOf()) + genericAudioFormats
        formats.find { it.format_id == formatID }?.apply {
            downloadItem.format = this
            val formatCard = requireView().findViewById<MaterialCardView>(R.id.format_card_constraintLayout)
            val filesize = UiUtil.populateFormatCard(requireContext(), formatCard, downloadItem.format, listOf(), showSize = downloadItem.downloadSections.isEmpty())
            onFormatChanged(filesize)
        }
    }

    override fun updateTitleAuthor(t: String, a: String){
        downloadItem.title = t
        downloadItem.author = a
        title.editText?.setText(t)
        title.endIconMode = END_ICON_NONE
        author.editText?.setText(a)
        author.endIconMode = END_ICON_NONE
    }

    override fun updateUI(res: ResultItem?){
        resultItem = res
        val state = Bundle()
        state.putBoolean("updated", true)
        if (disabledCutClicked) {
            state.putBoolean("click_cut", true)
            disabledCutClicked = false
        }
        onViewCreated(requireView(),savedInstanceState = state)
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

    /** YTindir: the chosen format or its size changed: the free space check and the card */
    private fun onFormatChanged(@Suppress("UNUSED_PARAMETER") filesize: Long) {
        // (the free space warning is on the folder line now, see refreshGlass)
        refreshGlass()
    }

    /**
     * YTindir: the capsules, the format line, the round buttons and the buttons at the bottom (the size on
     * Download, the file type next to it), all from the item as it is now
     */
    private fun refreshGlass() {
        val view = view ?: return
        if (!this::downloadItem.isInitialized) return
        val context = context ?: return
        val (capsules, size) = audioCapsules()
        GlassCard.renderCapsules(view.findViewById(R.id.quality_scroll), view.findViewById(R.id.quality_row), capsules)
        view.findViewById<TextView>(R.id.format_line).text =
            GlassCard.formatLine(context, GlassCard.audioFormatParts(context, downloadItem))
        refreshToggles()
        formatViewModel.setSelectedSize(DownloadType.audio, size)
        GlassCard.bindFolderLine(view.findViewById(R.id.folder_line), downloadItem.downloadPath, size)
        val chosen = GlassCard.chosenContainer(context, downloadItem)
        val containerField = view.findViewById<TextInputLayout>(R.id.downloadContainer)
        formatViewModel.setSelectedContainer(DownloadType.audio, FormatViewModel.ContainerState(
            chosen?.uppercase() ?: getString(R.string.defaultValue), containerField?.isEnabled != false
        ))
    }

    /** YTindir: the file types, from the button next to Download */
    override fun showContainerMenu(anchor: View) {
        val containers = requireContext().resources.getStringArray(R.array.audio_containers)
        GlassCard.showContainerMenu(anchor, containers.toList(), downloadItem.container) { containerPick?.invoke(it) }
    }

    /**
     * YTindir: the audio choices as capsules, like the quick list: the link's Opus and M4A (AAC) as they are and
     * an MP3 made from its best audio. The chosen one is the item's file type (the button next to Download
     * changes it too), else its format; another file type (FLAC...) or format gets a capsule of its own.
     * Also gives back the size of the chosen one, for the Download button.
     */
    private fun audioCapsules(): Pair<List<GlassCard.Capsule>, Long> {
        val item = downloadItem
        val context = requireContext()
        val showSize = item.downloadSections.isEmpty()
        val real = if (QuickFormats.hasNoRealFormats(item)) listOf() else item.allFormats.toList()
        val formatUtil = FormatUtil(context)
        val realAudio = QuickFormats.realAudioChoices(real) { formatUtil.sortAudioFormats(it, url = item.url) }
        val (quickOpus, quickM4a, quickMp3) = QuickFormats.audioFormats()
        val opus = realAudio.firstOrNull { it.first == "opus" }?.second ?: quickOpus.takeIf { real.isEmpty() }
        val aac = realAudio.firstOrNull { it.first == "m4a" }?.second
        val m4a = aac ?: quickM4a
        val mp3Size = QuickFormats.mp3SizeEstimate(aac, item.duration) ?: 0L

        val own = item.format
        val ownIsReal = real.any { it.format_id == own.format_id }
        val container = GlassCard.chosenContainer(context, item)
        // which capsule is the item's choice
        val chosenKey = when {
            own.format_id == QuickFormats.AUDIO_MP3 -> "mp3"
            container == "mp3" -> "mp3"
            container == "opus" && opus != null -> "opus"
            container == "m4a" -> "m4a"
            container != null -> "other"
            own.format_id == opus?.format_id || own.format_id == QuickFormats.AUDIO_OPUS -> "opus"
            own.format_id == m4a.format_id || own.format_id == QuickFormats.AUDIO_M4A -> "m4a"
            else -> "other"
        }

        fun sizeOf(format: Format): Long = if (showSize) format.filesize.coerceAtLeast(0L) else 0L
        fun sub(bytes: Long, format: Format?): String? =
            GlassCard.sizeLabel(bytes) ?: format?.let { QuickFormats.kbpsLabel(it) }
        fun pick(format: Format, container: String) {
            formatViewModel.quickPick.value = QuickPick(DownloadType.audio, format, audioContainer = container)
        }
        // the chosen capsule shows what really downloads: the item's own stream when it is a real one
        fun shownFor(key: String, format: Format): Format = if (key == chosenKey && ownIsReal) own else format

        val capsules = mutableListOf<GlassCard.Capsule>()
        var selectedSize = 0L
        if (chosenKey == "other") {
            val label = container?.uppercase()
                ?: own.container.ifBlank { own.acodec.substringBefore(".") }.uppercase().ifBlank { getString(R.string.download_card_best) }
            val bytes = if (ownIsReal) sizeOf(own) else 0L
            selectedSize = bytes
            capsules.add(GlassCard.Capsule(label, sub(bytes, own.takeIf { ownIsReal }), true) {})
        }
        opus?.let { format ->
            val shown = shownFor("opus", format)
            val bytes = sizeOf(shown)
            if (chosenKey == "opus") selectedSize = bytes
            capsules.add(GlassCard.Capsule("OPUS", sub(bytes, shown), chosenKey == "opus") {
                if (chosenKey != "opus") pick(format, "opus")
            })
        }
        run {
            val shown = shownFor("m4a", m4a)
            // an Instagram post with a login: the app's xHE-AAC as AAC-LC at the audio bitrate (see DownloadWorker)
            val appKbps = GlassCard.instagramAppAudioBitrate(context, item)?.removeSuffix("k")?.toIntOrNull()
            val bytes = if (appKbps != null) { if (showSize) QuickFormats.mp3SizeEstimate(aac, item.duration, appKbps) ?: 0L else 0L }
                else sizeOf(shown)
            if (chosenKey == "m4a") selectedSize = bytes
            val label = if (appKbps != null) GlassCard.sizeLabel(bytes) ?: "$appKbps kbps"
                else sub(bytes, shown) ?: if (aac == null) "AAC" else null
            capsules.add(GlassCard.Capsule("M4A", label, chosenKey == "m4a") {
                if (chosenKey != "m4a") pick(m4a, "m4a")
            })
        }
        run {
            val bytes = if (showSize) mp3Size else 0L
            if (chosenKey == "mp3") selectedSize = bytes
            val kbps = item.audioPreferences.bitrate.takeIf { it.isNotBlank() } ?: "${QuickFormats.MP3_KBPS} kbps"
            capsules.add(GlassCard.Capsule("MP3", GlassCard.sizeLabel(bytes) ?: kbps, chosenKey == "mp3") {
                if (chosenKey != "mp3") pick(quickMp3.copy(filesize = mp3Size), "mp3")
            })
        }
        return capsules to selectedSize
    }

    /**
     * YTindir: the round option buttons, all in one row that scrolls: Cover, Lyrics, Bitrate, Cut, Chapters,
     * SponsorBlock and extra commands (when they are on) click their chips; Incognito is the card's
     */
    private fun setupToggles(view: View) {
        val prefs = { downloadItem.audioPreferences }
        glassToggles = GlassCard.buildToggles(view, view.findViewById(R.id.toggle_row), listOf(
            GlassCard.Toggle(R.drawable.ic_image, R.string.download_card_cover, R.id.thumbnail, { prefs().embedThumb }),
            GlassCard.Toggle(R.drawable.ic_lyrics, R.string.download_card_lyrics, R.id.lyrics,
                { prefs().embedLyrics || prefs().saveLrc }),
            GlassCard.Toggle(R.drawable.ic_speed, R.string.bitrate, R.id.audio_bitrate, { prefs().bitrate.isNotBlank() }),
            GlassCard.Toggle(R.drawable.ic_cut, R.string.cut, R.id.cut, { downloadItem.downloadSections.isNotBlank() }),
            GlassCard.Toggle(R.drawable.ic_chapters, R.string.chapters, R.id.split_by_chapters, { prefs().splitByChapters }),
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
