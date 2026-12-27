package com.deniscerri.ytdl.ui.downloadcard

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.DynamicDrawableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StyleSpan
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.viewmodel.FormatViewModel
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.QuickFormats
import com.deniscerri.ytdl.util.SocialMediaUtil
import com.deniscerri.ytdl.util.XheAacConverter
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import androidx.preference.PreferenceManager

/**
 * YTindir: the parts of the glass download card the audio and video tabs share: the quality capsules,
 * the line with the chosen format, the row of round option buttons and the folder line.
 */
object GlassCard {

    /** A capsule of the quality row: "1080p" (with its frame rate, "60") over "412 MB" */
    data class Capsule(
        val label: String,
        val sub: String?,
        val selected: Boolean,
        val fps: String? = null,
        val onClick: () -> Unit
    )

    /**
     * The capsules, in place when the row has the same ones (the row keeps its scroll, nothing flickers),
     * new ones otherwise; the chosen one is scrolled into sight when it is out of it.
     */
    fun renderCapsules(scroll: HorizontalScrollView, row: LinearLayout, capsules: List<Capsule>) {
        val sameRow = row.childCount == capsules.size &&
            capsules.indices.all { row.getChildAt(it).getTag(R.id.capsule_label) == capsules[it].label }
        if (!sameRow) {
            row.removeAllViews()
            val inflater = LayoutInflater.from(row.context)
            capsules.forEach { capsule ->
                val view = inflater.inflate(R.layout.download_quality_capsule, row, false)
                view.setTag(R.id.capsule_label, capsule.label)
                view.clipToOutline = true
                row.addView(view)
            }
        }
        var selectedView: View? = null
        capsules.forEachIndexed { index, capsule ->
            val view = row.getChildAt(index)
            view.findViewById<TextView>(R.id.capsule_label).text = capsule.label
            view.findViewById<TextView>(R.id.capsule_fps).apply {
                text = capsule.fps
                isVisible = !capsule.fps.isNullOrBlank()
            }
            view.findViewById<TextView>(R.id.capsule_size).apply {
                text = capsule.sub
                isVisible = !capsule.sub.isNullOrBlank()
            }
            view.isSelected = capsule.selected
            view.contentDescription = listOfNotNull(
                capsule.label, capsule.fps?.let { "$it fps" }, capsule.sub
            ).joinToString(", ")
            view.setOnClickListener { capsule.onClick() }
            if (capsule.selected) selectedView = view
        }
        row.isVisible = capsules.isNotEmpty()
        val chosen = selectedView ?: return
        scroll.doOnLayout {
            val left = row.left + chosen.left
            val visibleStart = scroll.scrollX + scroll.paddingLeft
            val visibleEnd = scroll.scrollX + scroll.width - scroll.paddingRight
            if (left < visibleStart || left + chosen.width > visibleEnd) {
                val target = left + chosen.width / 2 - scroll.width / 2
                scroll.smoothScrollTo(maxOf(0, target), 0)
            }
        }
    }

    /** "4K", "2K", "1080p"... for a video height */
    fun qualityLabel(height: Int): String = when {
        height >= 4320 -> "8K"
        height >= 2160 -> "4K"
        height >= 1440 -> "2K"
        else -> "${height}p"
    }

    /** what a capsule says under a quality whose size is not known: the other name of the quality */
    fun qualityHint(height: Int): String = when {
        height >= 1440 -> "${height}p"
        height >= 1080 -> "FHD"
        height >= 720 -> "HD"
        else -> "SD"
    }

    /** a size as the card shows it ("412 MB"), null when it is not known */
    fun sizeLabel(bytes: Long): String? {
        if (bytes <= 10L) return null
        val readable = FileUtil.convertFileSize(bytes).takeUnless { it == "?" } ?: return null
        // no decimals from 100 up ("265 MB", not "264.6 MB"): shorter on the capsules and the Download button
        val m = Regex("""^(\d+)[.,](\d+)(\s*\S+)$""").find(readable) ?: return readable
        val whole = m.groupValues[1].toLongOrNull() ?: return readable
        if (whole < 100) return readable
        val value = "${m.groupValues[1]}.${m.groupValues[2]}".toDoubleOrNull() ?: return readable
        return "${Math.round(value)}${m.groupValues[3]}"
    }

