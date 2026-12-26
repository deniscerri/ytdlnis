package com.deniscerri.ytdl.ui.more

import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.util.GroupedListUtil
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.ui.more.terminal.TerminalActivity
import com.deniscerri.ytdl.util.NavbarUtil
import com.deniscerri.ytdl.util.ProxyUtil
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import kotlin.system.exitProcess

class MoreFragment : Fragment() {
    private lateinit var mainSharedPreferences: SharedPreferences
    private lateinit var mainSharedPreferencesEditor: SharedPreferences.Editor
    private lateinit var terminal: TextView
    private lateinit var logs: TextView
    private lateinit var commandTemplates: TextView
    private lateinit var downloadQueue: TextView
    private lateinit var downloads: TextView
    private lateinit var cookies: TextView
    private lateinit var observeSources: TextView
    private lateinit var terminateApp: TextView
    private lateinit var settings: TextView
    private lateinit var proxyContainer: View
    private lateinit var proxySubtitle: TextView
    private lateinit var proxySwitch: MaterialSwitch
    private var isUpdatingProxySwitch = false
    private lateinit var mainActivity: MainActivity
    private lateinit var downloadViewModel: DownloadViewModel
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        mainActivity = activity as MainActivity
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        return inflater.inflate(R.layout.fragment_more, container, false)
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        mainSharedPreferences =  PreferenceManager.getDefaultSharedPreferences(requireContext())
        mainSharedPreferencesEditor = mainSharedPreferences.edit()
        terminal = view.findViewById(R.id.terminal)
        logs = view.findViewById(R.id.logs)
        commandTemplates = view.findViewById(R.id.command_templates)
        downloads = view.findViewById(R.id.downloads)
        downloadQueue = view.findViewById(R.id.download_queue)
        cookies = view.findViewById(R.id.cookies)
        observeSources = view.findViewById(R.id.observe_sources)
        terminateApp = view.findViewById(R.id.terminate)
        settings = view.findViewById(R.id.settings)
        proxyContainer = view.findViewById(R.id.proxy_container)
        proxySubtitle = view.findViewById(R.id.proxy_subtitle)
        proxySwitch = view.findViewById(R.id.proxy_switch)

        val appIcon = view.findViewById<ImageView>(R.id.app_icon)
        if (mainSharedPreferences.getString("theme_accent", "blue") == "Default" && Build.VERSION.SDK_INT >= 32) {
            appIcon.backgroundTintList = MaterialColors.getColorStateList(requireContext(), R.attr.colorPrimary, ContextCompat.getColorStateList(requireContext(), R.color.icon_fg)!!)
        } else {
            appIcon.backgroundTintList = null
        }

        var showingTerminal = false
        var showingDownloads = false
        var showingDownloadQueue = false

        NavbarUtil.getNavBarItems(requireContext()).apply {
            showingTerminal = any { n -> n.itemId == R.id.terminalActivity && n.isVisible }
            showingDownloads = any { n -> n.itemId == R.id.historyFragment && n.isVisible }
            showingDownloadQueue = any { n -> n.itemId == R.id.downloadQueueMainFragment && n.isVisible }
        }

        terminal.isVisible = !showingTerminal
        downloads.isVisible = !showingDownloads
        downloadQueue.isVisible = !showingDownloadQueue
        GroupedListUtil.applyToViews(listOf(terminal, logs, commandTemplates, downloads, downloadQueue, cookies, observeSources, terminateApp))
        GroupedListUtil.applyToViews(listOf(proxyContainer))
        GroupedListUtil.applyToViews(listOf(settings))

        terminal.setOnClickListener {
            val intent = Intent(context, TerminalActivity::class.java)
            startActivity(intent)
        }

        logs.setOnClickListener {
            findNavController().navigate(R.id.downloadLogListFragment)
        }

        commandTemplates.setOnClickListener {
            findNavController().navigate(R.id.commandTemplatesFragment)
        }

        downloads.setOnClickListener {
            findNavController().navigate(R.id.historyFragment)
        }

        downloadQueue.setOnClickListener {
            findNavController().navigate(R.id.downloadQueueMainFragment)
        }

        cookies.setOnClickListener {
            findNavController().navigate(R.id.cookiesFragment)
        }

        observeSources.setOnClickListener {
            findNavController().navigate(R.id.observeSourcesFragment)
        }

        terminateApp.setOnClickListener {
            showTerminateConfirmationDialog()
        }
        terminateApp.setOnLongClickListener {
            showTerminateConfirmationDialog(skipPreference = true)
            true
        }

        proxyContainer.setOnClickListener {
            showProxyPresetsDialog()
        }

        proxySwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingProxySwitch) return@setOnCheckedChangeListener
            val applied = ProxyUtil.setEnabled(mainSharedPreferences, isChecked)
            if (!applied && isChecked) {
                updateProxyRow()
                showAddProxyPresetDialog()
            } else {
                updateProxyRow()
            }
        }

        updateProxyRow()

        settings.setOnClickListener {
            val intent = Intent(context, SettingsActivity::class.java)
            startActivity(intent)
        }

    }

    override fun onResume() {
        super.onResume()
        if (::mainSharedPreferences.isInitialized) {
            updateProxyRow()
        }
    }

    private fun updateProxyRow() {
        val enabled = ProxyUtil.isEnabled(mainSharedPreferences)
        val activePreset = ProxyUtil.getActivePreset(mainSharedPreferences)
        isUpdatingProxySwitch = true
        proxySwitch.isChecked = enabled
        isUpdatingProxySwitch = false

        proxySubtitle.text = when {
            activePreset == null -> getString(R.string.proxy_tap_to_configure)
            enabled -> {
                if (activePreset.name == activePreset.url) activePreset.url
                else "${activePreset.name} • ${activePreset.url}"
            }
            else -> getString(R.string.proxy_off_preset, activePreset.name)
        }
    }

    private fun showProxyPresetsDialog() {
        val presets = ProxyUtil.getPresets(mainSharedPreferences)
        if (presets.isEmpty()) {
            showAddProxyPresetDialog()
            return
        }

        val activeUrl = ProxyUtil.getActiveUrl(mainSharedPreferences)
        var selectedIndex = presets.indexOfFirst { it.url == activeUrl }.coerceAtLeast(0)
        val labels = presets.map { preset ->
            if (preset.name == preset.url) preset.url else "${preset.name}\n${preset.url}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.proxy_presets)
            .setSingleChoiceItems(labels, selectedIndex) { dialog, which ->
                selectedIndex = which
                ProxyUtil.selectPreset(mainSharedPreferences, presets[which].url, enable = true)
                updateProxyRow()
                dialog.dismiss()
            }
            .setPositiveButton(R.string.add) { _, _ ->
                showAddProxyPresetDialog()
            }
            .setNeutralButton(R.string.proxy_remove) { _, _ ->
                presets.getOrNull(selectedIndex)?.let {
                    ProxyUtil.removePreset(mainSharedPreferences, it.url)
                    updateProxyRow()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAddProxyPresetDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_proxy_preset, null)
        val nameInput = dialogView.findViewById<TextInputEditText>(R.id.proxy_preset_name)
        val urlLayout = dialogView.findViewById<TextInputLayout>(R.id.proxy_preset_url_layout)
        val urlInput = dialogView.findViewById<TextInputEditText>(R.id.proxy_preset_url)

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.proxy_add_preset)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.add, null)
            .show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = urlInput.text?.toString()?.trim().orEmpty()
            if (url.isBlank()) {
                urlLayout.error = getString(R.string.proxy_url_required)
                return@setOnClickListener
            }
            urlLayout.error = null
            val name = nameInput.text?.toString()?.trim().orEmpty()
            ProxyUtil.addOrUpdatePreset(mainSharedPreferences, name, url, activate = true)
            updateProxyRow()
            dialog.dismiss()
        }
    }

    fun showTerminateConfirmationDialog(skipPreference: Boolean = false) {
        val shouldAskToTerminate = mainSharedPreferences.getBoolean("ask_terminate_app", true)
        if (!shouldAskToTerminate && !skipPreference) {
            terminateApp.isEnabled = false
            terminateApp()
            return
        }

        var doNotShowAgainFinalState = !shouldAskToTerminate

        lateinit var dialog: AlertDialog
        val terminateDialog = MaterialAlertDialogBuilder(requireContext())
        terminateDialog.setTitle(getString(R.string.kill_app))
        val dialogView = layoutInflater.inflate(R.layout.dialog_terminate_app, null)
        val checkbox = dialogView.findViewById<CheckBox>(R.id.doNotShowAgain)
        terminateDialog.setView(dialogView)

        checkbox.isChecked = doNotShowAgainFinalState
        checkbox.setOnCheckedChangeListener { _, isChecked ->
            doNotShowAgainFinalState = isChecked
        }

        terminateDialog.setNegativeButton(getString(R.string.cancel)) { dialogInterface, _ ->
            dialogInterface.cancel()
        }

        terminateDialog.setPositiveButton(getString(R.string.ok), null)
        dialog = terminateDialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.setCanceledOnTouchOutside(false)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            mainSharedPreferencesEditor.putBoolean("ask_terminate_app", !doNotShowAgainFinalState).commit()
            terminateApp()
        }
    }

    fun terminateApp() {
        lifecycleScope.launch {
            downloadViewModel.pauseAllDownloads()
            mainActivity.finishAndRemoveTask()
            mainActivity.finishAffinity()
            exitProcess(0)
        }
    }

    companion object {
        const val TAG = "MoreFragment"
    }

}