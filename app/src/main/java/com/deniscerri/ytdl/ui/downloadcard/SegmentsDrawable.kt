package com.deniscerri.ytdl.ui.downloadcard

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import com.deniscerri.ytdl.util.extractors.SkipSegments
import com.google.android.material.color.MaterialColors
import kotlin.math.max
import kotlin.math.min

/** Marks segments with their color on a slider's track, set it as the slider's foreground. */
class SegmentsDrawable(
    private val slider: View,
    //Slider and RangeSlider only share a class that isn't public
    private val valueTo: () -> Float,
    private val trackWidth: () -> Int,
    private val trackHeight: () -> Int,
    private val trackCornerSize: () -> Int,
    private val segments: () -> List<Pair<SkipSegments.Segment, Int>>
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val rtl = slider.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val padding = (slider.width - trackWidth()) / 2f
        val top = (slider.height - trackHeight()) / 2f
        val bottom = top + trackHeight()
        //the track goes past its first and last value by its rounded ends
        val cap = trackCornerSize().toFloat()
        val left = padding - cap
        val right = slider.width - padding + cap
        fun x(ms: Long): Float {
            val fraction = ms / valueTo()
            return when {
                fraction <= 0f -> if (rtl) right else left
                //durations are in whole seconds, a segment up to the end can stop just before it
                ms >= valueTo() - 1000 -> if (rtl) left else right
                else -> padding + trackWidth() * if (rtl) 1 - fraction else fraction
            }
        }
        canvas.clipPath(Path().apply { addRoundRect(left, top, right, bottom, cap, cap, Path.Direction.CW) })
        segments().forEach { (segment, color) ->
            val (a, b) = x(segment.start) to x(segment.end)
            paint.color = color
            canvas.drawRect(min(a, b), top, max(a, b), bottom, paint)
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** What gets removed, in the color of its category */
        fun removed(skips: SkipSegments) = skips.byCategory.map { it.segment to color(it.category) }

        /** For the slider's active track, its own color can hide segments of a similar one */
        fun neutralTrack(slider: View) =
            ColorStateList.valueOf(MaterialColors.getColor(slider, com.google.android.material.R.attr.colorOutline))

        //close to SponsorBlock's own colors, but readable on light and dark backgrounds
        fun color(category: String) = when (category) {
            "sponsor" -> 0xFF00B400
            "selfpromo" -> 0xFFD4B000
            "interaction" -> 0xFFCC00FF
            "intro" -> 0xFF00B8C4
            "outro" -> 0xFF3F51F5
            "preview" -> 0xFF008FD6
            "filler" -> 0xFF8A3FFF
            "hook" -> 0xFF6F8FD0
            else -> 0xFFFF9900
        }.toInt()
    }
}