    /** the frame rate of a real video format ("60"), null when not known */
    fun fpsOf(format: Format): String? = QuickFormats.fps(format)?.takeIf { it > 0 }?.toString()

    /** a codec as people know it: "Opus", "AAC", "MP3"... */
    fun audioCodecName(acodec: String): String? {
        val c = acodec.lowercase()
        return when {
            c.isBlank() || c == "none" -> null
            c.startsWith("opus") -> "Opus"
            c.startsWith("mp4a") || c.startsWith("aac") -> "AAC"
            c.startsWith("mp3") -> "MP3"
            c.startsWith("vorbis") -> "Vorbis"
            c.startsWith("flac") -> "FLAC"
            c.startsWith("ac-3") || c.startsWith("ac3") -> "AC-3"
            c.startsWith("ec-3") || c.startsWith("eac3") -> "E-AC-3"
            else -> acodec.substringBefore(".").uppercase()
        }
    }

    private fun isVideo(format: Format) = format.vcodec.isNotBlank() && format.vcodec != "none"

    /** a placeholder ("best", "1080p" before the formats were read): its codec fields hold settings, not codecs */
    fun isGeneric(format: Format) = format.format_id.contains("ytdlnisgeneric") ||
        format.format_id in listOf("best", "worst", "ba", "wa", "bv", "") || QuickFormats.isQuickAudio(format)

    private fun noteLabel(context: Context, note: String): String? = when (note) {
        "", "Default" -> null
        "best" -> context.getString(R.string.best_quality)
        "worst" -> context.getString(R.string.worst_quality)
        else -> note
    }

    /** "1.2 Mbps" / "160 kbps" from a format's bitrate */
    fun bitrateLabel(format: Format): String? {
        val kbps = QuickFormats.kbps(format) ?: return null
        return if (kbps >= 1000) String.format(java.util.Locale.US, "%.1f\u00A0Mbps", kbps / 1000f) else "$kbps\u00A0kbps"
    }

    /** "48 kHz" from a format's sample rate */
    fun sampleRateLabel(format: Format): String? {
        val hz = format.asr?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val khz = hz / 1000f
        return if (khz % 1f == 0f) "${khz.toInt()}\u00A0kHz" else String.format(java.util.Locale.US, "%.1f\u00A0kHz", khz)
    }

