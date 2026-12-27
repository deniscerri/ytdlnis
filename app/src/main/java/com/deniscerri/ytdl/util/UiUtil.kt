package com.deniscerri.ytdl.util

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.text.method.DigitsKeyListener
import android.text.method.LinkMovementMethod
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.DimenRes
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.FileProvider
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.afollestad.materialdialogs.utils.MDUtil.getStringArray
import com.afollestad.materialdialogs.utils.MDUtil.textChanged
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.packages.PackageBase
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.MetadataTag
import com.deniscerri.ytdl.database.models.CommandTemplate
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.GithubRelease
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.PackageItem
import com.deniscerri.ytdl.database.models.TemplateShortcut
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.viewmodel.CommandTemplateViewModel
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel
import com.deniscerri.ytdl.ui.downloadcard.VideoCutListener
import com.deniscerri.ytdl.ui.downloadcard.crop.VideoCropListener
import com.deniscerri.ytdl.util.Extensions.calculateNextTimeForObserving
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.Extensions.createBadge
import com.deniscerri.ytdl.util.Extensions.displayStatus
import com.deniscerri.ytdl.util.Extensions.enableTextHighlight
import com.deniscerri.ytdl.util.Extensions.getMediaDuration
import com.deniscerri.ytdl.util.Extensions.hasPermission
import com.deniscerri.ytdl.util.Extensions.scheduleSummary
import com.deniscerri.ytdl.util.Extensions.toStringDuration
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.badge.BadgeUtils
import com.google.android.material.badge.ExperimentalBadgeUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale


object UiUtil {
    private const val YTINDR_EXTRA_COMMANDS = false

    @SuppressLint("SetTextI18n")
    //return filesize
    fun populateFormatCard(context: Context, formatCard : MaterialCardView, chosenFormat: Format, audioFormats: List<Format>? = null, showSize: Boolean = true) : Long {
        var formatNote = chosenFormat.format_note
        if (formatNote.isEmpty()) formatNote = context.getString(R.string.defaultValue)
        else if (formatNote == "best") formatNote = context.getString(R.string.best_quality)
        else if (formatNote == "worst") formatNote = context.getString(R.string.worst_quality)

        var container = chosenFormat.container
        if (container == "Default" || container.isBlank()) container = context.getString(R.string.defaultValue)

        formatCard.findViewById<TextView>(R.id.container).text = container.uppercase()
        // YTindir: the quick card's video choices are "2160p" (not "~2160p") with a 4K / 2K / HD badge
        if (QuickFormats.isQuickVideo(chosenFormat)) formatNote = chosenFormat.format_note
        // YTindir: "medium" is the usual audio quality, no label for it (only "high" keeps one)
        val isAudioOnly = chosenFormat.vcodec.isBlank() || chosenFormat.vcodec == "none"
        if (isAudioOnly) formatNote = QuickFormats.audioNoteLabel(formatNote)
        // YTindir: the quick list's MP3 is converted from the link's best audio, at a set bitrate
        val isQuickMp3 = chosenFormat.format_id == QuickFormats.AUDIO_MP3
        formatCard.findViewById<TextView>(R.id.format_note).text = formatNote.uppercase()
        // YTindir: like the quick list: the quality badge (4K, 2K, HD) next to a video, the bitrate next to audio
        val audioKbps = when {
            !isAudioOnly -> null
            isQuickMp3 -> "${QuickFormats.MP3_KBPS} kbps"
            else -> QuickFormats.kbpsLabel(chosenFormat)
        }
        formatCard.findViewById<TextView>(R.id.quality_badge)?.apply {
            val badge = if (isAudioOnly) audioKbps else QuickFormats.badge(QuickFormats.heightOf(chosenFormat))
            text = badge
            isVisible = badge != null
        }

        formatCard.findViewById<TextView>(R.id.audio_formats).apply {
            if (!audioFormats.isNullOrEmpty()){
                text = "id: " + audioFormats.joinToString("+") { it.format_id }
                visibility = View.VISIBLE
            }else if (chosenFormat.vcodec != "none" && chosenFormat.vcodec != "" && chosenFormat.acodec != "none" && chosenFormat.acodec != "") {
                text = chosenFormat.acodec
                visibility = View.VISIBLE
            }else{
                visibility = View.GONE
            }
            setOnClickListener {
                formatCard.callOnClick()
            }
        }

        formatCard.findViewById<TextView>(R.id.format_id).apply {
            // YTindir: placeholder formats (shown before the real formats load) have no real id
            val placeholder = chosenFormat.format_id.contains("ytdlnisgeneric") ||
                QuickFormats.isQuickAudio(chosenFormat) ||
                chosenFormat.format_id in listOf("best", "worst", "ba", "wa", "bv", "")
            visibility = if (placeholder) View.GONE else View.VISIBLE
            text = "id: ${chosenFormat.format_id}"
            setOnClickListener {
                formatCard.callOnClick()
            }
        }
        val codec =
            // YTindir: the quick MP3's chip says what it is made from
            if (isQuickMp3) {
                QuickFormats.MP3_SOURCE_LABEL
            } else if (chosenFormat.encoding != "") {
                chosenFormat.encoding.uppercase()
            }else if (chosenFormat.vcodec != "none" && chosenFormat.vcodec != ""){
                chosenFormat.vcodec.uppercase()
            } else {
                chosenFormat.acodec.uppercase()
            }

        formatCard.findViewById<TextView>(R.id.codec).apply {
            if (codec == "" || codec == "none"){
                visibility = View.GONE
            }else{
                visibility = View.VISIBLE
                text = codec
            }
            setOnClickListener {
                formatCard.callOnClick()
            }
        }


        var filesize = chosenFormat.filesize
        if (!audioFormats.isNullOrEmpty() && filesize > 10L && !QuickFormats.hasOwnSound(chosenFormat)) filesize += audioFormats.sumOf { it.filesize }
        val isApprox = chosenFormat.isFilesizeApprox || audioFormats?.any { it.isFilesizeApprox } == true
        formatCard.findViewById<TextView>(R.id.file_size).apply {
            @Suppress("UNCHECKED_CAST")
            val defaults = (getTag(R.id.file_size) as? Pair<android.content.res.ColorStateList?, android.content.res.ColorStateList>)
                ?: (androidx.core.view.ViewCompat.getBackgroundTintList(this) to textColors).also { setTag(R.id.file_size, it) }
            var approxShown = false
            if (showSize) {
                val readable = FileUtil.convertFileSize(filesize)
                approxShown = isApprox && readable != "?"
                text = if (approxShown) "~ $readable" else readable
            }else{
                text = "?"
            }
            // YTindir: our tone for approximate sizes; recycled cards get their own colors back
            if (approxShown) {
                androidx.core.view.ViewCompat.setBackgroundTintList(
                    this,
                    android.content.res.ColorStateList.valueOf(
                        com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnTertiary)
                    )
                )
            } else {
                androidx.core.view.ViewCompat.setBackgroundTintList(this, defaults.first)
                setTextColor(defaults.second)
            }
            setOnClickListener {
                formatCard.callOnClick()
            }
        }

        formatCard.findViewById<TextView>(R.id.bitrate).apply {
            // YTindir: an audio bitrate is in the badge next to the title now
            if (audioKbps != null) {
                isVisible = false
            } else if (chosenFormat.tbr.isNullOrBlank() || (chosenFormat.vcodec.isNotBlank() && chosenFormat.vcodec != "none")) {
                isVisible = false
            }else{
                isVisible = true
                text = chosenFormat.tbr
            }
        }

