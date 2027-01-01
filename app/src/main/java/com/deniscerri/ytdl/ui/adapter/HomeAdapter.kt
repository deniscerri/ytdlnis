package com.deniscerri.ytdl.ui.adapter

import com.squareup.picasso.Callback
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.constraintlayout.widget.ConstraintLayout
import com.squareup.picasso.Picasso
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil.Companion.isSearchPost
import com.deniscerri.ytdl.database.models.parseData
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.deniscerri.ytdl.database.models.GalleryDlData
import android.annotation.SuppressLint
import android.app.Activity
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.paging.PagingDataAdapter
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.util.DragSelectTouchListener
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.Extensions.popup
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator


class HomeAdapter(onItemClickListener: OnItemClickListener, activity: Activity) : PagingDataAdapter<ResultItem, HomeAdapter.ViewHolder>(
    DIFF_CALLBACK
), DragSelectTouchListener.Selectable {
    val checkedItems: MutableSet<Long>
    var inverted: Boolean
    private val onItemClickListener: OnItemClickListener
    private val activity: Activity
    private val sharedPreferences: SharedPreferences

    init {
        checkedItems = mutableSetOf()
        this.inverted = false
        this.onItemClickListener = onItemClickListener
        this.activity = activity
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(activity)
    }

    class ViewHolder(itemView: View, onItemClickListener: OnItemClickListener?) : RecyclerView.ViewHolder(itemView) {
        val cardView: MaterialCardView by lazy { itemView.findViewById(R.id.result_card_view) }
    }

    private fun isTile(position: Int) = (if (position in 0 until itemCount) peek(position) else null)?.isSearchPost() == true

    override fun getItemViewType(position: Int) = if (isTile(position)) TILE else CARD

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val cardView = LayoutInflater.from(parent.context)
                .inflate(if (viewType == TILE) R.layout.result_tile else R.layout.result_card, parent, false)
        return ViewHolder(cardView, onItemClickListener)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(SELECTION) && getItemViewType(position) == TILE) showTileSelection(holder, isItemSelected(position), animate = true)
        else super.onBindViewHolder(holder, position, payloads)
    }

    private fun showTileSelection(holder: ViewHolder, selected: Boolean, animate: Boolean) {
        val check = holder.itemView.findViewById<ImageView>(R.id.result_tile_check)
        GalleryFilesAdapter.showSelection(check, holder.itemView.findViewById(R.id.result_tile_image), selected, animate)
        check.isVisible = selected
    }

    /** Sizes a tile's image to [heightPerWidth], within 2:1 wide and 1:2 tall so a very tall image does not fill the screen. */
    private fun setTileShape(image: ImageView, heightPerWidth: Float) {
        (image.layoutParams as ConstraintLayout.LayoutParams).dimensionRatio = "1:${heightPerWidth.coerceIn(0.5f, 2f)}"
        image.requestLayout()
    }

    private fun bindTile(holder: ViewHolder, item: ResultItem) {
        val image = holder.itemView.findViewById<ImageView>(R.id.result_tile_image)
        val data = item.parseData() as? GalleryDlData
        val first = data?.files?.firstOrNull()
        // the tile takes the image's shape before it loads, when gallery-dl gave its size
        val sized = first != null && first.width > 0 && first.height > 0
        setTileShape(image, if (sized) first!!.height.toFloat() / first.width else 1f)

        val hideThumb = sharedPreferences.getStringSet("hide_thumbnails", emptySet())!!.contains("home")
        image.tag = item.thumb
        if (!hideThumb && item.thumb.isNotEmpty()) {
            // about a column wide, as a search shows many at once
            Picasso.get().load(item.thumb).resize(image.resources.displayMetrics.widthPixels / 2, 0).onlyScaleDown()
                .into(image, object : Callback.EmptyCallback() {
                    override fun onSuccess() {
                        val loaded = image.drawable ?: return
                        if (sized || image.tag != item.thumb) return
                        setTileShape(image, loaded.intrinsicHeight.toFloat() / loaded.intrinsicWidth)
                        GalleryPreviewAdapter.loadedRatios[item.thumb] = loaded.intrinsicWidth.toFloat() / loaded.intrinsicHeight
                    }
                })
        } else image.setImageDrawable(null)

        holder.itemView.findViewById<ImageView>(R.id.result_tile_type).apply {
            isVisible = first != null && first.type != GalleryDlOptions.TYPE_IMAGE
            setImageResource(if (first?.type == GalleryDlOptions.TYPE_VIDEO) R.drawable.ic_video else R.drawable.ic_image)
        }
        holder.itemView.findViewById<TextView>(R.id.result_tile_count).apply {
            val count = data?.files?.size ?: 0
            isVisible = count > 1
            text = count.toString() + if (data?.truncated == true) "+" else ""
        }
        showTileSelection(holder, isItemSelected(holder.bindingAdapterPosition), animate = false)

        // like a card: a tap opens the download card unless items are being selected, a long press selects
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (isItemSelected(pos) || checkedItems.isNotEmpty()) setItemSelected(pos, !isItemSelected(pos))
            else onItemClickListener.onCardDetailsClick(item)
        }
        holder.itemView.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            setItemSelected(pos, !isItemSelected(pos))
            true
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val video = getItem(position) ?: return
        if (getItemViewType(position) == TILE) return bindTile(holder, video)
        // among staggered search posts a card takes the whole width
        (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
        val card = holder.cardView
        card.popup()

        val uiHandler = Handler(Looper.getMainLooper())
        val thumbnail = card.findViewById<ImageView>(R.id.result_image_view)

        // THUMBNAIL ----------------------------------
        val hideThumb = sharedPreferences.getStringSet("hide_thumbnails", emptySet())!!.contains("home")
        uiHandler.post { thumbnail.loadThumbnail(hideThumb, video.thumb) }

        // TITLE  ----------------------------------
        val videoTitle = card.findViewById<TextView>(R.id.result_title)
        var title = video.title.ifBlank { video.url }
        if (title.length > 100) {
            title = title.substring(0, 40) + "..."
        }
        videoTitle.text = title

        // Bottom Info ----------------------------------
        val author = card.findViewById<TextView>(R.id.author)
        author.text = video.author
        val duration = card.findViewById<TextView>(R.id.duration)
        duration.text = video.duration.takeIf { it != "-1" }.orEmpty()

        // BUTTONS ----------------------------------
        val videoURL = video.url
        val musicBtn = card.findViewById<MaterialButton>(R.id.download_music)
        musicBtn.tag = "$videoURL##audio"
        musicBtn.setTag(R.id.cancelDownload, "false")
        musicBtn.setOnClickListener { onItemClickListener.onButtonClick(video, DownloadType.audio) }
        musicBtn.setOnLongClickListener{ onItemClickListener.onLongButtonClick(video, DownloadType.audio); true}
        val videoBtn = card.findViewById<MaterialButton>(R.id.download_video)
        videoBtn.tag = "$videoURL##video"
        videoBtn.setTag(R.id.cancelDownload, "false")
        // the main button downloads the engine's main type; a gallery has no audio to offer next to it
        val mainType = video.engine.defaultType
        musicBtn.isVisible = DownloadType.audio in video.engine.downloadTypes
        videoBtn.setIconResource(mainType.icon)
        videoBtn.contentDescription = activity.getString(mainType.label)
        videoBtn.setOnClickListener { onItemClickListener.onButtonClick(video, mainType) }
        videoBtn.setOnLongClickListener{ onItemClickListener.onLongButtonClick(video, mainType); true}


        // PROGRESS BAR ----------------------------------------------------
        val progressBar = card.findViewById<LinearProgressIndicator>(R.id.download_progress)
        progressBar.tag = "$videoURL##progress"
        progressBar.progress = 0
        progressBar.isIndeterminate = true
        progressBar.visibility = View.GONE

//        if (video.isDownloading()){
//            progressBar.setVisibility(View.VISIBLE);
//        }else {
//            progressBar.setProgress(0);
//            progressBar.setIndeterminate(true);
//            progressBar.setVisibility(View.GONE);
//        }
//
//        if (video.isDownloadingAudio()) {
//            musicBtn.setIcon(ContextCompat.getDrawable(activity, R.drawable.ic_cancel));
//            musicBtn.setTag(R.id.cancelDownload, "true");
//        }else{
//            if(video.isAudioDownloaded() == 1){
//                musicBtn.setIcon(ContextCompat.getDrawable(activity, R.drawable.ic_music_downloaded));
//            }else{
//                musicBtn.setIcon(ContextCompat.getDrawable(activity, R.drawable.ic_music));
//            }
//        }
//
//        if (video.isDownloadingVideo()){
//            videoBtn.setIcon(ContextCompat.getDrawable(activity, R.drawable.ic_cancel));
//            videoBtn.setTag(R.id.cancelDownload, "true");
//        }else{
//            if(video.isVideoDownloaded() == 1){
//                videoBtn.setIcon(ContextCompat.getDrawable(activity, R.drawable.ic_video_downloaded));
//            }else{
//                videoBtn.setIcon(ContextCompat.getDrawable(activity, R.drawable.ic_video));
//            }
//        }
        if ((checkedItems.contains(video.id) && !inverted) || (!checkedItems.contains(video.id) && inverted)) {
            card.isChecked = true
            card.strokeWidth = 5
        } else {
            card.isChecked = false
            card.strokeWidth = 0
        }

        card.tag = "$videoURL##card"
        card.setOnLongClickListener {
            checkCard(card, video.id, video)
            true
        }
        card.setOnClickListener {
            if (card.isChecked || checkedItems.isNotEmpty()) {
                checkCard(card, video.id, video)
            }else{
                onItemClickListener.onCardDetailsClick(video)
            }
        }
    }

    private fun checkCard(card: MaterialCardView, itemID: Long, item: ResultItem) {
        if (card.isChecked) {
            card.strokeWidth = 0
            if (inverted) checkedItems.add(itemID)
            else checkedItems.remove(itemID)
        } else {
            card.strokeWidth = 5
            if (inverted) checkedItems.remove(itemID)
            else checkedItems.add(itemID)
        }
        card.isChecked = !card.isChecked
        onItemClickListener.onCardClick(item, card.isChecked)
    }

    override fun isItemSelected(position: Int): Boolean {
        val item = (if (position in 0 until itemCount) peek(position) else null) ?: return false
        return checkedItems.contains(item.id) != inverted
    }

    override fun setItemSelected(position: Int, selected: Boolean) {
        val item = (if (position in 0 until itemCount) peek(position) else null) ?: return
        if (isItemSelected(position) == selected) return
        if (selected != inverted) checkedItems.add(item.id) else checkedItems.remove(item.id)
        // the payload skips the change animation so cards don't flash while dragging
        notifyItemChanged(position, SELECTION)
        onItemClickListener.onCardClick(item, selected)
    }

    interface OnItemClickListener {
        fun onButtonClick(item: ResultItem, type: DownloadType?)
        fun onLongButtonClick(item: ResultItem, type: DownloadType?)
        fun onCardClick(item: ResultItem, isChecked: Boolean)
        fun onCardDetailsClick(item: ResultItem)
    }

    fun checkAll(){
        checkedItems.clear()
        inverted = true
        notifyDataSetChanged()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun checkMultipleItems(list: List<Long>){
        checkedItems.clear()
        inverted = false
        checkedItems.addAll(list)
        notifyDataSetChanged()
    }

    fun invertSelected(){
        inverted = !inverted
        notifyDataSetChanged()
    }

    fun getSelectedObjectsCount(totalSize: Int) : Int{
        return if (inverted){
            totalSize - checkedItems.size
        }else{
            checkedItems.size
        }
    }

    fun clearCheckedItems(){
        inverted = false
        checkedItems.clear()
        notifyDataSetChanged()
    }

    companion object {
        /** Columns of search post tiles per column of cards. */
        const val TILES_PER_CARD = 2
        private const val CARD = 0
        private const val TILE = 1
        private const val SELECTION = "selection"

        private val DIFF_CALLBACK: DiffUtil.ItemCallback<ResultItem> = object : DiffUtil.ItemCallback<ResultItem>() {
            override fun areItemsTheSame(oldItem: ResultItem, newItem: ResultItem): Boolean {
                val ranged = arrayListOf(oldItem.id, newItem.id)
                return ranged[0] == ranged[1]
            }

            override fun areContentsTheSame(oldItem: ResultItem, newItem: ResultItem): Boolean {
                return oldItem.url == newItem.url && oldItem.title == newItem.title && oldItem.author == newItem.author
            }
        }
    }
}