    /**
     * The video tab's line, everything about the chosen format:
     * "1920×1080 · 60 fps · H.264 · 3.1 Mbps · AAC 128 kbps"
     */
    fun videoFormatParts(context: Context, item: DownloadItem, audioFormats: List<Format>): List<List<String>> {
        val format = item.format
        val parts = mutableListOf<String>()
        when {
            QuickFormats.isQuickVideo(format) -> {
                QuickFormats.heightOf(format)?.let { parts.add("${it}p") }
                parts.add(QuickFormats.codecLabel(format))
            }
            isGeneric(format) -> {
                val height = QuickFormats.heightOf(format)
                if (height != null) parts.add("${height}p")
                else noteLabel(context, format.format_note)?.let { parts.add(it) }
            }
            isVideo(format) -> {
                val w = format.width
                val h = format.height
                if (w != null && h != null && w > 0 && h > 0) parts.add("$w×$h")
                else QuickFormats.heightOf(format)?.let { parts.add("${it}p") }
                QuickFormats.fps(format)?.let { parts.add("$it\u00A0fps") }
                (QuickFormats.codecLabel(format).takeIf { it.isNotBlank() }
                    ?: format.format_note.takeIf { com.deniscerri.ytdl.util.SocialMediaUtil.isTikTokOriginal(format.format_id) })?.let { parts.add(it) }
                bitrateLabel(format)?.let { parts.add(it) }
            }
            else -> noteLabel(context, format.format_note)?.let { parts.add(it) }
        }
        // the sound on a line of its own
        val sound = mutableListOf<String>()
        when {
            item.videoPreferences.removeAudio -> sound.add(context.getString(R.string.download_card_no_audio))
            // the app's xHE-AAC (about 140 kbps) goes in as 192 kbps AAC-LC (see XheAacConverter)
            PreferenceManager.getDefaultSharedPreferences(context).getBoolean("convert_xhe_aac", true) &&
                usesInstagramAppAudio(context, item) -> {
                sound.add("AAC")
                sound.add("192 kbps")
                sound.add(context.getString(R.string.quick_instagram_app_audio))
            }
            audioFormats.isNotEmpty() -> {
                val audio = audioFormats.first()
                audioCodecName(audio.acodec)?.let { sound.add(it) }
                bitrateLabel(audio)?.let { sound.add(it) }
                sampleRateLabel(audio)?.let { sound.add(it) }
                if (audioFormats.size > 1) sound.add("+${audioFormats.size - 1}")
            }
            !isGeneric(format) && isVideo(format) -> audioCodecName(format.acodec)?.let {
                sound.add(context.getString(R.string.download_card_audio_codec, it))
            }
        }
        return listOf(parts, sound).filter { it.isNotEmpty() }
    }

    /** the file types a codec is kept in when nothing converts it */
    fun naturalContainers(acodec: String): List<String> {
        val c = acodec.lowercase()
        return when {
            c.startsWith("opus") -> listOf("opus", "webm", "ogg")
            c.startsWith("mp4a") || c.startsWith("aac") -> listOf("m4a", "aac", "mp4")
            c.startsWith("mp3") -> listOf("mp3")
            c.startsWith("flac") -> listOf("flac")
            else -> listOf()
        }
    }

    /**
     * YTindir: the bitrate ("192k") an Instagram audio download gets when it is made from the app's
     * audio (an Instagram login in the cookies, the "App quality" setting; see DownloadWorker), else null
     */
    fun instagramAppAudioBitrate(context: Context, item: DownloadItem): String? {
        if (!usesInstagramAppAudio(context, item)) return null
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val chosen = item.audioPreferences.bitrate.takeIf { it.matches(Regex("""\d{2,3}k""")) }
            ?: prefs.getString("audio_bitrate", "")!!.takeIf { it.matches(Regex("""\d{2,3}k""")) }
            ?: "192k"
        return "${chosen.removeSuffix("k").toInt().coerceIn(64, 320)}k"
    }

    /** YTindir: whether an Instagram download gets the app's audio in place of the website's (see DownloadWorker) */
    fun usesInstagramAppAudio(context: Context, item: DownloadItem): Boolean {
        if (item.downloadSections.isNotBlank()) return false
        if (SocialMediaUtil.siteOf(item.url) != SocialMediaUtil.Site.INSTAGRAM) return false
        return YTDLPUtil.canUseInstagramAppAudio(context, item.url)
    }

    /** the item's file type ("mp3"), null for the default one */
    fun chosenContainer(context: Context, item: DownloadItem): String? = item.container.lowercase()
        .takeUnless { it.isBlank() || it == "default" || it == context.getString(R.string.defaultValue).lowercase() }

