package com.deniscerri.ytdl.ui.adapter

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.deniscerri.ytdl.database.models.GalleryFile
import com.google.android.material.card.MaterialCardView
import com.squareup.picasso.Callback
import com.squareup.picasso.Picasso

/** The images on top of the download card: a single one fills the width, several form a strip of whole images at the same height. */
class GalleryPreviewAdapter(
    private val onOpen: (position: Int) -> Unit,
    private val onToggle: (num: Int, selected: Boolean) -> Unit
) : RecyclerView.Adapter<GalleryPreviewAdapter.ViewHolder>() {
    private var files: List<GalleryFile> = listOf()
    private var selected: Set<Int> = setOf()
    private var cover = ""
    private var width = 0
    private var maxHeight = 0

    private val single get() = files.size == 1
    // a strip leaves room for the next image to peek in
    private val maxTileWidth get() = if (single) width else width * 80 / 100

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val card = view as MaterialCardView
        val image: ImageView = view.findViewById(R.id.gallery_preview_image)
        val type: ImageView = view.findViewById(R.id.gallery_preview_type)
        val checkArea: View = view.findViewById(R.id.gallery_preview_check_area)
        val check: ImageView = view.findViewById(R.id.gallery_preview_check)
    }

    /** [cover] stands in for a file that is no image, e.g. a video. */
    @SuppressLint("NotifyDataSetChanged")
    fun submit(files: List<GalleryFile>, selected: Set<Int>, cover: String, width: Int, maxHeight: Int) {
        this.files = files
        this.selected = selected.toSet()
        this.cover = cover
        this.width = width
        this.maxHeight = maxHeight
        notifyDataSetChanged()
    }

    fun setSelected(selected: Set<Int>) {
        val changed = (this.selected - selected) + (selected - this.selected)
        this.selected = selected.toSet()
        files.forEachIndexed { i, f -> if (f.num in changed) notifyItemChanged(i, SELECTION) }
    }

    override fun getItemCount() = files.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.gallery_preview_item, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(SELECTION)) showSelection(holder, files[position])
        else onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val f = files[position]
        val density = holder.itemView.resources.displayMetrics.density
        val ratio = f.ratio() ?: loadedRatios[f.url]
        val height = stripHeight(
            files.mapNotNull { it.ratio() }.ifEmpty { listOfNotNull(loadedRatios[files.first().url]) }, maxTileWidth, maxHeight
        )
        val tileWidth = if (single) maxTileWidth
            else (height * (ratio ?: 1f)).toInt().coerceIn((MIN_TILE_DP * density).toInt(), maxTileWidth)
        val gap = if (single) 0 else (GAP_DP * density).toInt()
        holder.itemView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            this.width = tileWidth
            this.height = height
            setMargins(gap, 0, gap, 0)
        }
        // a single image meets the sheet's edges, so only its top is rounded, like the sheet
        val top = (if (single) SHEET_CORNER_DP else TILE_CORNER_DP) * density
        val bottom = if (single) 0f else top
        holder.card.shapeAppearanceModel = holder.card.shapeAppearanceModel.toBuilder()
            .setTopLeftCornerSize(top).setTopRightCornerSize(top)
            .setBottomLeftCornerSize(bottom).setBottomRightCornerSize(bottom).build()

        val preview = previewUrl(f, cover)
        showType(holder.type, f, cover)
        holder.image.setImageDrawable(null)
        if (preview == null) Picasso.get().cancelRequest(holder.image)
        else Picasso.get().load(preview).resize(tileWidth, height).centerInside().onlyScaleDown().into(holder.image, object : Callback {
            override fun onSuccess() {
                val loaded = holder.image.drawable ?: return
                if (ratio != null) return
                loadedRatios[f.url] = loaded.intrinsicWidth.toFloat() / loaded.intrinsicHeight
                // the first image also sets the strip's height; posted, as a cached image loads while its tile is being bound
                holder.itemView.post { if (position == 0) notifyItemRangeChanged(0, itemCount) else notifyItemChanged(position) }
            }
            // some sites refuse previews outside their own pages
            override fun onError(e: Exception?) { holder.type.isVisible = true }
        })

        holder.checkArea.isVisible = !single
        showSelection(holder, f)
        holder.card.contentDescription = f.num.toString()
        holder.checkArea.contentDescription = f.num.toString()
        holder.card.setOnClickListener { onOpen(position) }
        holder.checkArea.setOnClickListener { onToggle(f.num, f.num !in selected) }
    }

    private fun showSelection(holder: ViewHolder, f: GalleryFile) {
        val isSelected = f.num in selected
        GalleryFilesAdapter.showCheck(holder.check, isSelected)
        holder.checkArea.isSelected = isSelected
        holder.image.alpha = if (isSelected) 1f else UNSELECTED_ALPHA
    }

    companion object {
        /** Width / height of loaded images whose site doesn't give their size, so a card opened from the home grid has its shape at once. */
        val loadedRatios = mutableMapOf<String, Float>()

        private const val SELECTION = "selection"
        private const val UNSELECTED_ALPHA = 0.4f
        private const val MIN_TILE_DP = 72
        private const val GAP_DP = 3
        private const val TILE_CORNER_DP = 16
        private const val SHEET_CORNER_DP = 28

        /** What to show for a file; null when it has no preview. */
        fun previewUrl(f: GalleryFile, cover: String): String? =
            if (f.type == GalleryDlOptions.TYPE_IMAGE) f.url else cover.ifBlank { null }

        /** Marks a file that is no image or has no preview. Also used by the full screen viewer. */
        fun showType(icon: ImageView, f: GalleryFile, cover: String) {
            icon.isVisible = f.type != GalleryDlOptions.TYPE_IMAGE || previewUrl(f, cover) == null
            icon.setImageResource(if (f.type == GalleryDlOptions.TYPE_VIDEO) R.drawable.ic_video else R.drawable.ic_image)
        }

        private fun GalleryFile.ratio() = if (width > 0 && height > 0) width.toFloat() / height else null

        /** High enough for the tallest image to be [width] wide, up to [maxHeight]. [ratios] are width / height; a square without any. */
        fun stripHeight(ratios: List<Float>, width: Int, maxHeight: Int): Int =
            (width / (ratios.minOrNull() ?: 1f)).toInt().coerceAtMost(maxHeight)
    }
}
