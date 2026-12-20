package com.deniscerri.ytdl.ui.downloadcard

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.GalleryDlData
import com.deniscerri.ytdl.database.models.GalleryFile
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.parseData
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.ui.adapter.GalleryPreviewAdapter
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputLayout
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The Gallery tab of the download card: pick files from the images on top of it and adjust how gallery-dl saves them. */
class DownloadGalleryFragment(
    private var resultItem: ResultItem? = null,
    private val currentDownloadItem: DownloadItem? = null
) : Fragment(), GUISync {
    override lateinit var downloadItem: DownloadItem
    override val isReady get() = ::downloadItem.isInitialized
    private lateinit var downloadViewModel: DownloadViewModel

    private var files: List<GalleryFile> = listOf()
    private var truncated = false
    private val selected = sortedSetOf<Int>()
    private val options get() = downloadItem.galleryOptions

    private val previewAdapter = GalleryPreviewAdapter(::showFullScreen, ::toggle)
    /** The whole card while this tab is open. Its images sit above the tabs, so swiping through them doesn't switch tabs. */
    var card: View? = null
        set(value) {
            field = value
            refreshPreview()
        }
    private lateinit var saveDir: TextInputLayout
    private lateinit var freeSpace: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_download_gallery, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        lifecycleScope.launch {
            downloadItem = withContext(Dispatchers.IO) {
                currentDownloadItem?.let {
                    Gson().fromJson(Gson().toJson(it), DownloadItem::class.java).apply { type = DownloadType.gallery }
                } ?: downloadViewModel.createDownloadItemFromResult(resultItem, resultItem?.url ?: "", DownloadType.gallery)
            }
            bindSaveDir(view)
            bindChips(view)
            loadFiles()
        }
    }

    override fun updateTitleAuthor(t: String, a: String) {
        downloadItem.title = t
        downloadItem.author = a
    }

    override fun updateUI(res: ResultItem?) {
        resultItem = res ?: return
        if (!::downloadItem.isInitialized) return
        downloadItem.title = res.title
        downloadItem.author = res.author
        downloadItem.thumb = res.thumb
        lifecycleScope.launch { loadFiles() }
    }

    // an empty selection would become an empty range, which gallery-dl reads as "everything"
    override fun cannotDownloadReason(): Int? =
        if (::downloadItem.isInitialized && files.isNotEmpty() && selected.isEmpty()) R.string.gallery_select_files else null

    private fun bindSaveDir(view: View) {
        saveDir = view.findViewById(R.id.outputPath)
        freeSpace = view.findViewById(R.id.freespace)
        saveDir.editText!!.apply {
            isFocusable = false
            isClickable = true
            setOnClickListener {
                pathResultLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                ))
            }
        }
        UiUtil.setupRecentDownloadPaths(saveDir) { setDownloadPath(it) }
        setDownloadPath(downloadItem.downloadPath)
    }

    private fun bindChips(view: View) {
        UiUtil.configureGallery(
            view,
            requireActivity(),
            listOf(downloadItem),
            fileTypesSet = { updateState() },
            bundleSet = {},
            layoutSet = {},
            writeMetadataClicked = {},
            extraCommandsClicked = { changed ->
                AddExtraCommandsDialog(downloadItem, object : ExtraCommandsListener {
                    override fun onChangeExtraCommand(c: String) {
                        downloadItem.extraCommands = c
                        changed(c)
                    }
                }).show(parentFragmentManager, "extraCommands")
            }
        )
    }

    /**
     * Uses the files from the result, or fetches them when the card was opened on a queued item.
     * An unfetched card waits for Update instead, which fills in the whole card and not only this grid.
     */
    private suspend fun loadFiles() {
        var data = resultItem?.parseData() as? GalleryDlData
        if ((data == null || data.files.isEmpty()) && currentDownloadItem != null) {
            view?.findViewById<TextView>(R.id.gallery_files_summary)?.text = getString(R.string.loading)
            val url = downloadItem.url
            data = withContext(Dispatchers.IO) { runCatching { GalleryDlUtil(requireContext()).getFiles(url) }.getOrNull() }
        }
        files = data?.files.orEmpty()
        truncated = data?.truncated == true
        selectFromRange()
        refreshPreview()
        updateState()
    }

    private fun selectFromRange() {
        selected.clear()
        selected.addAll(if (options.range.isBlank()) files.map { it.num } else GalleryDlUtil.parseRange(options.range, files.size))
    }

    private fun toggle(num: Int, on: Boolean) = setSelection(if (on) selected + num else selected - num)

    /** The selection drives the range: everything picked means no range, so files past the loaded pages come along too. */
    private fun setSelection(nums: Collection<Int>) {
        selected.clear()
        selected.addAll(nums)
        options.range = if (selected.size == files.size) "" else GalleryDlUtil.compressRange(selected.toList())
        previewAdapter.setSelected(selected)
        updateState()
    }

    private fun refreshPreview() {
        val card = card ?: return
        card.findViewById<View>(R.id.gallery_preview).isVisible = files.isNotEmpty()
        if (files.isEmpty()) return
        card.findViewById<RecyclerView>(R.id.gallery_preview_images).apply {
            isVisible = files.any { GalleryPreviewAdapter.previewUrl(it, downloadItem.thumb) != null }
            // a strip stays inside the sheet's rounded corners, a single image meets its edges
            val padding = if (files.size > 1) (STRIP_PADDING_DP * resources.displayMetrics.density).toInt() else 0
            setPadding(padding, padding, padding, 0)
            if (adapter !== previewAdapter) adapter = previewAdapter
        }
        card.findViewById<View>(R.id.gallery_preview_count).apply {
            isVisible = files.size > 1
            setOnClickListener { showAllFiles() }
        }
        card.doOnLayout { previewAdapter.submit(files, selected, downloadItem.thumb, it.width, resources.displayMetrics.heightPixels / 2) }
        // with the images the card is taller than a half open sheet
        BottomSheetBehavior.from(card.parent as View).apply {
            skipCollapsed = true
            // settling again would fight the tab switch animation
            if (state != BottomSheetBehavior.STATE_EXPANDED) state = BottomSheetBehavior.STATE_EXPANDED
        }
        updateState()
    }

    /** Counts, chip badges and the expected file count all follow the selection and the options. */
    private fun updateState() {
        val view = view ?: return
        val o = options
        val picked = if (o.range.isBlank()) files else files.filter { it.num in selected }
        val typed = if (o.fileTypes.isEmpty()) picked else picked.filter { it.type in o.fileTypes }
        // past the loaded pages the real count is unknown, unless an explicit range says it
        o.expectedFiles = when {
            o.range.isNotBlank() -> GalleryDlUtil.rangeCount(o.range).takeIf { o.fileTypes.isEmpty() } ?: typed.size
            truncated || files.isEmpty() -> 0
            else -> typed.size
        }

        view.findViewById<TextView>(R.id.gallery_files_summary).apply {
            isVisible = files.isEmpty()
            text = getString(R.string.gallery_files_unknown)
        }
        card?.findViewById<TextView>(R.id.gallery_preview_count)?.text =
            getString(R.string.gallery_selected_of, selected.size, if (truncated) "${files.size}+" else files.size.toString())

        // the images already pick single files; a type filter matters for unloaded files or mixed galleries
        view.findViewById<Chip>(R.id.gallery_file_types).isVisible = truncated || files.isEmpty() || files.map { it.type }.distinct().size > 1
    }

    private fun showAllFiles() {
        if (parentFragmentManager.findFragmentByTag(SELECT_FILES_TAG) != null) return
        SelectGalleryFilesDialog(downloadItem.url, files, truncated, selected, object : SelectGalleryFilesDialog.OnFilesSelectedListener {
            override fun onFilesSelected(files: List<GalleryFile>, truncated: Boolean, selected: Set<Int>) {
                this@DownloadGalleryFragment.files = files
                this@DownloadGalleryFragment.truncated = truncated
                setSelection(selected)
                refreshPreview()
            }
        }).show(parentFragmentManager, SELECT_FILES_TAG)
    }

    private fun showFullScreen(position: Int) {
        if (parentFragmentManager.findFragmentByTag(VIEWER_TAG) != null) return
        GalleryViewerDialog(files, selected, downloadItem.thumb, position, ::toggle).show(parentFragmentManager, VIEWER_TAG)
    }

    private val pathResultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        res.data?.data?.let {
            requireActivity().contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            setDownloadPath(it.toString())
        }
    }

    private fun setDownloadPath(path: String) {
        downloadItem.downloadPath = path
        saveDir.editText?.setText(FileUtil.formatPath(path))
        val free = FileUtil.convertFileSize(File(FileUtil.formatPath(path)).freeSpace)
        freeSpace.text = getString(R.string.freespace) + ": " + free
        freeSpace.isVisible = free != "?"
    }

    companion object {
        private const val STRIP_PADDING_DP = 12
        private const val SELECT_FILES_TAG = "selectGalleryFiles"
        private const val VIEWER_TAG = "galleryViewer"
    }
}