    /**
     * The audio tab's line: the stream and what the file becomes:
     * "Opus · 160 kbps · 48 kHz" or "Opus · 160 kbps · 48 kHz → MP3 192k"
     */
    fun audioFormatParts(context: Context, item: DownloadItem): List<String> {
        val format = item.format
        val parts = mutableListOf<String>()
        val bitrate = item.audioPreferences.bitrate.takeIf { it.isNotBlank() }
        val container = chosenContainer(context, item)
        // an Instagram post's audio made from the app's audio: "Instagram app audio · AAC 192k"
        instagramAppAudioBitrate(context, item)?.let { k ->
            val target = when {
                format.format_id == QuickFormats.AUDIO_MP3 -> "mp3"
                container == null -> "m4a"
                else -> container
            }
            if (target in XheAacConverter.audioDownloadExtensions) {
                val label = when (target) {
                    "mp3" -> "MP3 $k"
                    // the app's xHE-AAC (about 140 kbps) becomes AAC-LC at the audio bitrate
                    "m4a", "aac" -> "AAC $k"
                    else -> target.uppercase()
                }
                return listOf(context.getString(R.string.quick_instagram_app_audio), label)
            }
        }
        when {
            format.format_id == QuickFormats.AUDIO_MP3 -> {
                parts.add(QuickFormats.MP3_SOURCE_LABEL)
                parts.add(bitrate ?: "${QuickFormats.MP3_KBPS} kbps")
                return parts
            }
            QuickFormats.isQuickAudio(format) -> audioCodecName(format.acodec)?.let { parts.add(it) }
            isGeneric(format) -> noteLabel(context, format.format_note)?.let { parts.add(it) }
            else -> {
                audioCodecName(format.acodec)?.let { parts.add(it) }
                bitrateLabel(format)?.let { parts.add(it) }
                sampleRateLabel(format)?.let { parts.add(it) }
            }
        }
        val converted = container != null && container !in naturalContainers(format.acodec)
        if (converted) {
            val target = container.uppercase() + (bitrate?.let { " $it" } ?: "")
            if (parts.isEmpty()) parts.add(target) else parts[parts.size - 1] = parts.last() + " → " + target
        } else if (bitrate != null) {
            parts.add(bitrate)
        }
        return parts.distinctBy { it.lowercase() }
    }

    /** the parts, then "All formats ›" in the text's own colour, bold */
    fun formatLine(context: Context, parts: List<String>): CharSequence = formatLines(context, listOf(parts))

