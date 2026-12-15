package com.deniscerri.ytdl.ui.adapter

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.deniscerri.ytdl.database.models.GalleryFile
import com.deniscerri.ytdl.util.DragSelectTouchListener
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.squareup.picasso.Picasso

/**
 * Tiles of a gallery's files. Every tile shows a check circle and selected ones shrink inside their card, like photo pickers.
 * With [previewTiles] the grid stops at that many tiles and the last one becomes "+N", which calls [onMore].
 */
class GalleryFilesAdapter(
    private val onToggle: (num: Int, selected: Boolean) -> Unit,
    private val previewTiles: Int? = null,
    private val onMore: () -> Unit = {}
) : RecyclerView.Adapter<GalleryFilesAdapter.ViewHolder>(), DragSelectTouchListener.Selectable {
    private var files: List<GalleryFile> = listOf()
    private var truncated = false
    private var selected: Set<Int> = setOf()

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val card: MaterialCardView = view.findViewById(R.id.gallery_item_card)
        val image: ImageView = view.findViewById(R.id.gallery_item_image)
        val check: ImageView = view.findViewById(R.id.gallery_item_check)
        val type: ImageView = view.findViewById(R.id.gallery_item_type)
        val num: TextView = view.findViewById(R.id.gallery_item_num)
        val more: TextView = view.findViewById(R.id.gallery_item_more)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(files: List<GalleryFile>, truncated: Boolean, selected: Set<Int>) {
        this.files = files
        this.truncated = truncated
        this.selected = selected.toSet()
        notifyDataSetChanged()
    }

    /** Rebinds only the tiles whose state changed, so a selection animates instead of reloading every image. */
    fun setSelected(selected: Set<Int>) {
        val changed = (this.selected - selected) + (selected - this.selected)
        this.selected = selected.toSet()
        files.forEachIndexed { i, f -> if (f.num in changed && i < itemCount) notifyItemChanged(i, SELECTION) }
    }

    private val collapsed get() = previewTiles != null && (files.size > previewTiles || truncated)

    override fun getItemCount() = if (collapsed) previewTiles!! else files.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.gallery_grid_item, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(SELECTION)) showSelection(holder.check, holder.image, files[position].num in selected, animate = true)
        else onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val f = files[position]
        val moreTile = collapsed && position == previewTiles!! - 1
        holder.num.text = f.num.toString()
        holder.num.isVisible = !moreTile
        holder.check.isVisible = !moreTile
        holder.type.isVisible = !moreTile && f.type != GalleryDlOptions.TYPE_IMAGE
        holder.type.setImageResource(if (f.type == GalleryDlOptions.TYPE_VIDEO) R.drawable.ic_video else R.drawable.ic_image)
        holder.more.isVisible = moreTile
        if (moreTile) {
            val rest = files.size - (previewTiles!! - 1)
            holder.more.text = holder.itemView.context.getString(R.string.gallery_more, rest) + if (truncated) "+" else ""
        }
        showSelection(holder.check, holder.image, f.num in selected && !moreTile, animate = false)
        // video urls are not images; some sites also refuse hotlinked previews, so a blank tile is expected there
        if (f.type == GalleryDlOptions.TYPE_IMAGE) Picasso.get().load(f.url).fit().centerCrop().into(holder.image)
        else holder.image.setImageDrawable(null)
        holder.card.setOnClickListener {
            if (moreTile) onMore() else onToggle(f.num, f.num !in selected)
        }
    }

    override fun isItemSelected(position: Int) = files.getOrNull(position)?.num in selected

    override fun setItemSelected(position: Int, selected: Boolean) {
        files.getOrNull(position)?.let { onToggle(it.num, selected) }
    }

    companion object {
        /** The check circle of a picked or unpicked image, which shrinks inside its tile when picked. Also used by the home search grid. */
        fun showSelection(check: ImageView, image: View, isSelected: Boolean, animate: Boolean) {
            check.setImageResource(if (isSelected) R.drawable.ic_check_circle else R.drawable.ic_radio_unchecked)
            check.imageTintList = if (isSelected) ColorStateList.valueOf(MaterialColors.getColor(check, R.attr.colorPrimary)) else null
            // a disc behind the circle keeps it readable on any image: white under the filled check, a dim one under the empty ring
            check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isSelected) Color.WHITE else UNSELECTED_DISC)
            }
            val scale = if (isSelected) SELECTED_SCALE else 1f
            if (animate) image.animate().scaleX(scale).scaleY(scale).setDuration(150).start()
            else {
                image.scaleX = scale
                image.scaleY = scale
            }
        }

        private const val SELECTION = "selection"
        private const val SELECTED_SCALE = 0.84f
        private const val UNSELECTED_DISC = 0x40000000
    }
}
