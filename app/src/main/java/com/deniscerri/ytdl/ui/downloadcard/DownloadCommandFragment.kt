package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.CommandTemplate
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.CommandTemplateViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.util.Extensions.enableTextHighlight
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.util.UiUtil.populateCommandCard
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputLayout
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadCommandFragment(private val resultItem: ResultItem? = null, private var currentDownloadItem: DownloadItem? = null, private var url: String = "") : Fragment(), GUISync {
    private var fragmentView: View? = null
    private var activity: Activity? = null
    private lateinit var downloadViewModel : DownloadViewModel
    private lateinit var commandTemplateViewModel : CommandTemplateViewModel
    private lateinit var saveDir : TextInputLayout
    private lateinit var freeSpace : TextView
    private lateinit var preferences: SharedPreferences
    private lateinit var shownFields: List<String>

    override lateinit var downloadItem: DownloadItem
    override val isReady get() = ::downloadItem.isInitialized
    private val engine = resultItem?.engine ?: currentDownloadItem?.engine ?: Engine.ytdlp

    @SuppressLint("RestrictedApi")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        fragmentView = inflater.inflate(R.layout.fragment_download_command, container, false)
        activity = getActivity()
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        commandTemplateViewModel = ViewModelProvider(this)[CommandTemplateViewModel::class.java]
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        shownFields = preferences.getStringSet("modify_download_card", requireContext().resources.getStringArray(R.array.modify_download_card_values).toSet())!!.toList()
        return fragmentView
    }


    @SuppressLint("SetTextI18n")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        lifecycleScope.launch {
            downloadItem = withContext(Dispatchers.IO){
                if (currentDownloadItem != null){
                    currentDownloadItem?.apply {
                        if (type != DownloadType.command){
                            type = DownloadType.command
                        }
                    }

                    val string = Gson().toJson(currentDownloadItem, DownloadItem::class.java)
                    Gson().fromJson(string, DownloadItem::class.java)
                }else{
                    downloadViewModel.createDownloadItemFromResult(resultItem, url, DownloadType.command)
                }
            }

            preferences.edit().putString(engine.lastCommandKey, downloadItem.format.format_note).apply()

            if (!Patterns.WEB_URL.matcher(downloadItem.url).matches() && downloadItem.url.endsWith(".txt")){
                downloadItem.format = downloadViewModel.generateCommandFormat(CommandTemplate(0,"txt", "${if (engine == Engine.gallerydl) "-i" else "-a"} \"${downloadItem.url}\"", useAsExtraCommand = false, useAsExtraCommandAudio = false, useAsExtraCommandVideo = false, useAsExtraCommandDataFetching = false))
                downloadItem.url = ""
            }

            try {
                val templates : MutableList<CommandTemplate> = withContext(Dispatchers.IO){
                    commandTemplateViewModel.getAll(engine).toMutableList()
                }

                val chosenCommandView = view.findViewById<TextInputLayout>(R.id.content)
                chosenCommandView.editText?.setText(downloadItem.format.format_note)
                chosenCommandView.editText?.enableTextHighlight()
                chosenCommandView.endIconDrawable = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_delete_all)
                chosenCommandView.editText!!.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun afterTextChanged(p0: Editable?) {
                        view.findViewById<MaterialCardView>(R.id.command_card).alpha = 0.3f
                        if (p0!!.isNotEmpty()){
                            chosenCommandView.endIconDrawable = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_delete_all)
                        }else{
                            chosenCommandView.endIconDrawable = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_clipboard)
                        }
                        downloadItem.format = Format(
                            "Custom",
                            "",
                            "",
                            "",
                            "",
                            0,
                            p0.toString()
                        )
                        preferences.edit().putString(engine.lastCommandKey, p0.toString()).apply()
                    }
                })

                chosenCommandView.editText!!.setSelection(chosenCommandView.editText!!.text.length)
                chosenCommandView.setEndIconOnClickListener {
                    if(chosenCommandView.editText!!.text.isEmpty()){
                        val clipboard: ClipboardManager =
                            requireContext().getSystemService(AppCompatActivity.CLIPBOARD_SERVICE) as ClipboardManager
                        chosenCommandView.editText!!.setText(clipboard.primaryClip?.getItemAt(0)?.text)
                    }else{
                        chosenCommandView.editText!!.setText("")
                    }
                }

                val commandTemplateCard = view.findViewById<MaterialCardView>(R.id.command_card)
                runCatching {
                    commandTemplateCard.setOnClickListener {
                        lifecycleScope.launch {
                            UiUtil.showCommandTemplates(requireActivity(), commandTemplateViewModel, engine = engine){
                                chosenCommandView.editText!!.text.clear()
                                it.forEach { c ->
                                    chosenCommandView.editText!!.text.insert(chosenCommandView.editText!!.selectionStart, "${c.content} ")
                                }
                                populateCommandCard(commandTemplateCard, it.first())

                                downloadItem.format = Format(
                                    it.first().title,
                                    "",
                                    "",
                                    "",
                                    "",
                                    0,
                                    it.joinToString(" ") { c -> c.content }
                                )
                                preferences.edit().putString(engine.lastCommandKey, downloadItem.format.format_note).apply()
                            }
                        }


                    }
                    val existingTemplate = withContext(Dispatchers.IO){
                        templates.firstOrNull { it.content.replace("^ +|\n| +$".toRegex(), " ") == downloadItem.format.format_note.trim() }
                    }
                    populateCommandCard(commandTemplateCard,existingTemplate ?: templates.first())
                    if (downloadItem.url.isEmpty() || existingTemplate == null){
                        commandTemplateCard.alpha = 0.3f
                    }
                }.onFailure {
                    commandTemplateCard.visibility = View.GONE
                    view.findViewById<Chip>(R.id.editSelected).isEnabled = false
                    view.findViewById<TextView>(R.id.command_txt).visibility = View.GONE
                }

                saveDir = view.findViewById(R.id.outputPath)
                saveDir.editText!!.setText(
                    FileUtil.formatPath(downloadItem.downloadPath)
                )
                saveDir.editText!!.isFocusable = false
                saveDir.editText!!.isClickable = true
                saveDir.editText!!.setOnClickListener {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    commandPathResultLauncher.launch(intent)
                }
                UiUtil.setupRecentDownloadPaths(saveDir) { setDownloadPath(it) }

                freeSpace = view.findViewById(R.id.freespace)
                val free = FileUtil.convertFileSize(
                    File(FileUtil.formatPath(downloadItem.downloadPath)).freeSpace)
                freeSpace.text = String.format( getString(R.string.freespace) + ": " + free)
                if (free == "?") freeSpace.visibility = View.GONE

                val shortcutCount = withContext(Dispatchers.IO){
                    commandTemplateViewModel.getTotalShortcutNumber()
                }


                view.findViewById<LinearLayout>(R.id.adjust).apply {
                    visibility = if (shownFields.contains("adjust_templates")) View.VISIBLE else View.GONE
                    if (isVisible){
                        UiUtil.configureCommand(
                            view,
                            if (downloadItem.url.isEmpty()) 0 else 1,
                            shortcutCount,
                            newTemplateClicked = {
                                UiUtil.showCommandTemplateCreationOrUpdatingSheet(
                                    null, requireActivity(), viewLifecycleOwner, commandTemplateViewModel,
                                    newTemplate = {
                                        templates.add(it)
                                        chosenCommandView.editText!!.setText(it.content)
                                        downloadItem.format = Format(
                                            it.title,
                                            "",
                                            "",
                                            "",
                                            "",
                                            0,
                                            it.content
                                        )
                                        preferences.edit().putString(engine.lastCommandKey, it.content).apply()
                                        commandTemplateCard.visibility = View.VISIBLE
                                        view.findViewById<TextView>(R.id.command_txt).visibility = View.VISIBLE
                                        view.findViewById<Chip>(R.id.editSelected).isEnabled = true
                                        populateCommandCard(commandTemplateCard, it)
                                    },
                                    dismissed = {},
                                    defaultEngine = engine
                                )
                            },
                            editSelectedClicked =
                            {
                                var current = templates.find { it.id == commandTemplateCard.tag }
                                if (current == null) current =
                                    CommandTemplate(
                                        0,
                                        "",
                                        chosenCommandView.editText!!.text.toString(),
                                        useAsExtraCommand = false, useAsExtraCommandAudio = false, useAsExtraCommandVideo = false, useAsExtraCommandDataFetching = false,
                                        engine = engine
                                    )
                                UiUtil.showCommandTemplateCreationOrUpdatingSheet(
                                    current, requireActivity(), viewLifecycleOwner, commandTemplateViewModel,
                                    newTemplate = {
                                        templates.add(it)
                                        chosenCommandView.editText!!.setText(it.content)
                                        populateCommandCard(commandTemplateCard, it)
                                        downloadItem.format = Format(
                                            it.title,
                                            "",
                                            "",
                                            "",
                                            "",
                                            0,
                                            it.content
                                        )
                                        preferences.edit().putString(engine.lastCommandKey, it.content).apply()
                                    },
                                    dismissed = {}
                                )
                            },
                            shortcutClicked = {
                                UiUtil.showShortcuts(requireActivity(), commandTemplateViewModel,
                                    itemSelected = {
                                        val selectionStart = chosenCommandView.editText!!.selectionStart
                                        chosenCommandView.editText!!.text.insert(selectionStart, it)
                                        chosenCommandView.editText!!.setSelection(selectionStart + it.length)
                                        preferences.edit().putString(engine.lastCommandKey,  downloadItem.format.format_note).apply()
                                    },
                                    itemRemoved = {removed ->
                                        chosenCommandView.editText!!.setText(chosenCommandView.editText!!.text.replace("(${
                                            Regex.escape(
                                                removed
                                            )
                                        })(?!.*\\1)".toRegex(), "").trimEnd())
                                        downloadItem.format.format_note = chosenCommandView.editText!!.text.toString().trimEnd()
                                        preferences.edit().putString(engine.lastCommandKey,
                                            chosenCommandView.editText!!.text.toString().trimEnd()).apply()
                                    })
                            }
                        )
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }


    private var commandPathResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let {
                activity?.contentResolver?.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            setDownloadPath(result.data?.data.toString())
        }
    }

    private fun setDownloadPath(path: String) {
        downloadItem.downloadPath = path
        saveDir.editText?.setText(FileUtil.formatPath(path), TextView.BufferType.EDITABLE)

        freeSpace.text = String.format(getString(R.string.freespace) + ": " + FileUtil.convertFileSize(
            File(FileUtil.formatPath(downloadItem.downloadPath)).freeSpace
        ))
    }

    override fun updateTitleAuthor(t: String, a: String) {
        downloadItem.title = t
        downloadItem.author = a
    }

    override fun updateUI(res: ResultItem?) {
    }
}