    /** a line for each list of parts (the picture, the sound), then "All formats ›" */
    fun formatLines(context: Context, lines: List<List<String>>): CharSequence {
        val text = SpannableStringBuilder(lines.filter { it.isNotEmpty() }.joinToString("\n") { it.joinToString(" · ") })
        // "All formats ›" on a line of its own, never broken
        if (text.isNotEmpty()) text.append("\n")
        val start = text.length
        text.append(context.getString(R.string.quick_all_formats).replace(' ', '\u00A0')).append("\u00A0›")
        text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.glass_text)), start, text.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    /** "Download/YTindir" (the pencil next to it says a tap changes it) */
    fun folderLine(downloadPath: String): String {
        val path = FileUtil.formatPath(downloadPath)
        return path.removePrefix("/storage/emulated/0/").removePrefix("/storage/emulated/0").ifBlank { path }
    }

    /**
     * The folder line: the folder with a pencil, and under it, in red, a warning when what downloads
     * ([size]) is bigger than the space left there (it goes when a smaller choice is made)
     */
    fun bindFolderLine(textView: TextView, downloadPath: String, size: Long) {
        val context = textView.context
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val free = if (size > 10L && prefs.getBoolean("check_available_storage", true)) {
            runCatching { java.io.File(FileUtil.formatPath(downloadPath)).freeSpace }.getOrDefault(0L)
        } else 0L
        val text = SpannableStringBuilder(folderLine(downloadPath))
        if (free >= 10L && size > free) {
            text.append("\n")
            val start = text.length
            text.append(context.getString(R.string.download_card_no_space, FileUtil.convertFileSize(free)))
            text.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.ytindir_red)), start, text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        textView.text = text
    }

    /**
     * A round option button of the card: its icon and name, the chip it stands for (hidden with it, faded
     * when the chip is disabled; a tap clicks it) or an action of its own, and when it is on (green)
     */
    class Toggle(
        @DrawableRes val icon: Int,
        @StringRes val label: Int,
        @IdRes val chipId: Int? = null,
        val isOn: () -> Boolean = { false },
        val onClick: (() -> Unit)? = null
    )

    /** the row's buttons, new each time (the row keeps its scroll) */
    fun buildToggles(page: View, row: LinearLayout, toggles: List<Toggle>): List<Pair<View, Toggle>> {
        row.removeAllViews()
        val inflater = LayoutInflater.from(row.context)
        return toggles.map { toggle ->
            val view = inflater.inflate(R.layout.download_toggle, row, false)
            view.findViewById<ImageView>(R.id.toggle_icon).setImageResource(toggle.icon)
            view.findViewById<TextView>(R.id.toggle_label).setText(toggle.label)
            view.contentDescription = row.context.getString(toggle.label)
            view.setOnClickListener {
                val action = toggle.onClick
                if (action != null) action() else toggle.chipId?.let { clickChip(page, it) }
            }
            row.addView(view)
            view to toggle
        }.also { refreshToggles(page, it) }
    }

    /** green for the options that are on; a button goes with its chip when the chip is hidden or disabled */
    fun refreshToggles(page: View, toggles: List<Pair<View, Toggle>>) {
        toggles.forEach { (view, toggle) ->
            val chip = toggle.chipId?.let { page.findViewById<View>(it) }
            view.isVisible = toggle.chipId == null || (chip != null && chip.isVisible)
            val usable = chip == null || (chip.isEnabled && chip.alpha >= 1f)
            view.alpha = if (usable) 1f else 0.4f
            view.isActivated = toggle.isOn() && chip?.isEnabled != false
        }
    }

    /**
     * The card's title with a small pencil after its last word (a tap edits it); a title too long for its
     * lines is cut before the pencil, so the pencil always shows
     */
    fun bindTitle(textView: TextView, text: String) {
        val context = textView.context
        val density = context.resources.displayMetrics.density
        val pencil = ContextCompat.getDrawable(context, R.drawable.ic_edit_small)?.mutate()?.apply {
            val size = (16 * density).toInt()
            setBounds(0, 0, size, size)
            DrawableCompat.setTint(this, ContextCompat.getColor(context, R.color.glass_text_muted))
        }
        fun build(body: String): CharSequence {
            val out = SpannableStringBuilder(body).append("  \uFFFC")
            pencil?.let { out.setSpan(ImageSpan(it, centred()), out.length - 1, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            return out
        }
        textView.text = build(text)
        textView.contentDescription = text
        val parent = textView.parent as? View ?: return
        parent.post {
            val lp = textView.layoutParams as? ViewGroup.MarginLayoutParams
            val width = parent.width - parent.paddingLeft - parent.paddingRight - (lp?.leftMargin ?: 0) -
                (lp?.rightMargin ?: 0) - textView.paddingLeft - textView.paddingRight
            if (width <= 0) return@post
            val maxLines = textView.maxLines.takeIf { it in 1..10 } ?: 2
            fun fits(candidate: CharSequence) = StaticLayout.Builder
                .obtain(candidate, 0, candidate.length, textView.paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(textView.includeFontPadding)
                .build().lineCount <= maxLines
            if (fits(build(text))) return@post
            var low = 0
            var high = text.length
            while (low < high) {
                val mid = (low + high + 1) / 2
                if (fits(build(text.take(mid).trimEnd() + "…"))) low = mid else high = mid - 1
            }
            textView.text = build(text.take(low).trimEnd() + "…")
        }
    }

    private fun centred() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DynamicDrawableSpan.ALIGN_CENTER
        else DynamicDrawableSpan.ALIGN_BASELINE

    /** "channel · site 🔗" under the title: the site opens the link, the link icon copies it */
    fun bindMeta(textView: TextView, author: String, url: String, showLink: Boolean) {
        val context = textView.context
        val isLink = Patterns.WEB_URL.matcher(url).matches()
        val site = if (!isLink) null else runCatching {
            java.net.URI(url).host?.removePrefix("www.")?.removePrefix("m.")
        }.getOrNull()
        // the site and the link icon always stay in sight: a long name gets what they leave of the line
        // (the sheets are as wide as the screen, 640dp at most)
        val density = context.resources.displayMetrics.density
        val iconSize = (18 * density).toInt()
        val margins = (textView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.leftMargin + it.rightMargin } ?: 0
        val line = minOf(context.resources.displayMetrics.widthPixels, (640 * density).toInt()) -
            margins - textView.paddingLeft - textView.paddingRight - 4 * density
        val iconSpace = if (isLink && showLink) textView.paint.measureText("  ") + iconSize else 0f
        val siteName = site?.let { TextUtils.ellipsize(it, textView.paint, line - iconSpace, TextUtils.TruncateAt.MIDDLE).toString() }
        val siteSpace = if (siteName.isNullOrBlank()) 0f else textView.paint.measureText(" · $siteName")
        val meta = SpannableStringBuilder()
        author.trim().takeIf { it.isNotBlank() }?.let {
            meta.append(TextUtils.ellipsize(it, textView.paint, maxOf(0f, line - iconSpace - siteSpace), TextUtils.TruncateAt.END))
        }
        if (!siteName.isNullOrBlank()) {
            if (meta.isNotEmpty()) meta.append(" · ")
            val start = meta.length
            meta.append(siteName)
            meta.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { runCatching { UiUtil.openLinkIntent(context, url) } }
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = ContextCompat.getColor(context, R.color.glass_text)
                    ds.isUnderlineText = false
                }
            }, start, meta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (isLink && showLink) {
            meta.append("  ")
            val start = meta.length
            meta.append("\uFFFC")
            ContextCompat.getDrawable(context, R.drawable.ic_link)?.mutate()?.let { icon ->
                icon.setBounds(0, 0, iconSize, iconSize)
                DrawableCompat.setTint(icon, ContextCompat.getColor(context, R.color.glass_text))
                meta.setSpan(ImageSpan(icon, centred()), start, meta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            meta.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { UiUtil.copyLinkToClipBoard(context, url) }
                override fun updateDrawState(ds: TextPaint) { ds.isUnderlineText = false }
            }, start, meta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        textView.text = meta
        textView.movementMethod = LinkMovementMethod.getInstance()
        textView.highlightColor = Color.TRANSPARENT
    }

    /**
     * The title, author and file name template of [item], edited in a dialog from the card's title: [done]
     * gets the title and author (for every tab), the template is the item's own (audio and video have their own)
     */
    fun editTitleDialog(activity: Activity, item: DownloadItem, done: (title: String, author: String) -> Unit) {
        val editView = activity.layoutInflater.inflate(R.layout.dialog_title_author, null)
        val titleField = editView.findViewById<TextInputLayout>(R.id.edit_title)
        val authorField = editView.findViewById<TextInputLayout>(R.id.edit_author)
        val templateField = editView.findViewById<TextInputLayout>(R.id.edit_template)
        titleField.editText?.setText(item.title)
        authorField.editText?.setText(item.author)
        val hasTemplate = item.type == DownloadType.audio || item.type == DownloadType.video
        templateField.isVisible = hasTemplate
        templateField.editText?.setText(item.customFileNameTemplate)
        templateField.setEndIconOnClickListener {
            val current = templateField.editText?.text?.toString().orEmpty()
            // (the preview of the name needs yt-dlp's view model: without it the dialog crashed)
            val ytdlp = (activity as? androidx.fragment.app.FragmentActivity)?.let {
                androidx.lifecycle.ViewModelProvider(it)[com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel::class.java]
            }
            UiUtil.showFilenameTemplateDialog(activity, current, ytdlpViewModel = ytdlp,
                itemContext = item.takeIf { ytdlp != null }) { chosen ->
                templateField.editText?.setText(chosen)
            }
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.download_card_title_author)
            .setView(editView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ ->
                val t = titleField.editText?.text?.toString()?.trim().orEmpty().ifBlank { item.title }
                val a = authorField.editText?.text?.toString()?.trim().orEmpty()
                if (hasTemplate) {
                    templateField.editText?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let {
                        item.customFileNameTemplate = it
                    }
                }
                done(t, a)
            }
            .show()
    }

    /** the file type button next to Download (or OK): the tab's file type, hidden for the other tabs */
    fun bindContainerButton(button: MaterialButton, page: Int, formatViewModel: FormatViewModel, shown: Boolean) {
        val type = when (page) {
            0 -> DownloadType.audio
            1 -> DownloadType.video
            else -> null
        }
        val state = type?.let { formatViewModel.selectedContainers.value[it] }
        button.isVisible = shown && state != null
        if (state != null) {
            button.text = state.label
            button.alpha = if (state.enabled) 1f else 0.45f
        }
    }

    /**
     * A row of the All formats panel: "1080p" over "FHD · 60", "AV1 · 60 fps" over "MP4 · 1920×1080 · 3.1 Mbps ·
     * id 399", the size; an audio stream: "OPUS" over "160K", its note (or codec) over "WEBM · 48 kHz · id 251"
     */
    fun bindFormatRow(row: View, format: Format) {
        val context = row.context
        val video = isVideo(format)
        val generic = isGeneric(format)
        val height = QuickFormats.heightOf(format)
        val quality: String
        val badge: String?
        val title: String
        val detail = mutableListOf<String>()
        var highlight: String? = null
        val container = format.container.takeUnless { it.isBlank() || it.equals("Default", true) }?.uppercase()
        when {
            generic -> {
                quality = height?.let { "${it}p" } ?: noteLabel(context, format.format_note)
                    ?: context.getString(R.string.defaultValue)
                badge = height?.let { QuickFormats.badge(it) }
                title = when {
                    QuickFormats.isQuickAudio(format) || format.format_id == QuickFormats.AUDIO_MP3 ->
                        audioCodecName(format.acodec) ?: format.format_note
                    QuickFormats.isQuickVideo(format) -> QuickFormats.codecLabel(format)
                    height != null -> context.getString(R.string.best_quality)
                    else -> noteLabel(context, format.format_note) ?: ""
                }
                container?.let { detail.add(it) }
            }
            video -> {
                quality = height?.let { qualityLabel(it).let { l -> if (l.endsWith("p")) l else "${it}p" } }
                    ?: format.format_note.ifBlank { format.format_id }
                badge = listOfNotNull(height?.let { QuickFormats.badge(it) }, fpsOf(format)).joinToString(" · ").ifBlank { null }
                val hasAudio = format.acodec.isNotBlank() && format.acodec != "none"
                title = listOfNotNull(
                    // TikTok's original, once its quality is known: its name goes beside it
                    format.format_note.takeIf { height != null && com.deniscerri.ytdl.util.SocialMediaUtil.isTikTokOriginal(format.format_id) },
                    QuickFormats.codecLabel(format).takeIf { it.isNotBlank() },
                    QuickFormats.fps(format)?.let { "$it\u00A0fps" },
                    if (hasAudio) audioCodecName(format.acodec)?.let { "+ $it" } else null
                ).joinToString(" · ").removePrefix("+ ")
                container?.let { detail.add(it) }
                val w = format.width
                val h = format.height
                if (w != null && h != null && w > 0 && h > 0) detail.add("$w×$h")
                bitrateLabel(format)?.let { detail.add(it) }
                format.lang?.takeIf { it.isNotBlank() && hasAudio }?.let { detail.add(it) }
                detail.add("id ${format.format_id}")
            }
            else -> {
                quality = audioCodecName(format.acodec)?.uppercase() ?: container ?: format.format_id
                badge = QuickFormats.kbps(format)?.let { "${it}K" }
                // the codec and bitrate on top, as for the videos; the language (from the note) below, in
                // the text's own colour ("English original", "Italian")
                val note = languageNote(format.format_note)
                title = listOfNotNull(audioCodecName(format.acodec), bitrateLabel(format)).joinToString(" · ")
                    .ifBlank { note }
                container?.let { detail.add(it) }
                sampleRateLabel(format)?.let { detail.add(it) }
                if (note.isNotBlank() && note != title) { detail.add(note); highlight = note }
                else format.lang?.takeIf { it.isNotBlank() }?.let { detail.add(it) }
                detail.add("id ${format.format_id}")
            }
        }
        row.findViewById<TextView>(R.id.row_quality).text = quality
        row.findViewById<TextView>(R.id.row_badge).apply {
            text = badge
            isVisible = !badge.isNullOrBlank()
        }
        row.findViewById<TextView>(R.id.row_title).apply {
            text = title
            isVisible = title.isNotBlank()
        }
        row.findViewById<TextView>(R.id.row_detail).apply {
            val joined = SpannableStringBuilder(detail.joinToString(" · "))
            highlight?.let { h ->
                val at = joined.indexOf(h)
                if (at >= 0) {
                    joined.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.glass_text)), at, at + h.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    joined.setSpan(StyleSpan(Typeface.BOLD), at, at + h.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            text = joined
            isVisible = detail.isNotEmpty()
        }
        row.findViewById<TextView>(R.id.row_size).text = sizeLabel(format.filesize).orEmpty()
        row.contentDescription = listOf(quality, badge, title, detail.joinToString(", "), sizeLabel(format.filesize))
            .filter { !it.isNullOrBlank() }.joinToString(", ")
    }

    /**
     * The language part of an audio format's note ("ENGLISH ORIGINAL (DEFAULT), MEDIUM AUDIO" from yt-dlp):
     * "English Original", without the quality words, "audio" and "(default)"; blank when nothing is left
     */
    fun languageNote(formatNote: String): String {
        val cleaned = QuickFormats.audioNoteLabel(formatNote)
            .replace(Regex("(?i)audio only,?\\s*"), "")
            .replace(Regex("(?i)\\s*\\(default\\)"), "")
            .replace(Regex("(?i),?\\s*\\b(high|medium|low|ultralow)\\b"), "")
            .replace(Regex("(?i)\\baudio\\b"), "")
            .replace(Regex("\\s+"), " ")
            .trim().trim(',').trim()
        if (cleaned.isBlank()) return ""
        // the words as words, a country code ("(US)") as it is
        return cleaned.split(" ").joinToString(" ") { w ->
            if (w.matches(Regex("\\(?[A-Z]{2,3}\\)?,?"))) w
            else w.lowercase().replaceFirstChar { it.titlecase() }
        }
    }

    /**
     * The file types in a menu over the button next to Download, the chosen one checked; [picked] gets the
     * index in [containers] (the first one is the default)
     */
    fun showContainerMenu(anchor: View, containers: List<String>, current: String, picked: (Int) -> Unit) {
        val context = androidx.appcompat.view.ContextThemeWrapper(anchor.context, R.style.ThemeOverlay_YTindir_GlassPopup)
        val default = context.getString(R.string.defaultValue)
        val chosen = current.ifBlank { default }
        val menu = androidx.appcompat.widget.PopupMenu(context, anchor, android.view.Gravity.TOP)
        containers.forEachIndexed { index, name ->
            menu.menu.add(0, index, index, if (name == default) name else name.uppercase()).apply {
                isCheckable = true
                isChecked = name.equals(chosen, ignoreCase = true)
            }
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener { picked(it.itemId); true }
        menu.show()
    }

    /** a round button opens what its chip opens (performClick() doesn't check that the chip is enabled) */
    fun clickChip(page: View, chipId: Int) {
        page.findViewById<View>(chipId)?.takeIf { it.isEnabled }?.performClick()
    }
}
