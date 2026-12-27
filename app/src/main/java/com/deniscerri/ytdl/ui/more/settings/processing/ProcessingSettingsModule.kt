package com.deniscerri.ytdl.ui.more.settings.processing

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import com.afollestad.materialdialogs.utils.MDUtil.getStringArray
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.LyricsProvider
import com.deniscerri.ytdl.ui.adapter.LyricsProviderOrderAdapter
import com.deniscerri.ytdl.util.extractors.lyrics.LyricsUtil
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.deniscerri.ytdl.ui.more.settings.SettingModule
import com.deniscerri.ytdl.ui.more.settings.SettingHost
import com.deniscerri.ytdl.util.Subtitles
import com.deniscerri.ytdl.util.UiUtil
import kotlinx.coroutines.launch
import kotlin.collections.indexOf

object ProcessingSettingsModule : SettingModule {
    override fun bindLogic(
        pref: Preference,
        host: SettingHost
    ) {
        val context = pref.context
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        when(pref.key) {
            "use_sponsorblock" -> {
                pref.setOnPreferenceChangeListener { _, newValue ->
                    host.findPref("sponsorblock_filters")?.isEnabled = newValue as Boolean
                    host.findPref("sponsorblock_url")?.isEnabled = newValue as Boolean
                    host.refreshUI()
                    true
                }
            }
            "lyrics_providers" -> {
                fun summary(order: List<LyricsProvider.Entry>) = order.filter { it.enabled }.joinToString(", ") { it.provider.label }
                pref.summary = summary(LyricsUtil(context).orderEntries)
                pref.setOnPreferenceClickListener {
                    val view = host.getHostContext().layoutInflater.inflate(R.layout.simple_options_recycler, null)
                    val adapter = LyricsProviderOrderAdapter(LyricsUtil(context).orderEntries.toMutableList())
                    view.findViewById<RecyclerView>(R.id.options_recycler).apply {
                        layoutManager = LinearLayoutManager(context)
                        this.adapter = adapter
                        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
                            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                                adapter.move(from.absoluteAdapterPosition, to.absoluteAdapterPosition)
                                return true
                            }

                            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
                        }).attachToRecyclerView(this)
                    }

                    MaterialAlertDialogBuilder(host.getHostContext())
                        .setTitle(R.string.lyrics_providers)
                        .setMessage(R.string.lyrics_providers_summary)
                        .setView(view)
                        .setPositiveButton(R.string.ok) { _, _ ->
                            prefs.edit { putString(LyricsUtil.ORDER_KEY, LyricsProvider.orderString(adapter.items)) }
                            pref.summary = summary(adapter.items)
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                    true
                }
            }
            "sponsorblock_filters" -> {
                pref.isEnabled = prefs.getBoolean("use_sponsorblock", false)
            }
            "sponsorblock_url" -> {
                pref.isEnabled = prefs.getBoolean("use_sponsorblock", false)
            }
            "format_id" -> {
                (pref as EditTextPreference).apply {
                    title = "${context.getString(R.string.preferred_format_id)} [${context.getString(R.string.video)}]"
                    dialogTitle = "${context.getString(R.string.preferred_format_id)} [${context.getString(R.string.video)}]"

                    val s = context.getString(R.string.preferred_format_id_summary)
                    summary = if (text.isNullOrBlank()) {
                        s
                    }else {
                        "${s}\n[${text}]"
                    }
                    setOnPreferenceChangeListener { _, newValue ->
                        summary = if ((newValue as String?).isNullOrBlank()) {
                            s
                        }else {
                            "${s}\n[${newValue}]"
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "format_id_audio" -> {
                (pref as EditTextPreference).apply {
                    title = "${context.getString(R.string.preferred_format_id)} [${context.getString(R.string.audio)}]"
                    dialogTitle = "${context.getString(R.string.preferred_format_id)} [${context.getString(R.string.audio)}]"

                    val s = context.getString(R.string.preferred_format_id_summary)
                    summary = if (text.isNullOrBlank()) {
                        s
                    }else {
                        "${s}\n[${text}]"
                    }
                    setOnPreferenceChangeListener { _, newValue ->
                        summary = if ((newValue as String?).isNullOrBlank()) {
                            s
                        }else {
                            "${s}\n[${newValue}]"
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "subs_lang" -> {
                pref.apply {
                    summary = prefs.getString("subs_lang", ".*-orig")!!
                    setOnPreferenceClickListener {
                        UiUtil.showSubtitleLanguagesDialog(host.getHostContext(), listOf(), prefs.getString("subs_lang", ".*-orig")!!){
                            prefs.edit(commit = true) {
                                putString(pref.key, it)
                            }
                            summary = it
                            host.refreshUI()
                        }
                        true
                    }
                }
            }
            // YTindir: the subtitle languages by name, the phone's language when none were chosen
            "subtitle_langs" -> {
                pref.apply {
                    summary = Subtitles.languageNames(context, Subtitles.languages(prefs))
                    setOnPreferenceClickListener {
                        UiUtil.showSubtitleLanguagesDialog(host.getHostContext(), listOf(), Subtitles.languages(prefs)){
                            prefs.edit(commit = true) {
                                putString(pref.key, it.trim())
                            }
                            summary = Subtitles.languageNames(context, Subtitles.languages(prefs))
                            host.refreshUI()
                        }
                        true
                    }
                }
            }
            "audio_bitrate" -> {
                pref.apply {
                    var currentValue = prefs.getString("audio_bitrate", "")!!
                    val entries = context.resources.getStringArray(R.array.audio_bitrate)
                    val entryValues = context.resources.getStringArray(R.array.audio_bitrate_values)

                    summary = if (currentValue.isNotBlank()) {
                        (entries.getOrNull(entryValues.indexOf(currentValue)) ?: currentValue)
                    }else {
                        context.getString(R.string.defaultValue)
                    }

                    setOnPreferenceClickListener {
                        currentValue = prefs.getString("audio_bitrate", "")!!
                        UiUtil.showAudioBitrateDialog(host.getHostContext(), currentValue) {
                            prefs.edit(commit = true) {
                                putString("audio_bitrate", it)
                            }

                            summary = if (it.isNotBlank()) {
                                (entries.getOrNull(entryValues.indexOf(it)) ?: it)
                            }else {
                                context.getString(R.string.defaultValue)
                            }
                            host.refreshUI()
                        }
                        true
                    }
                }
            }
            "embed_thumbnail" -> {
                pref.setOnPreferenceChangeListener { _, newValue ->
                    host.findPref("crop_thumbnail")?.isEnabled = newValue as Boolean
                    host.refreshUI()
                    true
                }
            }
            "crop_thumbnail" -> {
                pref.isEnabled = prefs.getBoolean("embed_thumbnail", true)
            }
            "audio_codec" -> {
                updateCompatibleVideoConfig(host, prefs)
            }
            "video_codec" -> {
                updateCompatibleVideoConfig(host, prefs)
            }
            "video_format" -> {
                updateCompatibleVideoConfig(host, prefs)
            }
            "recode_video" -> {
                pref.setOnPreferenceChangeListener { _, newValue ->
                    recodeVideoClicked(context, host, prefs, newValue as Boolean)
                    true
                }
            }
            // YTindir: "Compatible video" and "Convert social videos to H.264" in one choice; the two
            // switches stay as they were stored (downloads and the card read them)
            "h264_conversion" -> {
                val list = pref as ListPreference
                // the chosen option, and under it what the setting is for
                fun summaryOf(choice: String): String {
                    val entry = list.entries[list.findIndexOfValue(choice).coerceAtLeast(0)].toString()
                    return "$entry\n${context.getString(R.string.h264_conversion_summary)}"
                }
                list.value = when {
                    prefs.getBoolean("compatible_video", false) -> "all"
                    prefs.getBoolean("social_h264", false) -> "social"
                    else -> "off"
                }
                list.summary = summaryOf(list.value)
                pref.setOnPreferenceChangeListener { _, newValue ->
                    val choice = newValue as String
                    val wasAll = prefs.getBoolean("compatible_video", false)
                    prefs.edit(commit = true) {
                        putBoolean("social_h264", choice == "social")
                        putBoolean("compatible_video", choice == "all")
                    }
                    // the codec and container settings follow "all", as the old switch did
                    if ((choice == "all") != wasAll) compatibleVideoClicked(context, host, prefs, choice == "all")
                    list.summary = summaryOf(choice)
                    true
                }
            }
            // YTindir: "Compatible audio (AAC)" and "Instagram app quality" in one choice
            "social_audio" -> {
                val list = pref as ListPreference
                fun summaryOf(choice: String): String {
                    val entry = list.entries[list.findIndexOfValue(choice).coerceAtLeast(0)].toString()
                    return if (choice == "app") "$entry\n${context.getString(R.string.social_audio_app_note)}" else entry
                }
                val current = when {
                    !prefs.getBoolean("convert_xhe_aac", true) -> "site"
                    prefs.getBoolean("instagram_app_api", true) -> "app"
                    else -> "aac"
                }
                list.value = current
                list.summary = summaryOf(current)
                list.setOnPreferenceChangeListener { _, newValue ->
                    val choice = newValue as String
                    prefs.edit(commit = true) {
                        putBoolean("convert_xhe_aac", choice != "site")
                        putBoolean("instagram_app_api", choice == "app")
                    }
                    list.summary = summaryOf(choice)
                    true
                }
            }
            "compatible_video" -> {
                pref.setOnPreferenceChangeListener { _, newValue ->
                    compatibleVideoClicked(context, host, prefs, newValue as Boolean)
                    true
                }
            }
        }
    }

    fun updateCompatibleVideoConfig(host: SettingHost, prefs: SharedPreferences) {
        val audioCodecPref = host.findPref("audio_codec")
        val videoCodecPref = host.findPref("video_codec")
        val videoContainerPref = host.findPref("video_format")
        val compatibleVideoPreference = prefs.getBoolean("compatible_video", false)

        audioCodecPref?.isEnabled = !compatibleVideoPreference
        videoCodecPref?.isEnabled = !compatibleVideoPreference
        videoContainerPref?.isEnabled = !compatibleVideoPreference
    }

    fun recodeVideoClicked(context: Context, host: SettingHost, prefs: SharedPreferences, isChecked: Boolean) {
        val compatibleVideoPreference = prefs.getBoolean("compatible_video", false)
        if (compatibleVideoPreference && isChecked) {
            prefs.edit(commit = true) {
                putBoolean("recode_video", isChecked)
                putBoolean("compatible_video", false)
            }
            compatibleVideoClicked(context, host, prefs, !compatibleVideoPreference)
        } else {
            host.refreshUI()
        }
    }

    fun compatibleVideoClicked(context: Context, host: SettingHost, prefs: SharedPreferences, isChecked: Boolean) {
        if (isChecked) {
            val recodeVideoPreference = prefs.getBoolean("recode_video", false)
            if (recodeVideoPreference) {
                prefs.edit(commit = true) {
                    putBoolean("compatible_video", isChecked)
                    putBoolean("recode_video", false)
                }
                recodeVideoClicked(context, host, prefs, !recodeVideoPreference)
            }

            val audioCodecPref = host.findPref("audio_codec") as? ListPreference
            val videoCodecPref = host.findPref("video_codec") as? ListPreference
            val videoContainerPref = host.findPref("video_format") as? ListPreference

            prefs.edit(commit = true) {
                putString("audio_codec_tmp", audioCodecPref?.value ?: "")
                putString("video_codec_tmp", videoCodecPref?.value ?: "")
                putString("video_format_tmp", videoContainerPref?.value ?: "")
            }

            val audioCodecs = context.getStringArray(R.array.audio_codec)
            val audioCodecValues = context.getStringArray(R.array.audio_codec_values)
            val videoCodecs = context.getStringArray(R.array.video_codec)
            val videoCodecValues = context.getStringArray(R.array.video_codec_values)

            val newAudioCodec = "M4A"
            val newVideoCodec = "AVC (H264)"

            prefs.edit(commit = true) {
                putString("audio_codec", audioCodecValues[audioCodecs.indexOf(newAudioCodec)])
                putString("video_codec", videoCodecValues[videoCodecs.indexOf(newVideoCodec)])
                putString("video_format", "")
            }
            host.refreshUI()
            host.requestRecreateActivity()
        } else {
            prefs.edit(commit = true) {
                putString("audio_codec", prefs.getString("audio_codec_tmp", ""))
                putString("video_codec", prefs.getString("video_codec_tmp", ""))
                putString("video_format", prefs.getString("video_format_tmp", ""))
            }
            host.refreshUI()
            host.requestRecreateActivity()
        }
    }
}