        if (showSize) {
            return filesize
        }else {
            return 0
        }

    }

    fun populateCommandCard(card: MaterialCardView, item: CommandTemplate){
        card.findViewById<TextView>(R.id.title).text = item.title
        card.findViewById<TextView>(R.id.content).text = item.content
        card.alpha = 1f
        card.tag = item.id
    }

     fun showCommandTemplateCreationOrUpdatingSheet(
         item: CommandTemplate?,
         context: Activity,
         lifeCycle: LifecycleOwner,
         commandTemplateViewModel: CommandTemplateViewModel,
         newTemplate: (newTemplate: CommandTemplate) -> Unit,
         dismissed: () -> Unit
     ){
        val bottomSheet = BottomSheetDialog(context)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.create_command_template)

        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

        val ok : Button = bottomSheet.findViewById(R.id.template_create)!!
        val title : TextInputLayout = bottomSheet.findViewById(R.id.title)!!
        val content : TextInputLayout = bottomSheet.findViewById(R.id.content)!!
         content.editText!!.enableTextHighlight()
        val preferredCommandSwitch : MaterialSwitch = bottomSheet.findViewById(R.id.preferredCommandTemplateSwitch)!!
        val extraCommandsSwitch : MaterialSwitch = bottomSheet.findViewById(R.id.extraCommandsSwitch)!!
        val extraCommandsAudio : CheckBox = bottomSheet.findViewById(R.id.checkbox_audio)!!
        val extraCommandsVideo : CheckBox = bottomSheet.findViewById(R.id.checkbox_video)!!
        val extraCommandsDataFetchingSwitch : MaterialSwitch = bottomSheet.findViewById(R.id.extraCommandDataFetching)!!
        val shortcutsChipGroup : ChipGroup = bottomSheet.findViewById(R.id.shortcutsChipGroup)!!
        val editShortcuts : Button = bottomSheet.findViewById(R.id.edit_shortcuts)!!
        val urlRegex : TextInputLayout = bottomSheet.findViewById(R.id.url_regex)!!
        val urlRegexChips : ChipGroup = bottomSheet.findViewById(R.id.urlRegexChipGroup)!!

        extraCommandsDataFetchingSwitch.isVisible = sharedPreferences.getBoolean("enable_data_fetching_extra_commands", false)

        if (item != null){
            title.editText!!.setText(item.title)
            content.editText!!.setText(item.content)
            bottomSheet.findViewById<TextView>(R.id.bottom_sheet_subtitle)!!.text = content.resources.getString(R.string.update_template)
            ok.text = content.resources.getString(R.string.update)
            ok.isEnabled = true
            content.endIconDrawable = AppCompatResources.getDrawable(context, R.drawable.ic_delete_all)
        }else{
            ok.isEnabled = false
            content.endIconDrawable = AppCompatResources.getDrawable(context, R.drawable.ic_clipboard)
        }

        title.editText!!.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun afterTextChanged(p0: Editable?) {
                ok.isEnabled = title.editText!!.text.isNotEmpty() &&
                        content.editText!!.text.isNotEmpty() &&
                        if (extraCommandsSwitch.isChecked){
                            ((extraCommandsAudio.isChecked || extraCommandsVideo.isChecked))
                        }else{
                            true
                        }
            }
        })

        content.editText!!.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun afterTextChanged(p0: Editable?) {
                ok.isEnabled = title.editText!!.text.isNotEmpty() &&
                                content.editText!!.text.isNotEmpty() &&
                                if (extraCommandsSwitch.isChecked){
                                    ((extraCommandsAudio.isChecked || extraCommandsVideo.isChecked))
                                }else{
                                    true
                                }

                if (content.editText!!.text.isNotEmpty()){
                    content.endIconDrawable = AppCompatResources.getDrawable(context, R.drawable.ic_delete_all)
                }else{
                    content.endIconDrawable = AppCompatResources.getDrawable(context, R.drawable.ic_clipboard)
                }
            }
        })

        content.setEndIconOnClickListener {
            if(content.editText!!.text.isEmpty()){
                val clipboard: ClipboardManager =
                    context.getSystemService(AppCompatActivity.CLIPBOARD_SERVICE) as ClipboardManager
                content.editText!!.setText(clipboard.primaryClip?.getItemAt(0)?.text)
            }else{
                content.editText!!.setText("")
            }
        }

        if (item != null){
            preferredCommandSwitch.isChecked = item.preferredCommandTemplate
            extraCommandsDataFetchingSwitch.isChecked = item.useAsExtraCommandDataFetching && extraCommandsDataFetchingSwitch.isVisible

            extraCommandsSwitch.isChecked = item.useAsExtraCommand
            if (item.useAsExtraCommand){
                extraCommandsAudio.isVisible = true
                extraCommandsAudio.isChecked = item.useAsExtraCommandAudio
                extraCommandsVideo.isVisible = true
                extraCommandsVideo.isChecked = item.useAsExtraCommandVideo
            }else{
                extraCommandsAudio.isVisible = false
                extraCommandsAudio.isChecked = false
                extraCommandsVideo.isVisible = false
                extraCommandsVideo.isChecked = false
            }

            val canUseURLRegex = item.useAsExtraCommand || item.useAsExtraCommandDataFetching || item.preferredCommandTemplate
            urlRegex.isVisible = canUseURLRegex
            urlRegexChips.isVisible = canUseURLRegex

            for(chip in item.urlRegex) {
                val tmp = context.layoutInflater.inflate(R.layout.input_chip, urlRegexChips, false) as Chip
                tmp.text = chip
                tmp.setOnClickListener {
                    urlRegexChips.removeView(tmp)
                }
                urlRegexChips.addView(tmp)
            }
        }

         preferredCommandSwitch.setOnCheckedChangeListener { compoundButton, b ->
             val canUseURLRegex = extraCommandsSwitch.isChecked || extraCommandsDataFetchingSwitch.isChecked || preferredCommandSwitch.isChecked
             urlRegex.isVisible = canUseURLRegex
             urlRegexChips.isVisible = canUseURLRegex
         }

         extraCommandsSwitch.setOnCheckedChangeListener { compoundButton, b ->
             extraCommandsAudio.isVisible = extraCommandsSwitch.isChecked
             extraCommandsAudio.isChecked = true
             extraCommandsVideo.isVisible = extraCommandsSwitch.isChecked
             extraCommandsVideo.isChecked = true

             val canUseURLRegex = extraCommandsSwitch.isChecked || extraCommandsDataFetchingSwitch.isChecked || preferredCommandSwitch.isChecked
             urlRegex.isVisible = canUseURLRegex
             urlRegexChips.isVisible = canUseURLRegex
         }



         extraCommandsAudio.setOnCheckedChangeListener { compoundButton, b ->
             ok.isEnabled = (extraCommandsAudio.isChecked || extraCommandsVideo.isChecked) && title.editText!!.text.isNotEmpty() && content.editText!!.text.isNotEmpty()
         }

         extraCommandsVideo.setOnCheckedChangeListener { compoundButton, b ->
             ok.isEnabled = (extraCommandsAudio.isChecked || extraCommandsVideo.isChecked) && title.editText!!.text.isNotEmpty() && content.editText!!.text.isNotEmpty()
         }

         extraCommandsDataFetchingSwitch.setOnCheckedChangeListener { compoundButton, b ->
             val canUseURLRegex = extraCommandsSwitch.isChecked || extraCommandsDataFetchingSwitch.isChecked || preferredCommandSwitch.isChecked
             urlRegex.isVisible = canUseURLRegex
             urlRegexChips.isVisible = canUseURLRegex
         }

         urlRegex.isEndIconVisible = false
         urlRegex.editText!!.doOnTextChanged { text, start, before, count ->
             urlRegex.isEndIconVisible = urlRegex.editText!!.text.isNotBlank()
         }

         urlRegex.setEndIconOnClickListener {
             val text = urlRegex.editText!!.text
             urlRegex.editText!!.setText("")
             val tmp = context.layoutInflater.inflate(R.layout.input_chip, urlRegexChips, false) as Chip
             tmp.text = text
             tmp.setOnClickListener {
                 urlRegexChips.removeView(tmp)
             }
             urlRegexChips.addView(tmp)
         }

        commandTemplateViewModel.shortcuts.observe(lifeCycle){
            shortcutsChipGroup.removeAllViews()
            it.forEach {shortcut ->
                val chip = context.layoutInflater.inflate(R.layout.suggestion_chip, shortcutsChipGroup, false) as Chip
                chip.text = shortcut.content
                chip.setOnClickListener {
                    content.editText!!.text.insert(content.editText!!.selectionStart, shortcut.content)
                }
                shortcutsChipGroup.addView(chip)
            }
        }

        editShortcuts.setOnClickListener {
            showShortcutsSheet(context, lifeCycle, commandTemplateViewModel)
        }

        ok.setOnClickListener {
            val urlRegexes = urlRegexChips.children.map { (it as Chip).text.toString() }.toMutableList()
            if (item == null){

                val t = CommandTemplate(
                    0,
                    title.editText!!.text.toString(),
                    content.editText!!.text.toString(),
                    extraCommandsSwitch.isChecked,
                    extraCommandsAudio.isChecked,
                    extraCommandsVideo.isChecked,
                    extraCommandsDataFetchingSwitch.isChecked,
                    preferredCommandSwitch.isChecked,
                    urlRegexes
                )
                commandTemplateViewModel.insert(t)
                newTemplate(t)
            }else{
                item.title = title.editText!!.text.toString()
                item.content = content.editText!!.text.toString()
                item.useAsExtraCommand = extraCommandsSwitch.isChecked
                item.useAsExtraCommandAudio = extraCommandsAudio.isChecked
                item.useAsExtraCommandVideo = extraCommandsVideo.isChecked
                item.useAsExtraCommandDataFetching = extraCommandsDataFetchingSwitch.isChecked
                item.preferredCommandTemplate = preferredCommandSwitch.isChecked
                item.urlRegex = urlRegexes
                commandTemplateViewModel.update(item)
                newTemplate(item)
            }
            bottomSheet.cancel()
        }

        bottomSheet.setOnDismissListener {
            dismissed()
        }

        bottomSheet.show()
        bottomSheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        bottomSheet.window!!.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    fun showShortcutsSheet(context: Activity, lifeCycle: LifecycleOwner, commandTemplateViewModel: CommandTemplateViewModel){
        val bottomSheet = BottomSheetDialog(context)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.template_shortcuts)

        val title : TextInputLayout = bottomSheet.findViewById(R.id.title)!!
        val shortcutsChipGroup : ChipGroup = bottomSheet.findViewById(R.id.shortcutsChipGroup)!!
        title.isEndIconVisible = false
        title.editText!!.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun afterTextChanged(p0: Editable?) {
                title.isEndIconVisible = p0!!.isNotEmpty()
            }
        })

        title.setEndIconOnClickListener {
            commandTemplateViewModel.insertShortcut(TemplateShortcut(0, title.editText!!.text.toString()))
            title.editText!!.setText("")
            title.isEndIconVisible = false
        }

        commandTemplateViewModel.shortcuts.observe(lifeCycle){
            shortcutsChipGroup.removeAllViews()
            it.forEach {shortcut ->
                val chip = context.layoutInflater.inflate(R.layout.input_chip, shortcutsChipGroup, false) as Chip
                chip.text = shortcut.content
                chip.setOnClickListener{
                    commandTemplateViewModel.deleteShortcut(shortcut)
                }
                shortcutsChipGroup.addView(chip)
            }
        }

        bottomSheet.show()
        bottomSheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        bottomSheet.window!!.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    fun copyLinkToClipBoard(context: Context, url: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(context.getString(R.string.url), url)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(context, context.getString(R.string.link_copied_to_clipboard), Toast.LENGTH_SHORT)
            .show()
    }

    fun openLinkIntent(context: Context, url: String) {
        val i = Intent(Intent.ACTION_VIEW)
        i.data = Uri.parse(url)
        context.startActivity(i)
    }



    fun showDatePickerOnly(fragmentManager: FragmentManager , onSubmit : (chosenDate: Calendar) -> Unit ){
        val date = Calendar.getInstance()

        val datePicker = MaterialDatePicker.Builder.datePicker()
            .setCalendarConstraints(
                CalendarConstraints.Builder()
                    .setValidator(DateValidatorPointForward.now())
                    .build()
            )
            .setSelection(MaterialDatePicker.todayInUtcMilliseconds())
            .build()

        datePicker.addOnPositiveButtonClickListener{
            date.timeInMillis = it
            onSubmit(date)
        }
        datePicker.show(fragmentManager, "datepicker")
    }

    fun showDatePicker(fragmentManager: FragmentManager , preferences: SharedPreferences, onSubmit : (chosenDate: Calendar) -> Unit ){
        val currentDate = Calendar.getInstance()
        currentDate.timeInMillis = (currentDate.timeInMillis - (currentDate.timeInMillis % 1800000)) + 1800000
        val date = Calendar.getInstance()

        val datePicker = MaterialDatePicker.Builder.datePicker()
            .setCalendarConstraints(
                CalendarConstraints.Builder()
                    .setValidator(DateValidatorPointForward.now())
                    .build()
            )
            .setSelection(MaterialDatePicker.todayInUtcMilliseconds())
            .build()

        datePicker.addOnPositiveButtonClickListener{
            date.timeInMillis = it

            showTimePicker(fragmentManager, preferences) { chosenTime ->
                date[Calendar.HOUR_OF_DAY] = chosenTime[Calendar.HOUR_OF_DAY]
                date[Calendar.MINUTE] = chosenTime[Calendar.MINUTE]
                onSubmit(date)
            }

        }
        datePicker.show(fragmentManager, "datepicker")
    }

    fun showTimePicker(fragmentManager: FragmentManager , preferences: SharedPreferences, onSubmit : (chosenTime: Calendar) -> Unit ){
        val currentDate = Calendar.getInstance()
        currentDate.timeInMillis = (currentDate.timeInMillis - (currentDate.timeInMillis % 1800000)) + 1800000
        val date = Calendar.getInstance()

        val lastTime = preferences.getString("latest_timepicker_date", "${currentDate.get(Calendar.HOUR_OF_DAY)}:${currentDate.get(Calendar.MINUTE)}")!!
        val hour = lastTime.split(":")[0].toInt()
        val minute = lastTime.split(":")[1].toInt()

        val timepicker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(hour)
            .setMinute(minute)
            .build()

        timepicker.addOnPositiveButtonClickListener{
            date[Calendar.HOUR_OF_DAY] = timepicker.hour
            date[Calendar.MINUTE] = timepicker.minute
            preferences.edit().putString("latest_timepicker_date", "${timepicker.hour}:${timepicker.minute}").apply()
            onSubmit(date)
        }
        timepicker.show(fragmentManager, "timepicker")
    }

    fun showDownloadItemDetailsCard(
        item: DownloadItem,
        context: Activity,
        status: DownloadRepository.Status,
        ytdlpViewModel: YTDLPViewModel,
        preferences: SharedPreferences,
        removeItem : (DownloadItem, BottomSheetDialog) -> Unit,
        downloadItem: (DownloadItem) -> Unit,
        longClickDownloadButton: (DownloadItem) -> Unit,
        scheduleButtonClick: (DownloadItem) -> Unit?
    ){
        val bottomSheet = BottomSheetDialog(context)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.history_item_details_bottom_sheet)
        bottomSheet.findViewById<TextView>(R.id.bottom_sheet_title)?.apply {
            text = item.title.ifEmpty { item.playlistTitle.ifEmpty { item.url.ifEmpty { "`${context.getString(R.string.defaultValue)}`" } } }
            setOnLongClickListener {
                showFullTextDialog(context, text.toString(), context.getString(R.string.title))
                true
            }
        }
        bottomSheet.findViewById<TextView>(R.id.bottom_sheet_author)?.apply {
            text = item.author
            setOnLongClickListener {
                showFullTextDialog(context, text.toString(), context.getString(R.string.author))
                true
            }
        }

        // BUTTON ----------------------------------
        val btn = bottomSheet.findViewById<FloatingActionButton>(R.id.download_button_type)
        val typeImageResource: Int =
            when (item.type) {
                DownloadType.audio -> {
                    R.drawable.ic_music
                }
                DownloadType.video -> {
                    R.drawable.ic_video
                }
                else -> {
                    R.drawable.ic_terminal
                }
            }
        btn?.setImageResource(typeImageResource)

        val time = bottomSheet.findViewById<Chip>(R.id.time)
        val thumbnail = bottomSheet.findViewById<Chip>(R.id.thumbnail)
        val formatNote = bottomSheet.findViewById<Chip>(R.id.format_note)
        val container = bottomSheet.findViewById<Chip>(R.id.container_chip)
        val codec = bottomSheet.findViewById<Chip>(R.id.codec)
        val fileSize = bottomSheet.findViewById<Chip>(R.id.file_size)
        val command = bottomSheet.findViewById<Chip>(R.id.command)

        when(status){
            DownloadRepository.Status.Scheduled -> {
                if (item.downloadStartTime <= System.currentTimeMillis() / 1000) time!!.visibility = View.GONE
                else {
                    val calendar = Calendar.getInstance()
                    calendar.timeInMillis = item.downloadStartTime
                    time!!.text = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy - HHmm"), Locale.getDefault()).format(calendar.time)

                    time.setOnClickListener {
                        scheduleButtonClick(item)
                        bottomSheet.dismiss()
                    }
                }
            }
            else -> {
                time!!.visibility = View.GONE
            }
        }

        thumbnail?.isVisible = item.thumb.isNotBlank()
        thumbnail?.apply {
            isVisible = item.thumb.isNotBlank()
            setOnClickListener {
                openLinkIntent(context, item.thumb)
            }
        }

        if (item.type != DownloadType.command){
            if (item.format.format_note == "?" || item.format.format_note == "") formatNote!!.visibility =
                View.GONE
            else formatNote!!.text = item.format.format_note
        }else{
            formatNote?.isVisible = false
        }

        if (item.format.container != "") {
            container!!.text = item.format.container.uppercase()
            container.setChipIconResource(typeImageResource)
        }else {
            container!!.visibility = View.GONE
        }

        val codecText =
            if (item.format.encoding != "") {
                item.format.encoding.uppercase()
            }else if (item.format.vcodec != "none" && item.format.vcodec != ""){
                item.format.vcodec.uppercase()
            } else {
                item.format.acodec.uppercase()
            }
        if (codecText == "" || codecText == "none"){
            codec!!.visibility = View.GONE
        }else{
            codec!!.visibility = View.VISIBLE
            codec.text = codecText
        }

        val fileSizeReadable = FileUtil.convertFileSize(item.format.filesize)
        if (fileSizeReadable == "?") fileSize!!.visibility = View.GONE
        else fileSize!!.text = fileSizeReadable

        command?.setOnClickListener {
            showGeneratedCommand(context, preferences, ytdlpViewModel.parseYTDLRequestString(item))
        }

        val link = bottomSheet.findViewById<Button>(R.id.bottom_sheet_link)
        val url = item.url
        link!!.text = url
        link.tag = item.id
        link.setOnClickListener{
            bottomSheet.dismiss()
            openLinkIntent(context, item.url)
        }
        link.setOnLongClickListener{
            bottomSheet.dismiss()
            copyLinkToClipBoard(context, item.url)
            true
        }
        val remove = bottomSheet.findViewById<Button>(R.id.bottomsheet_remove_button)
        remove!!.tag = item.id
        remove.setOnClickListener{
            removeItem(item, bottomSheet)
        }
        val openFile = bottomSheet.findViewById<Button>(R.id.bottomsheet_open_file_button)
        openFile!!.visibility = View.GONE

        val download = bottomSheet.findViewById<Button>(R.id.bottomsheet_redownload_button)
        download?.tag = item.id
        when(status){
            DownloadRepository.Status.Cancelled, DownloadRepository.Status.Saved -> {
                download!!.text = context.getString(R.string.download)
                download.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_downloads, 0, 0, 0);
                download.setOnLongClickListener {
                    longClickDownloadButton(item)
                    bottomSheet.cancel()
                    true
                }
            }
            DownloadRepository.Status.Queued, DownloadRepository.Status.QueuedPaused -> {
                download!!.text = context.getString(R.string.configure_download)
                download.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_retries, 0, 0, 0);
                download.setOnClickListener {
                    longClickDownloadButton(item)
                    bottomSheet.cancel()
                }
                download.setOnLongClickListener {
                    longClickDownloadButton(item)
                    bottomSheet.cancel()
                    true
                }
            }
            DownloadRepository.Status.Scheduled -> {
                download!!.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_downloads, 0, 0, 0);
                download.text = context.getString(R.string.download_now)
            }
            DownloadRepository.Status.Error -> {
                download?.setOnClickListener {
                    longClickDownloadButton(item)
                    bottomSheet.cancel()
                }
                download?.setOnLongClickListener {
                    downloadItem(item)
                    bottomSheet.cancel()
                    true
                }
            }
            else -> {
                download?.setOnLongClickListener {
                    longClickDownloadButton(item)
                    bottomSheet.cancel()
                    true
                }
            }
        }

        if (status != DownloadRepository.Status.Queued && status != DownloadRepository.Status.QueuedPaused && status != DownloadRepository.Status.Error){
            download?.setOnClickListener {
                bottomSheet.dismiss()
                downloadItem(item)
            }
        }

        bottomSheet.show()
        val displayMetrics = DisplayMetrics()
        context.windowManager.defaultDisplay.getMetrics(displayMetrics)
        bottomSheet.behavior.peekHeight = displayMetrics.heightPixels
        bottomSheet.window!!.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    fun showHistoryItemDetailsCard(
        item: HistoryItem?,
        context: Activity,
        isPresent: Boolean,
        preferences: SharedPreferences,
        removeItem: (item:HistoryItem, removeFiles: Boolean) -> Unit,
        redownloadItem: (HistoryItem) -> Unit,
        redownloadShowDownloadCard: (HistoryItem) -> Unit,
    ){
        val bottomSheet = BottomSheetDialog(context)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.history_item_details_bottom_sheet)

        bottomSheet.findViewById<TextView>(R.id.bottom_sheet_title)?.apply {
            text = item!!.title.ifEmpty { item.url }
            setOnLongClickListener{
                showFullTextDialog(context, text.toString(), context.getString(R.string.title))
                true
            }
        }
        bottomSheet.findViewById<TextView>(R.id.bottom_sheet_author)?.apply {
            text = item!!.author
            setOnLongClickListener{
                showFullTextDialog(context, text.toString(), context.getString(R.string.author))
                true
            }
        }

        // BUTTON ----------------------------------
        val btn = bottomSheet.findViewById<FloatingActionButton>(R.id.download_button_type)

        val typeImageResource: Int =
        if (item!!.type == DownloadType.audio) {
            if (isPresent) {
                R.drawable.ic_music_downloaded
            } else {
                R.drawable.ic_music
            }
        } else if (item.type == DownloadType.video) {
            if (isPresent) {
                R.drawable.ic_video_downloaded
            } else {
                R.drawable.ic_video
            }
        }else{
            R.drawable.ic_terminal
        }
        btn?.setImageResource(typeImageResource)

        if (isPresent){
            btn?.apply {
                if (item.downloadPath.size > 1){
                    viewTreeObserver.addOnGlobalLayoutListener(object :
                        ViewTreeObserver.OnGlobalLayoutListener {
                        @OptIn(ExperimentalBadgeUtils::class) override fun onGlobalLayout() {
                            val badgeDrawable = BadgeDrawable.create(context)
                            badgeDrawable.number = item.downloadPath.size
                            //Important to change the position of the Badge
                            badgeDrawable.horizontalOffset = 25
                            badgeDrawable.verticalOffset = 25
                            BadgeUtils.attachBadgeDrawable(badgeDrawable, btn, null)
                            btn.viewTreeObserver.removeOnGlobalLayoutListener(this)
                        }
                    })
                }

                setOnClickListener {
                    openOrShareFiles(context, item.downloadPath, false)
                }
            }
        }

        val time = bottomSheet.findViewById<TextView>(R.id.time)
        val thumbnail = bottomSheet.findViewById<TextView>(R.id.thumbnail)
        val formatNote = bottomSheet.findViewById<TextView>(R.id.format_note)
        val container = bottomSheet.findViewById<Chip>(R.id.container_chip)
        val codec = bottomSheet.findViewById<TextView>(R.id.codec)
        val fileSize = bottomSheet.findViewById<TextView>(R.id.file_size)
        val command = bottomSheet.findViewById<Chip>(R.id.command)
        val location = bottomSheet.findViewById<Chip>(R.id.location)
        val file = File(item.downloadPath.first())

        val calendar = Calendar.getInstance()
        calendar.timeInMillis = item.time * 1000L
        time!!.text = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy - HHmm"), Locale.getDefault()).format(calendar.time)
        time.isClickable = false

        thumbnail?.isVisible = item.thumb.isNotBlank()
        thumbnail?.apply {
            isVisible = item.thumb.isNotBlank()
            setOnClickListener {
                openLinkIntent(context, item.thumb)
            }
        }

        if (item.type != DownloadType.command){
            if (item.format.format_note == "?" || item.format.format_note == "") formatNote!!.visibility =
                View.GONE
            else formatNote!!.text = item.format.format_note
        }else{
            formatNote?.isVisible = false
        }

        if (item.format.container != "" && item.downloadPath.size == 1) {
            container!!.text = if (file.exists()) file.extension.uppercase() else item.format.container.uppercase()
            container.setChipIconResource(typeImageResource)
        }else {
            container!!.visibility = View.GONE
        }

        val codecText =
            if (item.format.encoding != "") {
                item.format.encoding.uppercase()
            }else if (item.format.vcodec != "none" && item.format.vcodec != ""){
                item.format.vcodec.uppercase()
            } else {
                item.format.acodec.uppercase()
            }
        if (codecText == "" || codecText == "none" || item.downloadPath.size > 1){
            codec!!.visibility = View.GONE
        }else{
            codec!!.visibility = View.VISIBLE
            codec.text = codecText
        }

        val fileSizeReadable = FileUtil.convertFileSize(if (file.exists()) file.length() else item.format.filesize)
        if (fileSizeReadable == "?" || item.downloadPath.size > 1) fileSize!!.visibility = View.GONE
        else fileSize!!.text = fileSizeReadable

        command?.setOnClickListener {
            showGeneratedCommand(context, preferences, item.command)
        }

        val availableFiles = item.downloadPath.filter { FileUtil.exists(it) }
        location?.isVisible = availableFiles.isNotEmpty()
        location?.setOnClickListener {
            showFullTextDialog(context, availableFiles.joinToString("\n"), context.getString(R.string.location))
        }


        val link = bottomSheet.findViewById<Button>(R.id.bottom_sheet_link)
        val url = item.url
        link!!.text = url
        link.tag = item.id
        link.setOnClickListener{
            bottomSheet.dismiss()
            openLinkIntent(context, item.url)
        }
        link.setOnLongClickListener{
            bottomSheet.dismiss()
            copyLinkToClipBoard(context, item.url)
            true
        }
        val remove = bottomSheet.findViewById<Button>(R.id.bottomsheet_remove_button)
        remove!!.tag = item.id
        remove.setOnClickListener{
            showRemoveHistoryItemDialog(item, context, delete = removeItem)
            bottomSheet.dismiss()
        }
        val openFile = bottomSheet.findViewById<Button>(R.id.bottomsheet_open_file_button)
        openFile!!.tag = item.id
        openFile.setOnClickListener{
            openOrShareFiles(context, item.downloadPath, true)
        }

        val redownload = bottomSheet.findViewById<Button>(R.id.bottomsheet_redownload_button)
        redownload!!.tag = item.id
        redownload.setOnClickListener{
            redownloadItem(item)
            bottomSheet.cancel()
        }

        redownload.setOnLongClickListener {
            redownloadShowDownloadCard(item)
            bottomSheet.cancel()
            true
        }

        if (!isPresent) openFile.visibility = View.GONE
        else redownload.visibility = View.GONE

        bottomSheet.show()
        val displayMetrics = DisplayMetrics()
        context.windowManager.defaultDisplay.getMetrics(displayMetrics)
        bottomSheet.behavior.peekHeight = displayMetrics.heightPixels
        bottomSheet.window!!.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    
    fun showFormatDetails(format: Format, activity: Activity){
        val bottomSheet = BottomSheetDialog(activity)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.format_details_sheet)

        val formatIdParent = bottomSheet.findViewById<ConstraintLayout>(R.id.format_id_parent)
        val formatURLParent = bottomSheet.findViewById<ConstraintLayout>(R.id.format_url_parent)
        val containerParent = bottomSheet.findViewById<ConstraintLayout>(R.id.container_parent)
        val codecParent = bottomSheet.findViewById<ConstraintLayout>(R.id.codec_parent)
        val filesizeParent = bottomSheet.findViewById<ConstraintLayout>(R.id.filesize_parent)
        val formatnoteParent = bottomSheet.findViewById<ConstraintLayout>(R.id.format_note_parent)
        val fpsParent = bottomSheet.findViewById<ConstraintLayout>(R.id.fps_parent)
        val asrParent = bottomSheet.findViewById<ConstraintLayout>(R.id.asr_parent)
        val bitrateParent = bottomSheet.findViewById<ConstraintLayout>(R.id.bitrate_parent)
        val widthParent = bottomSheet.findViewById<ConstraintLayout>(R.id.width_parent)
        val heightParent = bottomSheet.findViewById<ConstraintLayout>(R.id.height_parent)


        val clicker = View.OnClickListener {
            copyToClipboard(((it as ConstraintLayout).getChildAt(1) as TextView).text.toString(), activity)
        }

        val longClicker = View.OnLongClickListener {
            val txt = ((it as ConstraintLayout).getChildAt(1) as TextView).text.toString()
            val snackbar = Snackbar.make(bottomSheet.findViewById(android.R.id.content)!!, txt, Snackbar.LENGTH_LONG)
            snackbar.setAction(android.R.string.copy){
                copyToClipboard(txt, activity)
            }
            val snackbarView: View = snackbar.view
            val snackTextView = snackbarView.findViewById<View>(com.google.android.material.R.id.snackbar_text) as TextView
            snackTextView.maxLines = 9999999
            snackbar.show()
            true
        }

        fun String?.doesntExist() : Boolean { return this.isNullOrBlank() || this == "None"}

        if (format.format_id.doesntExist()) formatIdParent?.visibility = View.GONE
        else {
            formatIdParent?.findViewById<TextView>(R.id.format_id_value)?.text = format.format_id
            formatIdParent?.setOnClickListener(clicker)
            formatIdParent?.setOnLongClickListener(longClicker)
        }

        if (format.url.doesntExist()) formatURLParent?.visibility = View.GONE
        else {
            formatURLParent?.findViewById<TextView>(R.id.format_url_value)?.text = format.url
            formatURLParent?.setOnClickListener(clicker)
            formatURLParent?.setOnLongClickListener(longClicker)
        }


        if (format.container.doesntExist()) containerParent?.visibility = View.GONE
        else {
            containerParent?.findViewById<TextView>(R.id.container_value)?.text = format.container
            containerParent?.setOnClickListener(clicker)
            containerParent?.setOnLongClickListener(longClicker)
        }

        val codecField =
            if (format.encoding != "") {
                format.encoding.uppercase()
            }else if (format.vcodec != "none" && format.vcodec != ""){
                format.vcodec.uppercase()
            } else {
                format.acodec.uppercase()
            }

        if (codecField.doesntExist()) codecParent?.visibility = View.GONE
        else {
            codecParent?.findViewById<TextView>(R.id.codec_value)?.text = codecField
            codecParent?.setOnClickListener(clicker)
            codecParent?.setOnLongClickListener(longClicker)
        }

        if (format.filesize != 0L) filesizeParent?.visibility = View.GONE
        else {
            filesizeParent?.findViewById<TextView>(R.id.filesize_value)?.text = FileUtil.convertFileSize(format.filesize)
            filesizeParent?.setOnClickListener(clicker)
            filesizeParent?.setOnLongClickListener(longClicker)
        }

        if (format.format_note.doesntExist()) formatnoteParent?.visibility = View.GONE
        else {
            formatnoteParent?.findViewById<TextView>(R.id.format_note_value)?.text = format.format_note
            formatnoteParent?.setOnClickListener(clicker)
            formatnoteParent?.setOnLongClickListener(longClicker)
        }

        if (format.fps.doesntExist() || format.fps == "0") fpsParent?.visibility = View.GONE
        else {
            fpsParent?.findViewById<TextView>(R.id.fps_value)?.text = format.fps
            fpsParent?.setOnClickListener(clicker)
            fpsParent?.setOnLongClickListener(longClicker)
        }

        if (format.asr.doesntExist()) asrParent?.visibility = View.GONE
        else {
            asrParent?.findViewById<TextView>(R.id.asr_value)?.text = format.asr
            asrParent?.setOnClickListener(clicker)
            asrParent?.setOnLongClickListener(longClicker)
        }

        if (format.tbr.doesntExist()) bitrateParent?.visibility = View.GONE
        else{
            bitrateParent?.findViewById<TextView>(R.id.bitrate_value)?.text = format.tbr
            bitrateParent?.setOnClickListener(clicker)
            bitrateParent?.setOnLongClickListener(longClicker)
        }

        if (format.width == null || format.width == 0) widthParent?.visibility = View.GONE
        else {
            widthParent?.findViewById<TextView>(R.id.width_value)?.text = format.width.toString()
            widthParent?.setOnClickListener(clicker)
            widthParent?.setOnLongClickListener(longClicker)
        }

        if (format.height == null || format.height == 0) heightParent?.visibility = View.GONE
        else {
            heightParent?.findViewById<TextView>(R.id.height_value)?.text = format.height.toString()
            heightParent?.setOnClickListener(clicker)
            heightParent?.setOnLongClickListener(longClicker)
        }

        bottomSheet.show()
        val displayMetrics = DisplayMetrics()
        activity.windowManager.defaultDisplay.getMetrics(displayMetrics)
        bottomSheet.behavior.peekHeight = displayMetrics.heightPixels
        bottomSheet.window!!.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    @SuppressLint("RestrictedApi")
    fun showSubtitleLanguagesDialog(context: Activity, availableSubtitles: List<String>, currentValue: String, ok: (newValue: String) -> Unit){
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(context.getString(R.string.subtitle_languages))
        val view = context.layoutInflater.inflate(R.layout.subtitle_dialog, null)
        val editText = view.findViewById<EditText>(R.id.subtitle_edittext)
        view.findViewById<TextInputLayout>(R.id.subtitle).hint = context.getString(R.string.subtitle_languages)
        editText.setText(currentValue)
        editText.setSelection(editText.text.length)
        builder.setView(view)
        builder.setPositiveButton(
            context.getString(R.string.ok)
        ) { _: DialogInterface?, _: Int ->
            ok(editText.text.toString())
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.cancel)
        ) { _: DialogInterface?, _: Int -> }

        builder.setNeutralButton("?")  { _: DialogInterface?, _: Int ->
            val browserIntent =
                Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yt-dlp/yt-dlp#subtitle-options"))
            context.startActivity(browserIntent)
        }

        val dialog = builder.create()
        dialog.show()
        val imm = context.getSystemService(AppCompatActivity.INPUT_METHOD_SERVICE) as InputMethodManager
        editText!!.postDelayed({
            editText.requestFocus()
            imm.showSoftInput(editText, 0)
        }, 300)

        //handle suggestion chips
        CoroutineScope(Dispatchers.IO).launch {
            val suggestedLinearLayout = view.findViewById<LinearLayout>(R.id.suggestedLinear)
            val suggestedChipGroup = view.findViewById<ChipGroup>(R.id.subtitle_suggested_chipgroup)

            val allChipGroup = view.findViewById<ChipGroup>(R.id.subtitle_all_chipgroup)

            fun buildChip(chipGroup: ChipGroup, s: String, index: Int) : Chip {
                val tmp = context.layoutInflater.inflate(R.layout.filter_chip, chipGroup, false) as Chip
                s.split("-", ".*").run {
                    if (s.endsWith(".*")) {
                        val name = "${Locale(this[0]).displayName} (${context.getString(R.string.all)})"
                        tmp.text = name
                    }else{
                        if (this.size == 1) {
                            Locale(this[0])
                        } else {
                            Locale(this[0], this[1])
                        }.apply {
                            tmp.text = this.displayName
                        }
                    }
                }

                tmp.tag = s
                tmp.id = index

                tmp.setOnClickListener {
                    val c = it as Chip
                    val currentLanguages = editText.text.toString().split(",").filter { f -> f.isNotBlank() }.toMutableList()
                    if(!c.isChecked){
                        editText.setText(currentLanguages.filter { l -> l != c.tag }.joinToString(","))
                        editText.setSelection(editText.text.length)
                    }else{
                        currentLanguages.add(c.tag.toString())
                        editText.setText(currentLanguages.joinToString(","))
                        editText.setSelection(editText.text.length)
                    }
                }

                return tmp
            }

            val suggestedChips = mutableListOf<Chip>()
            val allChips = mutableListOf<Chip>()

            //populate suggested
            if (availableSubtitles.isNotEmpty()) {
                suggestedLinearLayout.isVisible = true
                availableSubtitles.forEachIndexed { index, s ->
                    suggestedChips.add(buildChip(suggestedChipGroup, s, index))
                }
            }

            //populate all
            context.getStringArray(R.array.subtitle_langs).filter { !availableSubtitles.contains(it) }.forEachIndexed { index, s ->
                allChips.add(buildChip(allChipGroup, s, index))
            }

            withContext(Dispatchers.Main){
                suggestedChips.forEach {
                    it.isChecked = editText.text.split(",").any { it2 -> it2 == it.tag.toString() }
                    suggestedChipGroup!!.addView(it)
                }
                allChips.forEach {
                    it.isChecked = editText.text.split(",").any { it2 -> it2 == it.tag.toString() }
                    allChipGroup!!.addView(it)
                }

                editText.textChanged {
                    suggestedChipGroup.children.forEach { (it as Chip).isChecked = editText.text.split(",").any { it2 -> it2 == it.tag.toString() } }
                    allChipGroup.children.forEach { (it as Chip).isChecked = editText.text.split(",").any { it2 -> it2 == it.tag.toString() } }
                }
            }
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).gravity = Gravity.START
    }

    fun showAudioBitrateDialog(context: Activity, currentValue: String, ok: (newValue: String) -> Unit){
        val entries = context.getStringArray(R.array.audio_bitrate)
        val entryValues = context.getStringArray(R.array.audio_bitrate_values)
        val prefIndex = entryValues.indexOf(currentValue)
        com.deniscerri.ytdl.ui.more.settings.DefaultPreferenceActions.showChoices(
            context, context.getString(R.string.bitrate), entries.map { it as CharSequence }.toTypedArray(),
            BooleanArray(entries.size) { it == prefIndex }, multiple = false
        ) { checked -> checked.indexOf(true).takeIf { it >= 0 }?.let { ok(entryValues[it]) } }
    }


    fun copyToClipboard(text: String, activity: Activity){
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(text, text)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(activity, activity.getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT)
            .show()
    }


    suspend fun showCommandTemplates(activity: Activity, commandTemplateViewModel: CommandTemplateViewModel, onlyOne: Boolean = false, itemSelected: (itemSelected: List<CommandTemplate>) -> Unit) {
        val bottomSheet = BottomSheetDialog(activity)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.command_template_list)

        val linearLayout = bottomSheet.findViewById<LinearLayout>(R.id.command_list_linear_layout)
        val list = withContext(Dispatchers.IO){
            commandTemplateViewModel.getAll()
        }

        linearLayout!!.removeAllViews()
        val selectedItems = mutableListOf<CommandTemplate>()
        val ok = bottomSheet.findViewById<MaterialButton>(R.id.command_ok)
        ok?.isVisible = !onlyOne
        ok?.isEnabled = list.size == 1

        list.forEach {template ->
            val item = activity.layoutInflater.inflate(R.layout.command_template_item, linearLayout, false) as MaterialCardView
            item.findViewById<TextView>(R.id.title).text = template.title
            item.findViewById<TextView>(R.id.content).text = template.content
            item.setOnClickListener {
                if (selectedItems.contains(template)){
                    selectedItems.remove(template)
                    (it as MaterialCardView).isChecked = false
                }else{
                    selectedItems.add(template)
                    (it as MaterialCardView).isChecked = true
                }

                if (onlyOne) {
                    itemSelected(listOf(template))
                    bottomSheet.cancel()
                }

                ok?.isEnabled = selectedItems.isNotEmpty()
            }
            linearLayout.addView(item)
        }

        ok?.setOnClickListener {
            itemSelected(selectedItems.ifEmpty { listOf(list.first()) })
            bottomSheet.cancel()
        }

        bottomSheet.setOnShowListener {
            val behavior = bottomSheet.behavior
            val displayMetrics = DisplayMetrics()
            activity.windowManager.defaultDisplay.getMetrics(displayMetrics)
            behavior.peekHeight = displayMetrics.heightPixels / 2
        }

        bottomSheet.show()

    }

    suspend fun showShortcuts(activity: Activity, commandTemplateViewModel: CommandTemplateViewModel, itemSelected: (itemSelected: String) -> Unit, itemRemoved: (itemRemoved: String) -> Unit){
        val bottomSheet = BottomSheetDialog(activity)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.template_shortcuts_list)

        val chipGroup = bottomSheet.findViewById<ChipGroup>(R.id.shortcutsChipGroup)
        val shortcutList = withContext(Dispatchers.IO){
            commandTemplateViewModel.getAllShortcuts()
        }

        chipGroup!!.removeAllViews()
        shortcutList.forEach {shortcut ->
            val chip = activity.layoutInflater.inflate(R.layout.suggestion_chip, chipGroup, false) as Chip
            chip.text = shortcut.content
            chip.setOnClickListener {
                chip.isChecked = false
                itemSelected(shortcut.content)
            }
            chipGroup.addView(chip)
        }

        bottomSheet.setOnShowListener {
            val behavior = bottomSheet.behavior
            val displayMetrics = DisplayMetrics()
            activity.windowManager.defaultDisplay.getMetrics(displayMetrics)
            behavior.peekHeight = displayMetrics.heightPixels / 3
        }

        bottomSheet.show()

    }

    fun configureVideo(
        view: View,
        context: Activity,
        ytdlpViewModel: YTDLPViewModel,
        items: List<DownloadItem>,
        embedSubsClicked : (Boolean) -> Unit,
        addChaptersClicked: (Boolean) -> Unit,
        splitByChaptersClicked: (Boolean) -> Unit,
        embedThumbnailClicked: (Boolean) -> Unit,
        saveThumbnailClicked: (Boolean) -> Unit,
        sponsorBlockItemsSet: (values: Array<String>, checkedItems: List<Boolean>) -> Unit,
        cutClicked: (VideoCutListener) -> Unit,
        cutValueChanged: (String) -> Unit,
        cutDisabledClicked: () -> Unit,
        mergeCutsChanged: (Boolean) -> Unit,
        cropClicked: (VideoCropListener) -> Unit,
        cropValueChanged: (String) -> Unit,
        cropDisabledClicked: () -> Unit,
        filenameTemplateSet: (String) -> Unit,
        saveSubtitlesClicked: (Boolean) -> Unit,
        saveAutoSubtitlesClicked: (Boolean) -> Unit,
        burnSubtitlesClicked: (Boolean) -> Unit,
        subtitleLanguagesSet: (String) -> Unit,
        removeAudioClicked: (Boolean) -> Unit,
        recodeVideoClicked: (Boolean) -> Unit,
        compatibilityModeClicked: (Boolean) -> Unit,
        alsoDownloadAsAudioClicked: (Boolean) -> Unit,
        extraCommandsClicked: (changed: (newExtraCommandString: String) -> Unit) -> Unit,
        liveFromStart: (Boolean) -> Unit,
        waitForVideo: (Boolean, Int) -> Unit,
        metadataClicked: ((changed: () -> Unit) -> Unit),
        sponsorBlockClicked: ((changed: (Set<String>) -> Unit) -> Unit)? = null,
    ){
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        configureMetadataChip(view, context, items, metadataClicked)

        val adjustThumbnail = view.findViewById<Chip>(R.id.thumbnail)
        fun calculateAdjustThumbnailChangeCount() {
            if (items.size == 1) {
                val firstItem = items.first()
                val count = listOf(
                    firstItem.SaveThumb,
                    firstItem.videoPreferences.embedThumbnail
                )
                adjustThumbnail.createBadge(context, count.filter { it }.size)
            }
        }
        calculateAdjustThumbnailChangeCount()
        adjustThumbnail.setOnClickListener {
            val adjustThumbnailView = context.layoutInflater.inflate(R.layout.video_thumbnail_download_preferences_dialog, null)
            val embedThumb = adjustThumbnailView.findViewById<MaterialSwitch>(R.id.embed_thumbnail)
            val saveThumb = adjustThumbnailView.findViewById<MaterialSwitch>(R.id.save_thumbnail)

            embedThumb!!.isChecked = items.all { it.videoPreferences.embedThumbnail }
            embedThumb.setOnClickListener {
                embedThumbnailClicked(embedThumb.isChecked)
                items.forEach { it.videoPreferences.embedThumbnail = embedThumb.isChecked }
                calculateAdjustThumbnailChangeCount()
            }

            saveThumb!!.isChecked = items.all { it.SaveThumb }
            saveThumb.setOnClickListener {
                saveThumbnailClicked(saveThumb.isChecked)
                items.forEach { it.SaveThumb = saveThumb.isChecked }
                calculateAdjustThumbnailChangeCount()
            }

            val adjustThumbnailDialog = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.thumbnail))
                .setView(adjustThumbnailView)
                .setIcon(R.drawable.ic_image)
                .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }

            adjustThumbnailDialog.show()
        }


        val adjustChapters = view.findViewById<Chip>(R.id.chapters)
        fun calculateAdjustChaptersChangeCount() {
            if (items.size == 1) {
                val firstItem = items.first()
                val count = listOf(
                    firstItem.videoPreferences.addChapters,
                    firstItem.videoPreferences.splitByChapters
                )
                adjustChapters.createBadge(context, count.filter { it }.size)
            }
        }

        if(items.size == 1 && items[0].downloadSections.isNotBlank()){
            items.forEach { it.videoPreferences.splitByChapters = false }
        }

        calculateAdjustChaptersChangeCount()
        adjustChapters.setOnClickListener {
            val adjustChapterView = context.layoutInflater.inflate(R.layout.video_chapter_download_preferences_dialog, null)
            val addChapters = adjustChapterView.findViewById<MaterialSwitch>(R.id.add_chapters)
            addChapters!!.isChecked = items.all { it.videoPreferences.addChapters }
            if (items.size == 1 && items[0].downloadSections.isNotBlank()) {
                //chapters would not match the cut video
                addChapters.isEnabled = false
                addChapters.isChecked = false
                items.forEach { it.videoPreferences.addChapters = false }
                addChaptersClicked(false)
                calculateAdjustChaptersChangeCount()
            }
            addChapters.setOnClickListener{
                addChaptersClicked(addChapters.isChecked)
                items.forEach { it.videoPreferences.addChapters = addChapters.isChecked }
                calculateAdjustChaptersChangeCount()
            }

            val splitByChapters = adjustChapterView.findViewById<MaterialSwitch>(R.id.split_by_chapters)
            if(items.size == 1 && items[0].downloadSections.isNotBlank()){
                splitByChapters.isEnabled = false
                splitByChapters.isChecked = false
            }else{
                splitByChapters!!.isChecked = items.all { it.videoPreferences.splitByChapters }
            }
            if (splitByChapters.isChecked){
                items.forEach { it.videoPreferences.addChapters = false }
                addChaptersClicked(false)

                addChapters.isChecked = false
                addChapters.isEnabled = false
            }
            splitByChapters.setOnClickListener {
                if (splitByChapters.isChecked){
                    addChapters.isEnabled = false
                    addChapters.isChecked = false
                    items.forEach { it.videoPreferences.addChapters = false }
                    addChaptersClicked(false)
                }else{
                    addChapters.isEnabled = true
                }
                splitByChaptersClicked(splitByChapters.isChecked)
                calculateAdjustChaptersChangeCount()
            }

            val adjustChapterDialog = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.chapters))
                .setView(adjustChapterView)
                .setIcon(R.drawable.ic_chapters)
                .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }

            adjustChapterDialog.show()
        }

        // YTindir: subtitles, simply: on, YouTube's auto-translation, the languages and how they are saved
        val adjustSubtitles = view.findViewById<Chip>(R.id.adjust_subtitles)
        fun calculateAdjustSubtitlesChangeCount() {
            adjustSubtitles.createBadge(context, if (items.all { Subtitles.isOn(it.videoPreferences) }) 1 else 0)
        }
        calculateAdjustSubtitlesChangeCount()
        adjustSubtitles.setOnClickListener {
            val subsView = context.layoutInflater.inflate(R.layout.subtitle_simple_dialog, null)
            val on = subsView.findViewById<MaterialSwitch>(R.id.subs_on)
            val autoTranslate = subsView.findViewById<MaterialSwitch>(R.id.subs_auto_translate)
            val autoTranslateSummary = subsView.findViewById<TextView>(R.id.subs_auto_translate_summary)
            val languages = subsView.findViewById<View>(R.id.subs_languages)
            val languagesValue = subsView.findViewById<TextView>(R.id.subs_languages_value)
            val saveAsTitle = subsView.findViewById<TextView>(R.id.subs_save_as_title)
            val saveAs = subsView.findViewById<RadioGroup>(R.id.subs_save_as)

            val first = items.first().videoPreferences
            on.isChecked = items.all { Subtitles.isOn(it.videoPreferences) }
            // (with them off, the rest shows the settings' choices, taken when they are turned on)
            autoTranslate.isChecked = if (on.isChecked) first.writeAutoSubs
                else sharedPreferences.getBoolean(Subtitles.PREF_AUTO_TRANSLATE, true)
            var mode = if (on.isChecked) Subtitles.saveAs(first) else Subtitles.saveAs(sharedPreferences)
            saveAs.check(when (mode) {
                Subtitles.SAVE_FILE -> R.id.subs_save_file
                Subtitles.SAVE_BOTH -> R.id.subs_save_both
                else -> R.id.subs_save_embed
            })
            var langs = if (items.all { it.videoPreferences.subsLanguages == first.subsLanguages } && on.isChecked) {
                first.subsLanguages
            } else Subtitles.languages(sharedPreferences)
            languagesValue.text = Subtitles.languageNames(context, langs)

            fun apply() {
                items.forEach {
                    Subtitles.set(it.videoPreferences, on.isChecked, autoTranslate.isChecked, mode)
                    it.videoPreferences.subsLanguages = langs
                    it.videoPreferences.burnSubs = false
                }
                // (the tabs keep their own copy of these too)
                embedSubsClicked(first.embedSubs)
                saveSubtitlesClicked(first.writeSubs)
                saveAutoSubtitlesClicked(first.writeAutoSubs)
                subtitleLanguagesSet(langs)
                calculateAdjustSubtitlesChangeCount()
            }
            fun updateEnabled() {
                listOf(autoTranslate, autoTranslateSummary, languages, saveAsTitle).forEach { v ->
                    v.isEnabled = on.isChecked
                    v.alpha = if (on.isChecked) 1f else 0.5f
                }
                saveAs.alpha = if (on.isChecked) 1f else 0.5f
                for (i in 0 until saveAs.childCount) saveAs.getChildAt(i).isEnabled = on.isChecked
            }
            updateEnabled()

            on.setOnCheckedChangeListener { _, _ ->
                updateEnabled()
                apply()
            }
            autoTranslate.setOnCheckedChangeListener { _, _ -> apply() }
            saveAs.setOnCheckedChangeListener { _, id ->
                mode = when (id) {
                    R.id.subs_save_file -> Subtitles.SAVE_FILE
                    R.id.subs_save_both -> Subtitles.SAVE_BOTH
                    else -> Subtitles.SAVE_EMBED
                }
                apply()
            }
            languages.setOnClickListener {
                if (!on.isChecked) return@setOnClickListener
                val available = if (items.size == 1) items[0].availableSubtitles else listOf()
                showSubtitleLanguagesDialog(context, available, langs) {
                    langs = it.trim().ifBlank { Subtitles.languages(sharedPreferences) }
                    languagesValue.text = Subtitles.languageNames(context, langs)
                    apply()
                }
            }

            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.subtitles))
                .setView(subsView)
                .setIcon(R.drawable.ic_subtitles)
                .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }
                .show()
        }

        if (items.size == 1){
            val adjustAudio = view.findViewById<Chip>(R.id.adjust_audio)
            fun calculateAdjustAudioChanges() {
                val count = listOf(items.first().videoPreferences.removeAudio, items.first().videoPreferences.alsoDownloadAsAudio)
                adjustAudio.createBadge(context, count.filter { it }.size)
            }
            calculateAdjustAudioChanges()
            adjustAudio.setOnClickListener {
                val adjustAudioView = context.layoutInflater.inflate(R.layout.audio_download_preferences_dialog, null)
                adjustAudioView.findViewById<MaterialSwitch>(R.id.remove_audio).apply {
                    isChecked = items.first().videoPreferences.removeAudio
                    setOnCheckedChangeListener { _, b ->
                        removeAudioClicked(b)
                        items.first().videoPreferences.removeAudio = b
                        calculateAdjustAudioChanges()
                    }
                }

                adjustAudioView.findViewById<MaterialSwitch>(R.id.also_download_audio).apply {
                    isChecked = items.first().videoPreferences.alsoDownloadAsAudio
                    setOnCheckedChangeListener { _, b ->
                        alsoDownloadAsAudioClicked(b)
                        items.first().videoPreferences.alsoDownloadAsAudio = b
                        calculateAdjustAudioChanges()
                    }
                }

                val adjustAudioDialog = MaterialAlertDialogBuilder(context)
                    .setTitle(context.getString(R.string.audio))
                    .setView(adjustAudioView)
                    .setIcon(R.drawable.ic_music)
                    .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }

                adjustAudioDialog.show()
            }
            adjustAudio.isEnabled = items.first().container != "gif"
        }else{
            val adjustAudio = view.findViewById<Chip>(R.id.adjust_audio)
            adjustAudio.isVisible = false
            val removeAudio = view.findViewById<Chip>(R.id.remove_audio)
            removeAudio.isVisible = true
            removeAudio.isChecked = items.all { it.videoPreferences.removeAudio }
            removeAudio.setOnCheckedChangeListener { _, _ ->
                removeAudioClicked(removeAudio.isChecked)
            }
            removeAudio.isEnabled = !items.any { it.container == "gif" }
        }

        val recodeVideo = view.findViewById<Chip>(R.id.recode_video)
        fun calculateRecodeVideoChanges() {
            if (items.size == 1) {
                val count = listOf(items.first().videoPreferences.recodeVideo, items.first().videoPreferences.compatibilityMode)
                recodeVideo.createBadge(context, count.filter { it }.size)
            }
        }
        calculateRecodeVideoChanges()
        recodeVideo.setOnClickListener {
            val adjustVideoView = context.layoutInflater.inflate(R.layout.video_download_preferences_dialog, null)

            val recodeVideoSwitch = adjustVideoView.findViewById<MaterialSwitch>(R.id.recodeVideoSwitch)
            val compatibilityModeSwitch = adjustVideoView.findViewById<MaterialSwitch>(R.id.compatiblityModeSwitch)

            recodeVideoSwitch.apply {
                isChecked = items.all { it.videoPreferences.recodeVideo }
                setOnClickListener { _ ->
                    recodeVideoClicked(isChecked)

                    compatibilityModeSwitch.isChecked = false
                    compatibilityModeClicked(false)
                    recodeVideo.createBadge(context, if (isChecked) 1 else 0)
                }
            }

            compatibilityModeSwitch.apply {
                isChecked = items.first().videoPreferences.compatibilityMode
                setOnClickListener { _ ->
                    compatibilityModeClicked(isChecked)

                    recodeVideoSwitch.isChecked = false
                    recodeVideoClicked(false)
                    recodeVideo.createBadge(context, if (isChecked) 1 else 0)
                }
            }

            val adjustVideoDialog = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.recode_video))
                .setView(adjustVideoView)
                .setIcon(R.drawable.baseline_video_metadata)
                .setNegativeButton(context.resources.getString(R.string.ok)) { _: DialogInterface?, _: Int -> }

            adjustVideoDialog.show()
        }
        recodeVideo.isEnabled = items.first().container != "gif" && items.first().videoPreferences.cropValues.isBlank()


        val adjustLiveStream = view.findViewById<Chip>(R.id.adjust_live_stream)
        fun calculateLiveStreamChanges() {
            if (items.size == 1) {
                val count = listOf(items.first().videoPreferences.waitForVideoMinutes > 0, items.first().videoPreferences.liveFromStart)
                adjustLiveStream.createBadge(context, count.filter { it }.size)
            }
        }
        calculateLiveStreamChanges()
        if (items.size == 1) {
            adjustLiveStream.setOnClickListener {
                val adjustLiveStreamView = context.layoutInflater.inflate(R.layout.livestream_download_preferences_dialog, null)
                val liveFromStartSwitch = adjustLiveStreamView.findViewById<MaterialSwitch>(R.id.live_from_start)
                val waitForVideoSwitch = adjustLiveStreamView.findViewById<MaterialSwitch>(R.id.wait_for_video)
                val waitForVideoSettings = adjustLiveStreamView.findViewById<View>(R.id.wait_for_video_settings)

                val waitEveryNr = adjustLiveStreamView.findViewById<TextInputLayout>(R.id.every_nr).editText!!

                val item = items.first()

                item.videoPreferences.waitForVideoMinutes.apply {
                    if(this > 0) {
                        waitEveryNr.setText(this.toString())
                    }
                }

                waitEveryNr.doOnTextChanged { text, start, before, count ->
                    var number = 1
                    kotlin.runCatching {
                        number = Integer.parseInt(waitEveryNr.text.toString())
                    }

                    waitForVideo(true, number)
                }

                liveFromStartSwitch.setOnCheckedChangeListener { compoundButton, b ->
                    liveFromStart(b)
                    items.forEach { it.videoPreferences.liveFromStart = b }
                    calculateLiveStreamChanges()
                }

                waitForVideoSwitch.setOnCheckedChangeListener { compoundButton, b ->
                    waitForVideoSettings.isVisible = b

                    var number = 1
                    kotlin.runCatching {
                        number = Integer.parseInt(waitEveryNr.text.toString())
                    }

                    waitForVideo(b, number)
                    items.forEach { it.videoPreferences.waitForVideoMinutes = if (b) number else 0 }
                    calculateLiveStreamChanges()
                }

                liveFromStartSwitch.isChecked = item.videoPreferences.liveFromStart
                waitForVideoSwitch.isChecked = item.videoPreferences.waitForVideoMinutes > 0
                waitForVideoSettings.isVisible = waitForVideoSwitch.isChecked

                val adjustLiveStreamDialog = MaterialAlertDialogBuilder(context)
                    .setTitle(context.getString(R.string.live_stream))
                    .setView(adjustLiveStreamView)
                    .setIcon(R.drawable.baseline_live_tv_24)
                    .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }

                adjustLiveStreamDialog.show()
            }
        }else {
            adjustLiveStream.isVisible = false
        }

        val sponsorBlock = view.findViewById<Chip>(R.id.sponsorblock_filters)
        sponsorBlock.isEnabled = sharedPreferences.getBoolean("use_sponsorblock", false)
        // YTindir: SponsorBlock is back as a setting (off by default); its chip only when it is on
        sponsorBlock.isVisible = sponsorBlock.isEnabled
        if (items.size == 1 && sponsorBlock.isEnabled) {
            sponsorBlock.createBadge(context, items.first().videoPreferences.sponsorBlockFilters.filter { it.isNotBlank() }.size)
        }
        sponsorBlock!!.setOnClickListener {
            val item = items.first()
            //same as cutting, the preview needs a video that is known
            if (sponsorBlockClicked != null && items.size == 1 && item.url.isYoutubeURL() && item.duration !in listOf("", "-1", "0:00")) {
                sponsorBlockClicked { selected ->
                    sponsorBlock.createBadge(context, selected.size)
                    val values = context.resources.getStringArray(R.array.sponsorblock_settings_values)
                    sponsorBlockItemsSet(values, values.map { it in selected })
                }
                return@setOnClickListener
            }
            val builder = MaterialAlertDialogBuilder(context)
            builder.setTitle(context.getString(R.string.select_sponsorblock_filtering))
            val values = context.resources.getStringArray(R.array.sponsorblock_settings_values)
            val entries = context.resources.getStringArray(R.array.sponsorblock_settings_entries)
            val checkedItems : ArrayList<Boolean> = arrayListOf()
            values.forEach {
                if (items.all{ i -> i.videoPreferences.sponsorBlockFilters.contains(it)}) {
                    checkedItems.add(true)
                }else{
                    checkedItems.add(false)
                }
            }

            builder.setMultiChoiceItems(
                entries,
                checkedItems.toBooleanArray()
            ) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }

            builder.setPositiveButton(
                context.getString(R.string.ok)
            ) { _: DialogInterface?, _: Int ->
                if (items.size == 1) {
                    sponsorBlock.createBadge(context, checkedItems.filter { it }.size)
                }
                sponsorBlockItemsSet(values, checkedItems)
            }

            // handle the negative button of the alert dialog
            builder.setNegativeButton(
                context.getString(R.string.cancel)
            ) { _: DialogInterface?, _: Int -> }

            val dialog = builder.create()
            dialog.show()
        }

        val cut = view.findViewById<Chip>(R.id.cut)
        if (items.size > 1 || items.first().url.isEmpty()) cut.isVisible = false
        else{
            cut.setOnClickListener(null)
            val duration = items[0].duration
            if(duration.isNotEmpty() && duration != "-1" && duration != "0:00"){
                val downloadItem = items[0]
                cut.alpha = 1f
                if (downloadItem.downloadSections.isNotBlank()) cut.createBadge(context, downloadItem.downloadSections.count())
                val cutVideoListener = object : VideoCutListener {

                    override fun onMergeCuts(merge: Boolean) {
                        mergeCutsChanged(merge)
                        if (merge) {
                            items.forEach {
                                it.videoPreferences.addChapters = false
                            }
                        }
                    }

                    override fun onChangeCut(list: List<String>) {
                        cut.createBadge(context, list.size)
                        if (list.isEmpty()){
                            cutValueChanged("")
                        }else{
                            var value = ""
                            list.forEach {
                                value += "$it;"
                            }
                            cutValueChanged(value)

                            items.forEach {
                                it.videoPreferences.splitByChapters = false
                                it.videoPreferences.addChapters = false
                            }
                            calculateAdjustChaptersChangeCount()
                        }

                    }
                }
                cut.setOnClickListener {
                    cutClicked(cutVideoListener)
                }
            }else{
                cut.alpha = 0.3f
                cut.setOnClickListener {
                    cutDisabledClicked()
                }
            }
        }

        val crop = view.findViewById<Chip>(R.id.crop)
        if (items.size > 1 || items.first().url.isEmpty()) crop.isVisible = false
        else{
            crop.setOnClickListener(null)
            val duration = items[0].duration
            if(duration.isNotEmpty() && duration != "-1" && duration != "0:00"){
                val downloadItem = items[0]
                crop.alpha = 1f
                if (downloadItem.videoPreferences.cropValues.isNotBlank()) crop.createBadge(context, 1)
                val cropVideoListener = object : VideoCropListener {

                    override fun onChangeCrop(x: Int, y: Int, w: Int, h: Int, refW: Int, refH: Int) {
                        crop.createBadge(context, 1)
                        cropValueChanged("$x:$y:$w:$h:$refW:$refH")
                    }

                    override fun onClearCrop() {
                        crop.createBadge(context, 0)
                        cropValueChanged("")
                    }
                }
                crop.setOnClickListener {
                    cropClicked(cropVideoListener)
                }
            }else{
                crop.alpha = 0.3f
                crop.setOnClickListener {
                    cropDisabledClicked()
                }
            }
        }

        val filenameTemplate = view.findViewById<Chip>(R.id.filename_template)
        filenameTemplate.setOnClickListener {
            val currentFilename = if (items.size == 1 || items.all { it.customFileNameTemplate == items[0].customFileNameTemplate }){
                items[0].customFileNameTemplate
            }else {
                ""
            }
            val itemContext = if (items.size == 1) items.first() else null
            showFilenameTemplateDialog(context, currentFilename, ytdlpViewModel = ytdlpViewModel, itemContext = itemContext) {
                filenameTemplateSet(it)
            }
        }

        val extraCommands = view.findViewById<Chip>(R.id.extra_commands)
        if (items.size == 1) {
            extraCommands.createBadge(context, if (items.first().extraCommands.isNotBlank()) 1 else 0)
        }
        // YTindir: extra yt-dlp commands are not offered in the download card
        if (YTINDR_EXTRA_COMMANDS && sharedPreferences.getBoolean("use_extra_commands", false)){
            extraCommands.visibility = View.VISIBLE
            extraCommands.setOnClickListener {
                extraCommandsClicked { newExtraCommandString ->
                    items.forEach { it.extraCommands = newExtraCommandString }
                    if (items.size == 1) {
                        extraCommands.createBadge(context, if (newExtraCommandString.isNotBlank()) 1 else 0)
                    }
                }
            }
        }else{
            extraCommands.visibility = View.GONE
        }
    }

    private fun configureMetadataChip(view: View, context: Activity, items: List<DownloadItem>, clicked: ((changed: () -> Unit) -> Unit)?) {
        val chip = view.findViewById<Chip>(R.id.metadata_chip)
        chip.isVisible = clicked != null
        if (clicked == null) return
        fun updateBadge() = chip.createBadge(context, if (items.size > 1) 0 else MetadataTag.tagsOf(items.first())?.size ?: 0)
        updateBadge()
        chip.setOnClickListener { clicked { updateBadge() } }
    }

    fun configureAudio(
        view: View,
        context: Activity,
        ytdlpViewModel: YTDLPViewModel,
        items: List<DownloadItem>,
        embedThumbClicked: (Boolean) -> Unit,
        cropThumbClicked: (Boolean) -> Unit,
        splitByChaptersClicked: (Boolean) -> Unit,
        bitrateSet: (String) -> Unit,
        filenameTemplateSet: (String) -> Unit,
        sponsorBlockItemsSet: (Array<String>, List<Boolean>) -> Unit,
        cutClicked: (VideoCutListener) -> Unit,
        cutDisabledClicked: () -> Unit,
        cutValueChanged: (String) -> Unit,
        mergeCutsChanged: (Boolean) -> Unit,
        extraCommandsClicked: (changed: (newExtraCommandString: String) -> Unit) -> Unit,
        metadataClicked: ((changed: () -> Unit) -> Unit),
        lyricsClicked: ((changed: () -> Unit) -> Unit)? = null,
        lyricsChanged: (() -> Unit)? = null,
        sponsorBlockClicked: ((changed: (Set<String>) -> Unit) -> Unit)? = null
    ){
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        configureMetadataChip(view, context, items, metadataClicked)

        val lyrics = view.findViewById<Chip>(R.id.lyrics)
        fun updateLyricsBadge() {
            if (items.size == 1) {
                val prefs = items.first().audioPreferences
                lyrics.createBadge(context, if (prefs.embedLyrics || prefs.saveLrc) 1 else 0)
            }
        }
        updateLyricsBadge()
        lyrics.setOnClickListener {
            //the preview sheet needs a single item, otherwise just offer the toggles
            if (items.size == 1 && lyricsClicked != null) {
                lyricsClicked { updateLyricsBadge() }
                return@setOnClickListener
            }

            val lyricsView = context.layoutInflater.inflate(R.layout.audio_lyrics_download_preferences_dialog, null)
            val embedLyrics = lyricsView.findViewById<MaterialSwitch>(R.id.embed_lyrics)
            val saveLrc = lyricsView.findViewById<MaterialSwitch>(R.id.save_lrc)
            embedLyrics.isChecked = items.all { it.audioPreferences.embedLyrics }
            saveLrc.isChecked = items.all { it.audioPreferences.saveLrc }
            embedLyrics.setOnClickListener {
                items.forEach { it.audioPreferences.embedLyrics = embedLyrics.isChecked }
                updateLyricsBadge()
                lyricsChanged?.invoke()
            }
            saveLrc.setOnClickListener {
                items.forEach { it.audioPreferences.saveLrc = saveLrc.isChecked }
                updateLyricsBadge()
                lyricsChanged?.invoke()
            }

            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.lyrics))
                .setView(lyricsView)
                .setIcon(R.drawable.ic_lyrics)
                .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }
                .show()
        }

        val adjustThumbnail = view.findViewById<Chip>(R.id.thumbnail)
        fun calculateAdjustThumbnailChangeCount() {
            if (items.size == 1) {
                val firstItem = items.first()
                val count = listOf(
                    firstItem.audioPreferences.embedThumb,
                    firstItem.audioPreferences.cropThumb
                )
                adjustThumbnail.createBadge(context, count.filter { it == true }.size)
            }
        }
        calculateAdjustThumbnailChangeCount()
        adjustThumbnail.setOnClickListener {
            val adjustThumbnailView = context.layoutInflater.inflate(R.layout.audio_thumbnail_download_preferences_dialog, null)
            val embedThumb = adjustThumbnailView.findViewById<MaterialSwitch>(R.id.embed_thumbnail)
            val cropThumb = adjustThumbnailView.findViewById<MaterialSwitch>(R.id.crop_thumbnail)

            embedThumb!!.isChecked = items.all { it.audioPreferences.embedThumb }
            cropThumb.isVisible = embedThumb.isChecked

            embedThumb.setOnClickListener {
                embedThumbClicked(embedThumb.isChecked)
                cropThumb.isVisible = embedThumb.isChecked
                items.forEach { it.audioPreferences.embedThumb = embedThumb.isChecked }
                calculateAdjustThumbnailChangeCount()
            }

            cropThumb!!.isChecked = items.all { it.audioPreferences.cropThumb == true }
            cropThumb.setOnClickListener {
                cropThumbClicked(cropThumb.isChecked)
                items.forEach { it.audioPreferences.cropThumb = cropThumb.isChecked }
                calculateAdjustThumbnailChangeCount()
            }

            val adjustThumbnailDialog = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.thumbnail))
                .setView(adjustThumbnailView)
                .setIcon(R.drawable.ic_image)
                .setNegativeButton(context.resources.getString(R.string.dismiss)) { _: DialogInterface?, _: Int -> }

            adjustThumbnailDialog.show()
        }

        val splitByChapters = view.findViewById<Chip>(R.id.split_by_chapters)
        if (items.size == 1 && items[0].downloadSections.isNotBlank()){
            splitByChapters.isEnabled = false
            splitByChapters.isChecked = false
        }else{
            splitByChapters!!.isChecked = items.all { it.audioPreferences.splitByChapters }
        }

        splitByChapters.setOnClickListener {
            splitByChaptersClicked(splitByChapters.isChecked)
        }

        val bitrate = view.findViewById<Chip>(R.id.audio_bitrate)
        bitrate.apply {
            fun changeLabelText(newVal: String) {
                if(newVal.isBlank()) return
                val t = context.getString(R.string.bitrate) + " (${newVal})"
                text = t
            }

            fun getCurrentBitrate() = if (items.size == 1 || items.all { it.audioPreferences.bitrate == items[0].audioPreferences.bitrate }){
                items[0].audioPreferences.bitrate
            }else {
                ""
            }

            changeLabelText(getCurrentBitrate())

            setOnClickListener {
                showAudioBitrateDialog(context, getCurrentBitrate()) {
                    var newText = context.getString(R.string.bitrate)
                    if (it.isNotBlank()) {
                        newText += " (${it})"
                    }
                    text = newText
                    bitrateSet(it)
                }
            }
        }

        val filenameTemplate = view.findViewById<Chip>(R.id.filename_template)
        filenameTemplate.setOnClickListener {
            val currentFilename = if (items.size == 1 || items.all { it.customFileNameTemplate == items[0].customFileNameTemplate }){
                items[0].customFileNameTemplate
            }else {
                ""
            }
            val itemContext = if (items.size == 1) items.first() else null
            showFilenameTemplateDialog(context, currentFilename, ytdlpViewModel = ytdlpViewModel, itemContext = itemContext) {
                filenameTemplateSet(it)
            }
        }

        val sponsorBlock = view.findViewById<Chip>(R.id.sponsorblock_filters)
        sponsorBlock.isEnabled = sharedPreferences.getBoolean("use_sponsorblock", false)
        // YTindir: SponsorBlock is back as a setting (off by default); its chip only when it is on
        sponsorBlock.isVisible = sponsorBlock.isEnabled
        if (items.size == 1 && sponsorBlock.isEnabled) {
            sponsorBlock.createBadge(context, items.first().audioPreferences.sponsorBlockFilters.filter { it.isNotBlank() }.size)
        }
        sponsorBlock!!.setOnClickListener {
            val item = items.first()
            //same as cutting, the preview needs a video that is known
            if (sponsorBlockClicked != null && items.size == 1 && item.url.isYoutubeURL() && item.duration !in listOf("", "-1", "0:00")) {
                sponsorBlockClicked { selected ->
                    sponsorBlock.createBadge(context, selected.size)
                    val values = context.resources.getStringArray(R.array.sponsorblock_settings_values)
                    sponsorBlockItemsSet(values, values.map { it in selected })
                }
                return@setOnClickListener
            }
            val builder = MaterialAlertDialogBuilder(context)
            builder.setTitle(context.getString(R.string.select_sponsorblock_filtering))
            val values = context.resources.getStringArray(R.array.sponsorblock_settings_values)
            val entries = context.resources.getStringArray(R.array.sponsorblock_settings_entries)
            val checkedItems : ArrayList<Boolean> = arrayListOf()
            values.forEach {
                if (items.all{ i -> i.audioPreferences.sponsorBlockFilters.contains(it)}) {
                    checkedItems.add(true)
                }else{
                    checkedItems.add(false)
                }
            }

            builder.setMultiChoiceItems(
                entries,
                checkedItems.toBooleanArray()
            ) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }

            builder.setPositiveButton(
                context.getString(R.string.ok)
            ) { _: DialogInterface?, _: Int ->
                if (items.size == 1) {
                    sponsorBlock.createBadge(context, checkedItems.filter { it }.size)
                }
                sponsorBlockItemsSet(values, checkedItems)
            }

            // handle the negative button of the alert dialog
            builder.setNegativeButton(
                context.getString(R.string.cancel)
            ) { _: DialogInterface?, _: Int -> }

            val dialog = builder.create()
            dialog.show()
        }

        val cut = view.findViewById<Chip>(R.id.cut)
        if (items.size > 1 || items.first().url.isEmpty()) cut.isVisible = false
        else{
            cut.setOnClickListener(null)
            val downloadItem = items[0]
            val duration = downloadItem.duration
            if (duration.isNotEmpty() && duration != "-1" && duration != "0:00"){
                cut.alpha = 1f
                if (downloadItem.downloadSections.isNotBlank()) {
                    cut.createBadge(context, downloadItem.downloadSections.count())
                }
                val cutVideoListener = object : VideoCutListener {

                    override fun onMergeCuts(merge: Boolean) {
                        mergeCutsChanged(merge)
                    }

                    override fun onChangeCut(list: List<String>) {
                        cut.createBadge(context, list.size)
                        if (list.isEmpty()){
                            cutValueChanged("")

                            splitByChapters.isEnabled = true
                            splitByChapters.isChecked = downloadItem.audioPreferences.splitByChapters
                        }else{
                            var value = ""
                            list.forEach {
                                value += "$it;"
                            }
                            cutValueChanged(value)

                            splitByChapters.isEnabled = false
                            splitByChapters.isChecked = false
                        }
                    }
                }
                cut.setOnClickListener {
                    cutClicked(cutVideoListener)
                }

            }else{
                cut.alpha = 0.3f
                cut.setOnClickListener {
                    cutDisabledClicked()
                }
            }
        }

        val extraCommands = view.findViewById<Chip>(R.id.extra_commands)
        if (items.size == 1) {
            extraCommands.createBadge(context, if (items.first().extraCommands.isNotBlank()) 1 else 0)
        }
        // YTindir: extra yt-dlp commands are not offered in the download card
        if (YTINDR_EXTRA_COMMANDS && sharedPreferences.getBoolean("use_extra_commands", false)){
            extraCommands.visibility = View.VISIBLE
            extraCommands.setOnClickListener {
                extraCommandsClicked { newExtraCommandString ->
                    items.forEach { it.extraCommands = newExtraCommandString }
                    if (items.size == 1) {
                        extraCommands.createBadge(context, if (newExtraCommandString.isNotBlank()) 1 else 0)
                    }
                }
            }
        }else{
            extraCommands.visibility = View.GONE
        }
    }

    fun configureCommand(
        view: View,
        size: Int,
        shortcutCount: Int,
        newTemplateClicked: () -> Unit,
        editSelectedClicked: () -> Unit,
        shortcutClicked: suspend () -> Unit,
    ){
        val newTemplate : Chip = view.findViewById(R.id.newTemplate)
        newTemplate.setOnClickListener {
            newTemplateClicked()
        }

        val editSelected : Chip = view.findViewById(R.id.editSelected)
        editSelected.isEnabled = size == 1
        editSelected.setOnClickListener {
            editSelectedClicked()
        }

        val shortcuts = view.findViewById<View>(R.id.shortcut)
        shortcuts.isEnabled = shortcutCount > 0
        shortcuts.setOnClickListener {
            runBlocking {
                shortcutClicked()
            }
        }
    }

    fun handleNoResults(context: Activity, message: String, url: String? = null, continueAnyway: Boolean = false, continued: () -> Unit, closed: () -> Unit, cookieFetch: () -> Unit, retry: (() -> Unit)? = null) {
        // YTindir: the message scrolls on its own and the actions sit in a compact row below it,
        // so every action stays on screen however long the error is
        val view = context.layoutInflater.inflate(R.layout.dialog_error_result, null)
        // what the error means and what to do, above the error itself
        view.findViewById<TextView>(R.id.error_message).text = ErrorHints.withHint(context, message, url)
        val actions = view.findViewById<ChipGroup>(R.id.error_actions)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.no_results)
            .setView(view)
            .setOnCancelListener { closed() }
            .create()

        fun addAction(text: String, icon: Int, action: () -> Unit) {
            val chip = Chip(context)
            chip.setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Assist))
            chip.text = text
            chip.setChipIconResource(icon)
            chip.isChipIconVisible = true
            chip.setOnClickListener { action() }
            actions.addView(chip)
        }

        addAction(context.getString(R.string.copy_log), R.drawable.ic_copy) {
            val clipboard: ClipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setText(message)
            dialog.dismiss()
        }

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val certificateRelated = message.contains("CERTIFICATE_VERIFY_FAILED", true) || message.contains("certificate verify failed", true)
        if (certificateRelated && retry != null && !prefs.getBoolean("no_check_certificates", false)) {
            addAction(context.getString(R.string.skip_certificate_check_and_retry), R.drawable.baseline_network_locked_24) {
                prefs.edit().putBoolean("no_check_certificates", true).apply()
                dialog.dismiss()
                retry()
            }
        }

        val cookieRelated = message.contains("cookie", true) || message.contains("sign in", true)
        if (cookieRelated && !url.isNullOrBlank()) {
            addAction(context.getString(R.string.get_cookies), R.drawable.baseline_cookie_24) {
                dialog.dismiss()
                cookieFetch()
            }
        }else if (continueAnyway) {
            addAction(context.getString(R.string.continue_anyway), R.drawable.outline_arrow_forward_24) {
                dialog.dismiss()
                continued()
            }
        }

        addAction(context.getString(R.string.cancel), R.drawable.baseline_close_24) {
            dialog.cancel()
        }

        dialog.show()
    }

    fun showErrorDialog(context: Context, it: String){
        val title = context.getString(R.string.errored)

        val errDialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(ErrorHints.withHint(context, it))
            .setPositiveButton(android.R.string.copy) { d:DialogInterface?, _:Int ->
                val clipboard: ClipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setText(it)
                d?.dismiss()
            }

        errDialog.show()
    }

    fun showGenericDeleteDialog(context: Context, itemTitle: String, accepted: () -> Unit){
        val deleteDialog = MaterialAlertDialogBuilder(context)
        deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete) + " \"" + itemTitle + "\"!")
        deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
        deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _: DialogInterface?, _: Int ->
            accepted()
        }
        deleteDialog.show()
    }

    fun showGenericConfirmDialog(context: Context, title: String, content:String, accepted: () -> Unit){
        val deleteDialog = MaterialAlertDialogBuilder(context)
        deleteDialog.setTitle(title)
        deleteDialog.setMessage(content)
        deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
        deleteDialog.setPositiveButton(context.getString(R.string.continue_anyway)) { _: DialogInterface?, _: Int ->
            accepted()
        }
        deleteDialog.show()
    }

    fun showGenericDeleteAllDialog(context: Context, accepted: () -> Unit){
        val deleteDialog = MaterialAlertDialogBuilder(context)
        deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete_multiple_items))
        deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
        deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _: DialogInterface?, _: Int ->
            accepted()
        }
        deleteDialog.show()
    }

    fun showRemoveHistoryItemDialog(item: HistoryItem, context: Activity, delete: (item: HistoryItem, deleteFile: Boolean) -> Unit){
        val deleteFile = booleanArrayOf(false)
        val deleteDialog = MaterialAlertDialogBuilder(context)
        deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete) + " \"" + item.title + "\"!")
        val path = item.downloadPath
        if (path.any { File(it).exists() && it.isNotEmpty() }) {
            deleteDialog.setMultiChoiceItems(
                arrayOf(context.getString(R.string.delete_file_too)),
                booleanArrayOf(false)
            ) { _: DialogInterface?, _: Int, b: Boolean -> deleteFile[0] = b }
        }
        deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
        deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _: DialogInterface?, _: Int ->
            delete(item, deleteFile[0])
        }
        deleteDialog.show()
    }

    @SuppressLint("RestrictedApi")
    fun showFilenameTemplateDialog(context: Activity, currentFilename: String, dialogTitle: String = context.getString(R.string.file_name_template), ytdlpViewModel: YTDLPViewModel? = null, itemContext: DownloadItem? = null, filenameSelected: (f: String) -> Unit){
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(dialogTitle)
        val view = context.layoutInflater.inflate(R.layout.filename_template_dialog, null)
        val textInput = view.findViewById<TextInputLayout>(R.id.filename)
        val editText = view.findViewById<EditText>(R.id.filename_edittext)
        textInput.hint = context.getString(R.string.file_name_template)
        editText.setText(currentFilename)
        editText.setSelection(editText.text.length)
        builder.setView(view)
        builder.setPositiveButton(
            context.getString(R.string.ok)
        ) { _: DialogInterface?, _: Int ->
            filenameSelected(editText.text.toString())
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.cancel)
        ) { _: DialogInterface?, _: Int -> }

        builder.setNeutralButton("?")  { _: DialogInterface?, _: Int ->
            val browserIntent =
                Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yt-dlp/yt-dlp#user-content-outtmpl-postprocess-note"))
            context.startActivity(browserIntent)
        }

        val dialog = builder.create()
        dialog.show()
        val imm = context.getSystemService(AppCompatActivity.INPUT_METHOD_SERVICE) as InputMethodManager
        editText!!.postDelayed({
            editText.requestFocus()
            imm.showSoftInput(editText, 0)
        }, 300)


        val preferences = PreferenceManager.getDefaultSharedPreferences(context)

        val filenameTemplatePresets = setOf(
            NameTemplates.DEFAULT
        )

        val myTemplates = preferences.getStringSet("filename_templates", filenameTemplatePresets)!!.toMutableSet()
        myTemplates.addAll(filenameTemplatePresets)
        val myTemplatesView = view.findViewById<View>(R.id.mytemplates)
        val myTemplatesChipGroup = view.findViewById<ChipGroup>(R.id.filename_personal_chipgroup)

        textInput.setEndIconOnClickListener {
            if (editText.text.isBlank()) return@setEndIconOnClickListener
            val chip = createPersonalFilenameTemplateChip(context, editText.text.toString(), myTemplatesChipGroup,
                onClick = { chip ->
                    if (chip.isChecked){
                        editText.setText(chip.text.toString())
                        val selectionStart = editText.selectionStart
                        editText.setSelection(selectionStart + chip.text.length)
                    }else{
                        editText.setText("")
                    }

                },
                onLongClick = {
                    showGenericDeleteDialog(context, it.text.toString()) {
                        myTemplates.remove(it.text.toString())
                        myTemplatesView.isVisible = myTemplates.isNotEmpty()
                        myTemplatesChipGroup.removeView(it)
                        preferences.edit().putStringSet("filename_templates", myTemplates).apply()
                    }
                }
            )
            chip.isChecked = true
            textInput.endIconDrawable = null
            myTemplates.add(editText.text.toString())
            preferences.edit().putStringSet("filename_templates", myTemplates).apply()
            myTemplatesChipGroup.addView(chip)
            myTemplatesView.isVisible = true
        }

        view.findViewById<MaterialCardView>(R.id.filename_template_preview).isVisible = itemContext != null && ytdlpViewModel != null
        val previewTemplateBtn = view.findViewById<MaterialButton>(R.id.filename_template_preview_btn)
        val previewTemplateLoading = view.findViewById<ProgressBar>(R.id.filename_template_preview_loading)
        val previewTemplateText = view.findViewById<TextView>(R.id.filename_template_preview_text)

        var previewJob: Job? = null;

        previewTemplateBtn.setOnClickListener {
            previewTemplateLoading.isVisible = true
            previewTemplateBtn.isVisible = false

            previewJob = CoroutineScope(Dispatchers.IO).launch {
                val preview = runCatching {
                    ytdlpViewModel!!.getFilenameTemplatePreview(itemContext!!, editText.text.toString())
                }.getOrElse { it.message.orEmpty() }
                if (isActive) {
                    withContext(Dispatchers.Main) {
                        previewTemplateLoading.isVisible = false
                        previewTemplateText.isVisible = true
                        previewTemplateText.text = preview
                    }
                }
            }
        }

        // YTindir: the name the template gives, right away, and the ready-made templates by name
        val exampleText = view.findViewById<TextView>(R.id.filename_example)
        val exampleExtension = itemContext?.container?.takeIf { it.isNotBlank() && it != "Default" && it != context.getString(R.string.defaultValue) }
            ?: if (itemContext?.type == DownloadType.audio) "m4a" else "mp4"
        fun updateExample() {
            val template = editText.text.toString()
            exampleText.isVisible = template.isNotBlank()
            exampleText.text = context.getString(R.string.name_example, NameTemplates.example(context, template, exampleExtension))
        }
        updateExample()
        val presetChips = view.findViewById<ChipGroup>(R.id.filename_preset_chipgroup)
        NameTemplates.presets(context).forEach { (label, template) ->
            val chip = context.layoutInflater.inflate(R.layout.filter_chip, presetChips, false) as Chip
            chip.text = label
            chip.isChecked = editText.text.toString() == template
            chip.setOnClickListener {
                editText.setText(template)
                editText.setSelection(editText.text.length)
                chip.isChecked = true
            }
            presetChips.addView(chip)
        }

        editText.addTextChangedListener(object : TextWatcher {
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateExample()
                presetChips.children.forEach { c -> (c as Chip).isChecked = NameTemplates.presets(context).any { p -> p.first == c.text && p.second == s.toString() } }
                previewTemplateText.isVisible = false
                previewTemplateLoading.isVisible = false
                previewTemplateBtn.isVisible = true
                previewJob?.cancel(CancellationException())
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
        })

        if (currentFilename.isNotBlank() && itemContext != null && ytdlpViewModel != null) {
            previewTemplateBtn.isVisible = true
            previewTemplateBtn.performClick()
        }

        CoroutineScope(Dispatchers.IO).launch {
            //handle personal template chips
            val mychips = mutableListOf<Chip>()
            myTemplates.forEachIndexed { index, s ->
                val chip = createPersonalFilenameTemplateChip(context, s, myTemplatesChipGroup,
                    onClick = { c ->
                        if (c.isChecked){
                            editText.setText(c.text.toString())
                            val selectionStart = editText.selectionStart
                            editText.setSelection(selectionStart + c.text.length)
                        }else{
                            editText.setText("")
                        }
                    },
                    onLongClick = { c ->
                        if (!filenameTemplatePresets.contains(c.text.toString())) {
                            showGenericDeleteDialog(context, c.text.toString()) {
                                myTemplates.remove(c.text.toString())
                                myTemplatesView.isVisible = myTemplates.isNotEmpty()
                                myTemplatesChipGroup.removeView(c)
                                preferences.edit().putStringSet("filename_templates", myTemplates).apply()
                            }
                        }
                    }
                )
                mychips.add(chip)
            }
            //handle suggestion chips
            val chipGroup = view.findViewById<ChipGroup>(R.id.filename_suggested_chipgroup)
            val chips = mutableListOf<Chip>()
            context.getStringArray(R.array.filename_templates).forEachIndexed { index, s ->
                val tmp = context.layoutInflater.inflate(R.layout.filter_chip, chipGroup, false) as Chip
                tmp.text = s.split("___")[0]
                tmp.id = index
                if (Build.VERSION.SDK_INT >= 26){
                    tmp.tooltipText = s.split("___")[1]
                }

                tmp.setOnClickListener {
                    val c = it as Chip
                    val selectionStart = editText.selectionStart
                    editText.text.insert(selectionStart, c.text.toString())
                    editText.setSelection(selectionStart + c.text.length)
                }

                chips.add(tmp)
            }

            withContext(Dispatchers.Main){
                if (mychips.isNotEmpty()){
                    myTemplatesView.isVisible = true
                    mychips.forEach {
                        it.isChecked = editText.text.contains(it.text)
                        myTemplatesChipGroup!!.addView(it)
                    }
                }


                view.findViewById<View>(R.id.suggested).visibility = View.VISIBLE
                chips.forEach {
                    it.isChecked = editText.text.contains(it.text)
                    chipGroup!!.addView(it)
                }

                editText.doOnTextChanged { text, start, before, count ->
                    chips.forEach {
                        it.isChecked = editText.text.contains(it.text)
                    }

                    mychips.forEach {
                        it.isChecked = editText.text.contains(it.text)
                    }

                    if (!myTemplates.contains(editText.text.toString()) && editText.text.isNotBlank()){
                        textInput.endIconDrawable = AppCompatResources.getDrawable(context, R.drawable.ic_plus)
                    }else{
                        textInput.endIconDrawable = null
                    }
                }
            }
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).gravity = Gravity.START
    }

    fun showSelectRangeDialog(context: Activity, itemCount: Int, rangeSelected: (rangeSelected: Pair<Int, Int>) -> Unit) {
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(context.getString(R.string.select_between))
        builder.setMessage(context.getString(R.string.select_between_desc))
        builder.setIcon(R.drawable.baseline_format_list_numbered_24)
        val view = context.layoutInflater.inflate(R.layout.select_range_dialog, null)

        val fromTextInput = view.findViewById<TextInputLayout>(R.id.from_textinput)
        fromTextInput.editText!!.keyListener = DigitsKeyListener.getInstance("0123456789")
        val toTextInput = view.findViewById<TextInputLayout>(R.id.to_textinput)
        toTextInput.editText!!.keyListener = DigitsKeyListener.getInstance("0123456789")


        builder.setView(view)
        builder.setPositiveButton(
            context.getString(R.string.ok)
        ) { _: DialogInterface?, _: Int ->
            val firstIndex = fromTextInput.editText!!.text.toString().toInt() - 1
            val secondIndex = toTextInput.editText!!.text.toString().toInt() - 1

            rangeSelected(Pair(firstIndex,secondIndex))
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.cancel)
        ) { _: DialogInterface?, _: Int -> }

        val dialog = builder.create()
        dialog.show()


        fun checkRanges(start: String, end: String) : Boolean {
            val res: Boolean

            fromTextInput.error = ""
            toTextInput.error = ""

            if (start.isBlank() || end.isBlank()){
                res = false
            }else{
                val startValid = kotlin.runCatching {
                    start.toInt() > 0
                }.getOrElse { false }

                val endValid = kotlin.runCatching {
                    end.toInt() <= itemCount
                }.getOrElse { false }

                if (!startValid) {
                    fromTextInput.error = "Invalid Number"
                }
                if (!endValid) {
                    toTextInput.error = "Invalid Number"
                }

                res = startValid && endValid
            }

            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = res
            return res
        }

        fromTextInput.editText!!.doOnTextChanged { text, _, _, _ ->
            val start = text.toString()
            val end = toTextInput.editText!!.text.toString()
            checkRanges(start, end)
        }

        toTextInput.editText!!.doOnTextChanged { text, _, _, _ ->
            val start = fromTextInput.editText!!.text.toString()
            val end = text.toString()
            checkRanges(start, end)
        }

        fromTextInput.editText!!.setText("1")
        toTextInput.editText!!.setText(itemCount.toString())
    }

    private fun createPersonalFilenameTemplateChip(context: Activity, text: String, myChipGroup: ChipGroup, onClick: (f: Chip) -> Unit, onLongClick: (f: Chip) -> Unit) : Chip {
        val tmp = context.layoutInflater.inflate(R.layout.filter_chip, myChipGroup, false) as Chip
        tmp.text = text
        if (Build.VERSION.SDK_INT >= 26){
            tmp.tooltipText = text
        }

        tmp.setOnClickListener {
            onClick(it as Chip)
        }

        tmp.setOnLongClickListener {
            onLongClick(it as Chip)
            true
        }

        return tmp

    }

    private fun showGeneratedCommand(context: Activity, preferences: SharedPreferences, command: String) {
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(context.getString(R.string.command))
        val view = context.layoutInflater.inflate(R.layout.command_dialog, null)
        view.findViewById<TextView>(R.id.commandText).apply {
            text = command
            isLongClickable = true
            setTextIsSelectable(true)
            enableTextHighlight()
            setPadding(20, 0, 20, 0)
        }

        builder.setView(view)
        builder.setPositiveButton(
            context.getString(android.R.string.copy)
        ) { _: DialogInterface?, _: Int ->
            copyToClipboard(command, context)
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.dismiss)
        ) { _: DialogInterface?, _: Int -> }

        val dialog = builder.create()
        dialog.show()
    }

    private fun showFullTextDialog(context: Activity, txt: String, title: String){
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(title)
        val view = context.layoutInflater.inflate(R.layout.command_dialog, null)
        val text = view.findViewById<TextView>(R.id.commandText)
        text.text = txt
        text.isLongClickable = true
        text.setTextIsSelectable(true)

        builder.setView(view)
        builder.setPositiveButton(
            context.getString(android.R.string.copy)
        ) { _: DialogInterface?, _: Int ->
            copyToClipboard(txt, context)
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.dismiss)
        ) { _: DialogInterface?, _: Int -> }

        val dialog = builder.create()
        dialog.show()
    }


    fun getAlphaAnimator(view: View, alphaTo: Float): Animator {
        return ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, alphaTo)
    }

    fun getScaleXAnimator(view: View, scaleTo: Float): Animator {
        return ObjectAnimator.ofFloat(view, View.SCALE_X, view.scaleX, scaleTo)
    }

    fun getScaleYAnimator(view: View, scaleTo: Float): Animator {
        return ObjectAnimator.ofFloat(view, View.SCALE_Y, view.scaleX, scaleTo)
    }

    fun getElevationAnimator(view: MaterialCardView, @DimenRes elevationTo: Int): Animator {
        val valueFrom = view.cardElevation
        val valueTo = view.context.resources.getDimensionPixelSize(elevationTo).toFloat()

        return ValueAnimator.ofFloat(valueFrom, valueTo).apply {
            addUpdateListener {
                view.cardElevation = it.animatedValue as? Float ?: return@addUpdateListener
            }
        }
    }

    fun openOrShareFiles(context: Activity, paths: List<String>, isOpen: Boolean) {
        if (paths.size <= 1) {
            if (isOpen && paths.isNotEmpty()) {
                FileUtil.openFileIntent(context, paths.first())
            } else {
                FileUtil.shareFileIntent(context, paths)
            }
        } else {
            showPathChooserDialog(context, paths, isOpen)
        }
    }

    private fun showPathChooserDialog(context: Activity, paths: List<String>, isOpen: Boolean) {
        val names = paths.map { File(it).name }.toTypedArray()
        val checked = BooleanArray(paths.size) { !isOpen }
        var selectedIndex = -1

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(if (isOpen) context.getString(R.string.open_file) else context.getString(R.string.share))
            .setNegativeButton(context.getString(R.string.cancel), null)
            .setPositiveButton(context.getString(R.string.ok), null)

        var okButton: Button? = null

        if (isOpen) {
            builder.setSingleChoiceItems(names, -1) { _, which ->
                selectedIndex = which
                okButton?.isEnabled = true
            }
        } else {
            builder.setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
                okButton?.isEnabled = checked.any { it }
            }
            builder.setNeutralButton(context.getString(R.string.toggle_all), null)
        }

        val dialog = builder.create()
        dialog.show()

        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        okButton = ok
        ok.isEnabled = !isOpen
        if (!isOpen) {
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                val newState = checked.any { !it }
                for (i in checked.indices) {
                    checked[i] = newState
                    dialog.listView.setItemChecked(i, newState)
                }
                ok.isEnabled = newState
            }
        }

        ok.setOnClickListener {
            if (isOpen) {
                if (selectedIndex >= 0) FileUtil.openFileIntent(context, paths[selectedIndex])
            } else {
                val selected = paths.filterIndexed { i, _ -> checked[i] }
                if (selected.isNotEmpty()) FileUtil.shareFileIntent(context, selected)
            }
            dialog.dismiss()
        }
    }

    private fun showAddEditCustomYTDLPSource(context: Activity, title: String = "", repo: String = "", created: (title: String, repo: String) -> Unit) {
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(context.getString(R.string.new_source))
        val view = context.layoutInflater.inflate(R.layout.create_ytdlp_sources, null)
        val titleTextInput = view.findViewById<TextInputLayout>(R.id.title_textinput).editText!!
        val repoTextInput = view.findViewById<TextInputLayout>(R.id.repo_textinput).editText!!
        titleTextInput.setText(title)
        repoTextInput.setText(repo)
        builder.setView(view)
        builder.setPositiveButton(context.getString(R.string.add)) { _: DialogInterface?, _: Int ->
            val t = titleTextInput.text.toString()
            val r = repoTextInput.text.toString()
            created(t, r)
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.cancel)
        ) { _: DialogInterface?, _: Int -> }

        val dialog = builder.create()
        dialog.show()

        val createBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        createBtn.isEnabled = titleTextInput.text.toString().isNotBlank() && repoTextInput.text.toString().isNotBlank()
        titleTextInput.doAfterTextChanged {
            createBtn.isEnabled = titleTextInput.text.toString().isNotBlank() && repoTextInput.text.toString().isNotBlank()
        }

        repoTextInput.doAfterTextChanged {
            createBtn.isEnabled = titleTextInput.text.toString().isNotBlank() && repoTextInput.text.toString().isNotBlank()
        }

        val imm = context.getSystemService(AppCompatActivity.INPUT_METHOD_SERVICE) as InputMethodManager
        repoTextInput.postDelayed({
            repoTextInput.requestFocus()
            imm.showSoftInput(repoTextInput, 0)
        }, 300)
    }

    fun showYTDLCustomSourceBottomSheet(context: Activity, preferences: SharedPreferences, selectedSource: (title: String, repo: String) -> Unit) {
        val bottomSheet = BottomSheetDialog(context)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.ytdlp_sources_list)

        val list = kotlin.runCatching {
            preferences.getStringSet("custom_ytdlp_sources", emptySet())!!.toMutableList()
        }.getOrDefault(mutableListOf<String>())

        val parentView = bottomSheet.findViewById<LinearLayout>(R.id.sourcesList)!!

        bottomSheet.findViewById<View>(R.id.add)?.apply {
            setOnClickListener {
                showAddEditCustomYTDLPSource(context) { title, repo ->
                    list.add("${title}___${repo}")
                    preferences.edit().putStringSet("custom_ytdlp_sources", list.toSet()).apply()
                    bottomSheet.dismiss()
                    selectedSource(title, repo)
                }
            }
        }
        val defaultSourceTitles = context.getStringArray(R.array.ytdlp_source)
        val defaultSourceValues = context.getStringArray(R.array.ytdlp_source_values)

        val tmp = list.toMutableList()
        tmp.forEach { s ->
            val arr = s.split("___")
            if (arr.size < 2) return@forEach

            val title = arr[0]
            val source = arr[1]
            val child = LayoutInflater.from(context).inflate(R.layout.custom_ytdlp_source, null)
            child.findViewById<MaterialCardView>(R.id.sampleCustomSource).setOnClickListener {
                bottomSheet.dismiss()
                selectedSource(title, source)
            }

            child.findViewById<TextView>(R.id.sampleTitle).apply {
                text = title
            }
            child.findViewById<RadioButton>(R.id.sampleRadioBtn).apply {
                isChecked = preferences.getString("ytdlp_source", "nightly") == source
                setOnClickListener {
                    bottomSheet.dismiss()
                    selectedSource(title, source)
                }
            }
            child.findViewById<TextView>(R.id.sampleRepo).text = source
            child.findViewById<View>(R.id.options).apply {
                isVisible = true
                setOnClickListener {
                    val popup = PopupMenu(context, it)
                    popup.menuInflater.inflate(R.menu.custom_ytdlp_source_menu, popup.menu)
                    popup.setOnMenuItemClickListener { m ->
                        when (m.itemId) {
                            R.id.edit -> {
                                popup.dismiss()
                                showAddEditCustomYTDLPSource(context, title, source) { nt, nr ->
                                    child.findViewById<TextView>(R.id.sampleTitle).text = nt
                                    child.findViewById<TextView>(R.id.sampleRepo).text = nr
                                    val index = list.indexOf(s)
                                    list[index] = "${nt}___${nr}"
                                    preferences.edit().putStringSet("custom_ytdlp_sources", list.toSet()).apply()
                                    if (child.findViewById<RadioButton>(R.id.sampleRadioBtn).isChecked) {
                                        selectedSource(nt, nr)
                                    }
                                }
                            }

                            R.id.remove -> {
                                popup.dismiss()
                                showGenericDeleteDialog(context, title) {
                                    list.remove(s)
                                    preferences.edit()
                                        .putStringSet("custom_ytdlp_sources", list.toSet()).apply()
                                    if (child.findViewById<RadioButton>(R.id.sampleRadioBtn).isChecked) {
                                        selectedSource(defaultSourceTitles.first(), defaultSourceValues.first())
                                        bottomSheet.dismiss()
                                    }
                                    parentView.removeView(child)
                                }
                            }
                        }
                        true
                    }
                    popup.show()
                }
            }

            parentView.addView(child)
        }

        bottomSheet.show()
        bottomSheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        bottomSheet.window!!.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    // YTindir: update notices are a card above the navigation (YTDLnis moved them to a home screen dialog)
    fun showNewAppUpdateSnackBar(
        v: GithubRelease,
        context: Activity,
        container: LinearLayout,
        frameLayout: View,
        anchorView: View?,
        layoutInflater: LayoutInflater,
        updateUtil: UpdateUtil,
        lifecycleOwner: LifecycleOwner,
        preferences: SharedPreferences,
        installLauncher: ActivityResultLauncher<Intent>
    ) {
        val customView = layoutInflater.inflate(R.layout.layout_update_snackbar, null)
        customView.findViewById<TextView>(R.id.newVersionTitle).text = context.getString(R.string.version_ready_to_download, v.tag_name)
        val triggerAction = View.OnClickListener {
            container.removeView(customView)
            showNewAppUpdateDialog(v, context, updateUtil, lifecycleOwner, preferences, installLauncher)
        }

        customView.setOnClickListener(triggerAction)
        customView.findViewById<View>(R.id.btn_close_update).setOnClickListener {
            container.removeView(customView)
        }

        container.addView(customView)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun showNewAppUpdateDialog(
        v: GithubRelease,
        context: Activity,
        updateUtil: UpdateUtil,
        lifecycleOwner: LifecycleOwner,
        preferences: SharedPreferences,
        installLauncher: ActivityResultLauncher<Intent>
    ) {
        if (context.isFinishing || context.isDestroyed) return
        var positiveButton: Button? = null
        var negativeButton: Button? = null
        var neutralButton: Button? = null
        var tmpDownloadJob: Job? = null

        val skippedVersions = preferences.getString("skip_updates", "")?.split(",")?.distinct()?.toMutableList() ?: mutableListOf()

        val updateDialog = MaterialAlertDialogBuilder(context)
            .setTitle(v.tag_name)
            .setMessage(v.body)
            .setCancelable(false)
            .setIcon(R.drawable.ic_update_app)
            .setNeutralButton(R.string.ignore){ d: DialogInterface?, _:Int ->
                tmpDownloadJob?.cancel()
                skippedVersions.add(v.tag_name)
                preferences.edit().putString("skip_updates", skippedVersions.joinToString(",")).apply()
                d?.dismiss()
            }
            .setNegativeButton(R.string.cancel) { _: DialogInterface?, _: Int ->
                tmpDownloadJob?.cancel()
            }
            .setPositiveButton(R.string.update, null)
        val view = updateDialog.show()
        val textView = view.findViewById<TextView>(android.R.id.message)
        textView!!.movementMethod = LinkMovementMethod.getInstance()
        val mw = Markwon.builder(context).usePlugin(object: AbstractMarkwonPlugin() {

            override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                builder.linkResolver { view, link ->
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
                    context.startActivity(browserIntent)
                }
            }
        }).build()
        mw.setMarkdown(textView, v.body)

        positiveButton = view.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        negativeButton = view.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
        neutralButton = view.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)

        positiveButton?.setOnClickListener {
            positiveButton.isEnabled = false
            positiveButton.text = "0%"

            val lifecycleScope = lifecycleOwner.lifecycleScope

            tmpDownloadJob = lifecycleScope.launch {
                val fileResp = updateUtil.downloadReleaseApk(v) { progress ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.Main) {
                            positiveButton.text = "$progress%"
                        }
                    }
                }

                fileResp.onFailure {
                    lifecycleScope.launch {
                        withContext(Dispatchers.Main) {
                            view.dismiss()
                            Snackbar.make(
                                context.findViewById(R.id.frame_layout),
                                it.message ?: context.getString(R.string.errored),
                                Snackbar.LENGTH_LONG
                            ).show()
                        }
                    }
                }

                fileResp.onSuccess { file ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.Main) {
                            positiveButton.text = context.getString(R.string.please_wait)
                            negativeButton.isEnabled = false
                            neutralButton.isEnabled = false

                            ApkInstallUtil.installApk(context, file, installLauncher) { result ->
                                result.onSuccess {
                                }.onFailure { f ->
                                    Snackbar.make(context.findViewById(R.id.frame_layout), f.message ?: "", Snackbar.LENGTH_LONG).show()
                                }
                                view.dismiss()
                            }
                        }
                    }
                }
            }
        }
    }

    fun showNewPackageUpdateSnackBar(
        v: PackageBase.PackageRelease,
        packageItem: PackageItem,
        context: Activity,
        container: LinearLayout,
        frameLayout: View,
        anchorView: View?,
        layoutInflater: LayoutInflater,
        lifecycleOwner: LifecycleOwner,
        installLauncher: ActivityResultLauncher<Intent>,
        onResult: (result: Result<Unit>) -> Unit
    ) {
        val customView = layoutInflater.inflate(R.layout.layout_package_update_snackbar, null)
        val triggerAction = View.OnClickListener {
            container.removeView(customView)
            showNewReleaseUpdateDialog(v, packageItem, context, lifecycleOwner, frameLayout, anchorView, installLauncher, onResult)
        }

        customView.setOnClickListener(triggerAction)
        customView.findViewById<View>(R.id.btn_close_update).setOnClickListener {
            container.removeView(customView)
        }
        customView.findViewById<TextView>(R.id.newVersionTitle).text = context.getString(R.string.package_version_ready_to_download, packageItem.title, v.tag_name)

        container.addView(customView)
    }

    fun showNewReleaseUpdateDialog(
        item: PackageBase.PackageRelease,
        packageItem: PackageItem,
        context: Activity,
        lifecycleOwner: LifecycleOwner,
        activityView: View,
        snackbarAnchorView: View?,
        installLauncher: ActivityResultLauncher<Intent>,
        onResult: (result: Result<Unit>) -> Unit
    ) {
        var tmpDownloadJob : Job? = null

        var positiveButton: Button? = null
        var negativeButton: Button? = null

        val updateDialog = MaterialAlertDialogBuilder(context)
            .setTitle("${item.tag_name} (${FileUtil.convertFileSize(item.downloadSize)})")
            .setMessage(item.body)
            .setIcon(R.drawable.ic_update_app)
            .setCancelable(false)
            .setNegativeButton(context.getString(R.string.cancel)) { _: DialogInterface?, _: Int ->
                tmpDownloadJob?.cancel()
            }
            .setPositiveButton(context.getString(R.string.download), null)
        val view = updateDialog.show()
        val textView = view.findViewById<TextView>(android.R.id.message)
        textView!!.movementMethod = LinkMovementMethod.getInstance()
        val mw = Markwon.builder(context).usePlugin(object: AbstractMarkwonPlugin() {

            override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                builder.linkResolver { view, link ->
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
                    context.startActivity(browserIntent)
                }
            }
        }).build()
        mw.setMarkdown(textView, item.body)

        val lifecycleScope = lifecycleOwner.lifecycleScope

        positiveButton = view.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        negativeButton = view.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)

        positiveButton?.setOnClickListener {
            positiveButton.isEnabled = false
            positiveButton.text = "0%"

            tmpDownloadJob = lifecycleScope.launch {
                val instance = packageItem.getInstance()
                val fileResp = instance.downloadReleaseApk(item) { progress ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.Main) {
                            positiveButton.text = "$progress%"
                        }
                    }
                }

                fileResp.onFailure {
                    lifecycleScope.launch {
                        withContext(Dispatchers.Main) {
                            view.dismiss()
                            val snackbar = Snackbar.make(activityView, it.message ?: context.getString(R.string.errored), Snackbar.LENGTH_LONG)
                            snackbar.anchorView = snackbarAnchorView
                            snackbar.show()
                        }
                    }
                }

                fileResp.onSuccess { file ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.Main) {
                            positiveButton.text = context.getString(R.string.please_wait)
                            negativeButton.isEnabled = false

                            ApkInstallUtil.installApk(context, file, installLauncher) { result ->
                                onResult(result)
                                view.dismiss()
                            }
                        }
                    }
                }
            }
        }
    }


    fun showObserveSourceDetailsCard(
        item: ObserveSourcesItem,
        context: Activity,
        onCheckNow: () -> Unit,
        onPauseResume: () -> Unit,
        onEdit: () -> Unit,
        onDelete: () -> Unit,
        onReScanFromScratch: () -> Unit,
        onSkipBacklog: () -> Unit,
        onUnskipIgnored: () -> Unit,
    ) {
        val bottomSheet = BottomSheetDialog(context)
        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        bottomSheet.setContentView(R.layout.observe_sources_details_bottom_sheet)

        bottomSheet.findViewById<TextView>(R.id.bottom_sheet_title)?.text = item.name.ifEmpty { item.url }
        bottomSheet.findViewById<TextView>(R.id.bottom_sheet_link)?.apply {
            text = item.url
            setOnClickListener { openLinkIntent(context, item.url) }
            setOnLongClickListener { copyLinkToClipBoard(context, item.url); true }
        }

        // status chip
        val status = bottomSheet.findViewById<Chip>(R.id.status_chip)
        when (item.displayStatus()) {
            Extensions.ObserveSourceDisplayStatus.ACTIVE -> {
                val c = Calendar.getInstance().apply { timeInMillis = item.calculateNextTimeForObserving() }
                val next = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy - HHmm"), Locale.getDefault()).format(c.timeInMillis)
                status?.text = "${item.scheduleSummary(context)} · $next"
                status?.setChipIconResource(R.drawable.baseline_loop_24)
            }
            Extensions.ObserveSourceDisplayStatus.PAUSED -> {
                status?.text = context.getString(R.string.paused)
                status?.setChipIconResource(R.drawable.exomedia_ic_pause_white)
            }
            Extensions.ObserveSourceDisplayStatus.FINISHED -> {
                status?.text = context.resources.getQuantityString(R.plurals.finished_runs, item.runCount, item.runCount)
                status?.setChipIconResource(R.drawable.ic_check)
            }
        }

        // stat chips (tap processed/skipped -> view the link list)
        bottomSheet.findViewById<Chip>(R.id.runs_chip)?.text =
            context.getString(R.string.observe_runs_chip, item.runCount)
        bottomSheet.findViewById<Chip>(R.id.processed_chip)?.apply {
            text = context.getString(R.string.observe_processed_chip, item.alreadyProcessedLinks.size)
            isClickable = item.alreadyProcessedLinks.isNotEmpty()
            setOnClickListener {
                showFullTextDialog(context, item.alreadyProcessedLinks.joinToString("\n"), context.getString(R.string.observe_processed_chip, item.alreadyProcessedLinks.size))
            }
        }
        bottomSheet.findViewById<Chip>(R.id.skipped_chip)?.apply {
            text = context.getString(R.string.observe_skipped_chip, item.ignoredLinks.size)
            isVisible = item.ignoredLinks.isNotEmpty()
            setOnClickListener {
                showFullTextDialog(context, item.ignoredLinks.joinToString("\n"), context.getString(R.string.observe_skipped_chip, item.ignoredLinks.size))
            }
        }

        // check now (FAB)
        bottomSheet.findViewById<FloatingActionButton>(R.id.check_now_fab)?.setOnClickListener {
            onCheckNow(); bottomSheet.dismiss()
        }

        // pause / resume
        bottomSheet.findViewById<FloatingActionButton>(R.id.pause_resume_fab)?.apply {
            if (item.displayStatus() == Extensions.ObserveSourceDisplayStatus.ACTIVE) {
                setImageResource(R.drawable.exomedia_ic_pause_white)
            } else {
                setImageResource(R.drawable.exomedia_ic_play_arrow_white)
            }
            setOnClickListener { onPauseResume(); bottomSheet.dismiss() }
        }

        bottomSheet.findViewById<Button>(R.id.edit_button)?.setOnClickListener { onEdit(); bottomSheet.dismiss() }
        bottomSheet.findViewById<Button>(R.id.delete_button)?.setOnClickListener {
            showGenericDeleteDialog(context, item.name) { onDelete(); bottomSheet.dismiss() }
        }

        bottomSheet.findViewById<Button>(R.id.settings_button)?.setOnClickListener {

            val settingsSheet = BottomSheetDialog(context)
            settingsSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
            settingsSheet.setContentView(R.layout.observe_sources_settings_sheet)

            // reset-state actions (all confirmed)
            settingsSheet.findViewById<Button>(R.id.rescan_button)?.setOnClickListener {
                showGenericConfirmDialog(context, context.getString(R.string.rescan_from_scratch), context.getString(R.string.rescan_from_scratch_desc)) {
                    onReScanFromScratch(); settingsSheet.dismiss()
                }
            }
            settingsSheet.findViewById<Button>(R.id.skip_backlog_button)?.setOnClickListener {
                showGenericConfirmDialog(context, context.getString(R.string.skip_backlog), context.getString(R.string.skip_backlog_desc)) {
                    onSkipBacklog(); settingsSheet.dismiss()
                }
            }
            settingsSheet.findViewById<Button>(R.id.unskip_button)?.apply {
                isVisible = item.ignoredLinks.isNotEmpty()
                setOnClickListener {
                    showGenericConfirmDialog(context, context.getString(R.string.unskip_ignored), context.getString(R.string.unskip_ignored_desc)) {
                        onUnskipIgnored(); settingsSheet.dismiss()
                    }
                }
            }


            val displayMetrics = DisplayMetrics()
            context.windowManager.defaultDisplay.getMetrics(displayMetrics)
            settingsSheet.behavior.peekHeight = displayMetrics.heightPixels
            settingsSheet.show()

        }

        bottomSheet.show()
        val displayMetrics = DisplayMetrics()
        context.windowManager.defaultDisplay.getMetrics(displayMetrics)
        bottomSheet.behavior.peekHeight = displayMetrics.heightPixels
        bottomSheet.window!!.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun showDownloadDelayDialog(context: Activity, sharedPreferences: SharedPreferences, rangeSelected: (rangeSelected: Pair<Float, Float>) -> Unit, resetSelected: () -> Unit) {
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(context.getString(R.string.download_delay))
        builder.setMessage(context.getString(R.string.download_delay_summary))
        builder.setIcon(R.drawable.baseline_timer_24)
        val view = context.layoutInflater.inflate(R.layout.download_delay_preference_dialog, null)

        val downloadDelay = sharedPreferences.getString("download_delay", "0-0")!!
        val minDelay = downloadDelay.split("-")[0]
        val maxDelay = downloadDelay.split("-")[1]

        val fromTextInput = view.findViewById<TextInputLayout>(R.id.from_textinput_layout)
        fromTextInput.editText!!.keyListener = DigitsKeyListener.getInstance("0123456789.")

        val toTextInput = view.findViewById<TextInputLayout>(R.id.to_textinput_layout)
        toTextInput.editText!!.keyListener = DigitsKeyListener.getInstance("0123456789.")


        builder.setView(view)
        builder.setPositiveButton(
            context.getString(R.string.ok)
        ) { _: DialogInterface?, _: Int ->
            val firstIndex = fromTextInput.editText!!.text.toString().toFloat()
            val secondIndex = toTextInput.editText!!.text.toString().toFloat()

            rangeSelected(Pair(firstIndex,secondIndex))
        }

        // handle the negative button of the alert dialog
        builder.setNegativeButton(
            context.getString(R.string.cancel)
        ) { _: DialogInterface?, _: Int -> }

        builder.setNeutralButton(
            context.getString(R.string.reset)
        ) { _: DialogInterface?, _: Int ->
            resetSelected()
        }

        val dialog = builder.create()
        dialog.show()


        fun checkRanges(start: String, end: String) : Boolean {
            val res: Boolean

            fromTextInput.error = ""
            toTextInput.error = ""

            if (start.isBlank() || end.isBlank()){
                res = false
            }else{
                val startValid = kotlin.runCatching {
                    start.toFloat() >= 0f
                }.getOrElse { false }

                val endValid = kotlin.runCatching {
                    end.toFloat() >= start.toFloat()
                }.getOrElse { false }

                if (!startValid) {
                    fromTextInput.error = "Invalid Number"
                }
                if (!endValid) {
                    toTextInput.error = "Invalid Number"
                }

                res = startValid && endValid
            }

            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = res
            return res
        }

        fromTextInput.editText!!.doOnTextChanged { text, _, _, _ ->
            val start = text.toString()
            val end = toTextInput.editText!!.text.toString()
            checkRanges(start, end)
        }

        toTextInput.editText!!.doOnTextChanged { text, _, _, _ ->
            val start = fromTextInput.editText!!.text.toString()
            val end = text.toString()
            checkRanges(start, end)
        }

        fromTextInput.editText!!.setText(minDelay)
        toTextInput.editText!!.setText(maxDelay)
    }

    fun showChooseInstallerAppDialog(context: Activity, appIdSelected: (appId: String) -> Unit) {
        val builder = MaterialAlertDialogBuilder(context)
        builder.setTitle(context.getString(R.string.choose_installer_app))
        builder.setIcon(R.drawable.baseline_install_mobile_24)
        val view = context.layoutInflater.inflate(R.layout.choose_installer_app_dialog, null)

        data class ExternalInstallerApp(
            val appName: String,
            val packageName: String,
            val icon: Drawable
        )

        lateinit var alertDialog: AlertDialog

        val installersList = mutableListOf<ExternalInstallerApp>()
        val packageManager = context.packageManager
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("content://dummy"), "application/vnd.android.package-archive")
        }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
        } else {
            0
        }

        val resolveInfoList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(intent, flags as PackageManager.ResolveInfoFlags)
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }

        for (resolveInfo in resolveInfoList) {
            val activityInfo = resolveInfo.activityInfo ?: continue
            val appPackageName = activityInfo.packageName

            // Exclude your own app from the list of external options
            if (appPackageName == context.packageName) continue

            val appName = resolveInfo.loadLabel(packageManager).toString()
            val appIcon = resolveInfo.loadIcon(packageManager)

            installersList.add(
                ExternalInstallerApp(
                    appName = appName,
                    packageName = appPackageName,
                    icon = appIcon
                )
            )
        }

        val finalList = installersList.distinctBy { it.packageName }.sortedBy { it.appName }
        if (finalList.isEmpty()) {
            return
        }

        finalList.forEach { app ->
            val card = context.layoutInflater.inflate(R.layout.installer_app_card, null)
            card.findViewById<TextView>(R.id.app_name).text = app.appName
            card.findViewById<ShapeableImageView>(R.id.app_icon).setImageDrawable(app.icon)

            card.setOnClickListener {
                appIdSelected(app.packageName)
                alertDialog.dismiss()
            }

            (view as LinearLayout).addView(card)
        }

        builder.setView(view)
        alertDialog = builder.create()
        alertDialog.show()
    }

    fun setupRecentDownloadPaths(saveDir: TextInputLayout, onPathSelected: (String) -> Unit) {
        val context = saveDir.context

        val currentPath = saveDir.editText?.text?.toString()
        val paths = FileUtil.getRecentDownloadPaths(context).filter { FileUtil.formatPath(it) != currentPath }
        if (paths.isEmpty()) return

        saveDir.endIconMode = TextInputLayout.END_ICON_CUSTOM
        saveDir.endIconDrawable = AppCompatResources.getDrawable(context, R.drawable.ic_history)
        saveDir.endIconContentDescription = context.getString(R.string.recent_folders)
        saveDir.setEndIconOnClickListener {
            val paths = FileUtil.getRecentDownloadPaths(context)
            val current = saveDir.editText?.text?.toString()
            val checked = paths.indexOfFirst { FileUtil.formatPath(it) == current }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.recent_folders)
                .setSingleChoiceItems(paths.map { FileUtil.formatPath(it) }.toTypedArray(), checked) { dialog, i ->
                    if (i != checked) onPathSelected(paths[i])
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    /**
     * YTindir: a tap on the download card's folder line: the folders of the last downloads, with "Choose a
     * folder" for another one. With no other folder used yet the phone's folder picker opens directly.
     */
    fun pickDownloadFolder(context: Context, currentPath: String, onPathSelected: (String) -> Unit, openPicker: () -> Unit) {
        val current = FileUtil.formatPath(currentPath)
        val paths = FileUtil.getRecentDownloadPaths(context)
        if (paths.none { FileUtil.formatPath(it) != current }) {
            openPicker()
            return
        }
        val checked = paths.indexOfFirst { FileUtil.formatPath(it) == current }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.recent_folders)
            .setSingleChoiceItems(paths.map { FileUtil.formatPath(it) }.toTypedArray(), checked) { dialog, i ->
                if (i != checked) onPathSelected(paths[i])
                dialog.dismiss()
            }
            .setPositiveButton(R.string.choose_folder) { _, _ -> openPicker() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
