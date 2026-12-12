package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.GalleryFile
import com.deniscerri.ytdl.ui.adapter.GalleryFilesAdapter
import com.deniscerri.ytdl.util.DragSelectTouchListener
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.google.android.material.bottomappbar.BottomAppBar
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Every file of a gallery in a grid, the gallery counterpart of [SelectPlaylistItemsDialog]:
 * tap or drag to pick files, or type a range. The download card only changes when OK is pressed.
 */
class SelectGalleryFilesDialog(
    private val url: String = "",
    private var files: List<GalleryFile> = listOf(),
    private var truncated: Boolean = false,
    selected: Set<Int> = setOf(),
    private val listener: OnFilesSelectedListener? = null
) : BottomSheetDialogFragment() {

    interface OnFilesSelectedListener {
        fun onFilesSelected(files: List<GalleryFile>, truncated: Boolean, selected: Set<Int>)
    }

    private val selected = selected.toSortedSet()
    private var loading = false
    private var canLoadMore = true
    private var isProgrammaticChange = false

    private lateinit var adapter: GalleryFilesAdapter
    private lateinit var count: TextView
    private lateinit var ok: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var rangeInput: TextInputLayout
    private lateinit var bottomAppBar: BottomAppBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // recreated by the system without its arguments: nothing to pick from
        if (listener == null) dismiss()
    }

    @SuppressLint("RestrictedApi")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        val view = LayoutInflater.from(context).inflate(R.layout.select_gallery_files, null)
        dialog.setContentView(view)
        dialog.window?.navigationBarColor = SurfaceColors.SURFACE_1.getColor(requireActivity())
        dialog.setOnShowListener {
            val behavior = BottomSheetBehavior.from(view.parent as View)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            // dragging inside the grid selects files instead of pulling the sheet down
            behavior.isDraggable = false
        }

        count = view.findViewById(R.id.count)
        progress = view.findViewById(R.id.loadingItemsProgress)
        ok = view.findViewById(R.id.bottomsheet_ok_button)
        ok.setOnClickListener {
            listener?.onFilesSelected(files, truncated, selected)
            dismiss()
        }

        adapter = GalleryFilesAdapter(onToggle = { num, on -> select(if (on) selected + num else selected - num) })
        view.findViewById<RecyclerView>(R.id.gallery_files_recyclerview).apply {
            layoutManager = GridLayoutManager(requireContext(), COLUMNS)
            adapter = this@SelectGalleryFilesDialog.adapter
            DragSelectTouchListener.attach(this)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (!recyclerView.canScrollVertically(1)) loadMore()
                }
            })
        }
        adapter.submit(files, truncated, selected)

        rangeInput = view.findViewById(R.id.range_textinput)
        rangeInput.editText!!.doAfterTextChanged {
            if (isProgrammaticChange) return@doAfterTextChanged
            val range = it.toString()
            select(if (range.isBlank()) allNums() else GalleryDlUtil.parseRange(range, files.size).filter { n -> n in 1..files.size }, fromRangeInput = true)
        }

        view.findViewById<FloatingActionButton>(R.id.check_all).setOnClickListener {
            select(if (selected.size == files.size) listOf() else allNums())
        }

        bottomAppBar = view.findViewById(R.id.bottomAppBar)
        bottomAppBar.setOnMenuItemClickListener { m ->
            when (m.itemId) {
                R.id.invert_selected -> select(allNums() - selected)
                R.id.select_between -> select(selected + (selected.first()..selected.last()))
            }
            true
        }

        updateState(fromRangeInput = false)
    }

    override fun onResume() {
        super.onResume()
        ViewCompat.setOnApplyWindowInsetsListener(bottomAppBar) { v, _ ->
            // Prevent extra bottom padding
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, 0)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun allNums() = files.map { it.num }

    private fun select(nums: Collection<Int>, fromRangeInput: Boolean = false) {
        selected.clear()
        selected.addAll(nums)
        adapter.setSelected(selected)
        updateState(fromRangeInput)
    }

    private fun updateState(fromRangeInput: Boolean) {
        val total = if (truncated) "${files.size}+" else files.size.toString()
        count.text = getString(R.string.gallery_selected_of, selected.size, total)
        ok.isEnabled = selected.isNotEmpty()
        bottomAppBar.menu.findItem(R.id.select_between).isVisible =
            selected.size == 2 && selected.last() - selected.first() > 1
        if (!fromRangeInput) {
            // everything picked reads as an empty range, which is also how gallery-dl spells "all files"
            isProgrammaticChange = true
            rangeInput.editText!!.setText(if (selected.size == files.size) "" else GalleryDlUtil.compressRange(selected.toList()))
            isProgrammaticChange = false
        }
    }

    /** The next page of files once the grid is scrolled to its end. */
    private fun loadMore() {
        if (!truncated || loading || !canLoadMore) return
        loading = true
        progress.isVisible = true
        lifecycleScope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching { GalleryDlUtil(requireContext()).getFiles(url, files.size + 1) }.getOrNull()
            }
            loading = false
            progress.isVisible = false
            if (next == null) {
                canLoadMore = false
                return@launch
            }
            // with everything picked the new page joins the selection, as an empty range would download it anyway
            val everything = selected.size == files.size
            files = files + next.files
            truncated = next.truncated
            if (everything) selected.addAll(next.files.map { it.num })
            adapter.submit(files, truncated, selected)
            updateState(fromRangeInput = false)
        }
    }

    companion object {
        private const val COLUMNS = 4
    }
}
