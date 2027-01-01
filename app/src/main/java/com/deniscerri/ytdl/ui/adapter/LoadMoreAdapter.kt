package com.deniscerri.ytdl.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.deniscerri.ytdl.R

/** A button after the last result that loads the next page. */
class LoadMoreAdapter(private val onClick: () -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var isVisible = false
        set(value) {
            if (field == value) return
            field = value
            if (value) notifyItemInserted(0) else notifyItemRemoved(0)
        }

    override fun getItemCount() = if (isVisible) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.load_more_item, parent, false)
        view.findViewById<View>(R.id.load_more).setOnClickListener { onClick() }
        return object : RecyclerView.ViewHolder(view) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        // set anew as a view made under the card grid loses it when the layout switches to the staggered one
        holder.itemView.layoutParams = StaggeredGridLayoutManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { isFullSpan = true }
    }
}
