package com.deniscerri.ytdl.ui.downloadcard

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.GalleryFile
import com.deniscerri.ytdl.ui.adapter.GalleryFilesAdapter
import com.deniscerri.ytdl.ui.adapter.GalleryPreviewAdapter
import com.squareup.picasso.Callback
import com.squareup.picasso.MemoryPolicy
import com.squareup.picasso.Picasso

/** A gallery's images in full screen: swipe between them, pinch or double tap to zoom, and pick them with the check circle. */
class GalleryViewerDialog(
    private val files: List<GalleryFile> = listOf(),
    selected: Set<Int> = setOf(),
    private val cover: String = "",
    private val start: Int = 0,
    private val onToggle: (num: Int, selected: Boolean) -> Unit = { _, _ -> }
) : DialogFragment(R.layout.gallery_viewer) {
    private val selected = selected.toMutableSet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, 0)
        // recreated by the system without its arguments: nothing to show
        if (files.isEmpty()) dismiss()
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            WindowCompat.setDecorFitsSystemWindows(this, false)
            WindowCompat.getInsetsController(this, decorView).isAppearanceLightStatusBars = false
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (files.isEmpty()) return
        ViewCompat.setOnApplyWindowInsetsListener(view.findViewById(R.id.gallery_viewer_bar)) { bar, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            bar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
            insets
        }
        view.findViewById<View>(R.id.gallery_viewer_close).setOnClickListener { dismiss() }

        val position = view.findViewById<TextView>(R.id.gallery_viewer_position)
        val checkArea = view.findViewById<View>(R.id.gallery_viewer_check_area)
        val check = view.findViewById<ImageView>(R.id.gallery_viewer_check)
        val pager = view.findViewById<ViewPager2>(R.id.gallery_viewer_pager)
        fun showPage() {
            val num = files[pager.currentItem].num
            position.text = getString(R.string.gallery_position, pager.currentItem + 1, files.size)
            GalleryFilesAdapter.showCheck(check, num in selected)
            checkArea.isSelected = num in selected
            checkArea.contentDescription = num.toString()
        }
        position.isVisible = files.size > 1
        checkArea.isVisible = files.size > 1
        checkArea.setOnClickListener {
            val num = files[pager.currentItem].num
            if (!selected.remove(num)) selected.add(num)
            onToggle(num, num in selected)
            showPage()
        }
        pager.adapter = PageAdapter()
        pager.setCurrentItem(start, false)
        showPage()
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = showPage()
        })
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageViewHolder>() {
        override fun getItemCount() = files.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            PageViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.gallery_viewer_page, parent, false))

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
            val f = files[position]
            val preview = GalleryPreviewAdapter.previewUrl(f, cover)
            GalleryPreviewAdapter.showType(holder.type, f, cover)
            holder.progress.isVisible = preview != null
            if (preview == null) return
            // sharp enough to zoom in, while an 8K original would take over 100 MB
            Picasso.get().load(preview).resize(MAX_SIZE, MAX_SIZE).centerInside().onlyScaleDown().memoryPolicy(MemoryPolicy.NO_STORE)
                .into(holder.image, object : Callback {
                    override fun onSuccess() { holder.progress.isVisible = false }
                    override fun onError(e: Exception?) {
                        holder.progress.isVisible = false
                        holder.type.isVisible = true
                    }
                })
        }

        override fun onViewRecycled(holder: PageViewHolder) {
            Picasso.get().cancelRequest(holder.image)
            holder.image.setImageDrawable(null)
        }
    }

    private class PageViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.gallery_viewer_image)
        val type: ImageView = view.findViewById(R.id.gallery_preview_type)
        val progress: View = view.findViewById(R.id.gallery_viewer_progress)
    }

    companion object {
        private const val MAX_SIZE = 2560
    }
}
