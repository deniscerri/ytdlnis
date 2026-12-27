package com.deniscerri.ytdl.ui

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.Chronometer
import android.widget.LinearLayout
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.deniscerri.ytdl.R

class SearchStatusView(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val line by lazy { findViewById<TextView>(R.id.search_status_line) }
    private val previous by lazy { findViewById<TextView>(R.id.search_status_previous) }
    private val time by lazy { findViewById<Chronometer>(R.id.search_status_time) }
    private val loading = context.getString(R.string.loading)
    private var sheetContent: View? = null

    fun setOnStopListener(onStop: () -> Unit) {
        findViewById<View>(R.id.search_status_stop).setOnClickListener { onStop() }
    }

    fun setStatus(status: String?) {
        previous.text = if (status == null || line.text == loading) "" else line.text
        previous.isVisible = previous.text.isNotEmpty()
        line.text = status ?: loading
    }

    /** Pins this over a bottom sheet, not inside it: a half expanded sheet has its own bottom off screen. */
    fun pinOverSheet(content: View) {
        sheetContent = content
        val sheet = content.parent as View
        (sheet.parent as CoordinatorLayout).addView(this, CoordinatorLayout.LayoutParams(
            CoordinatorLayout.LayoutParams.MATCH_PARENT, CoordinatorLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL })
        // keeps taps from reaching the sheet behind
        isClickable = true

        val bottomPadding = paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            updatePadding(bottom = bottomPadding + insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            insets
        }
        // the sheet is narrower than the screen on tablets and in landscape
        sheet.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            elevation = sheet.elevation
            if (layoutParams.width != sheet.width) post { updateLayoutParams { width = sheet.width } }
        }
    }

    fun show(show: Boolean) {
        if (show == isVisible) return
        isVisible = show
        sheetContent?.let { content ->
            if (show) doOnLayout { content.post { if (isVisible) content.updatePadding(bottom = height) } }
            else content.updatePadding(bottom = 0)
        }
        if (show) {
            previous.text = ""
            previous.isVisible = false
            time.base = SystemClock.elapsedRealtime()
            time.start()
        } else {
            time.stop()
        }
    }
}
