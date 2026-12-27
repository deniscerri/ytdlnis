package com.deniscerri.ytdl.ui.more.settings.advanced.generateyoutubepotokens

import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.work.WorkManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.WebPoTokenServer
import com.deniscerri.ytdl.database.models.YoutubeGeneratePoTokenItem
import com.google.gson.Gson
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GenerateYoutubePoTokensFragment : Fragment() {
    private lateinit var settingsActivity: SettingsActivity
    private lateinit var preferences: SharedPreferences
    private lateinit var workManager: WorkManager

    // only one po token method can be active, turning one on turns the others off
    private var turnOffBgUtils: () -> Unit = {}
    private var turnOffWebViewProvider: () -> Unit = {}

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        settingsActivity = activity as SettingsActivity
        settingsActivity.changeTopAppbarTitle(getString(R.string.generate_potokens))
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        workManager = WorkManager.getInstance(requireContext())
        return inflater.inflate(R.layout.fragment_generate_youtube_po_token, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {

        super.onViewCreated(view, savedInstanceState)
        RuntimeManager.getInstance().assertInit()
        initBGUtils()
        initWebViewProvider()
        initSavedTokens()
    }

    /**
     * YTindir: tokens made with the old generator still count (see YTDLPUtil.setYoutubeExtractorArgs), so they
     * can be turned off here; nothing shows without any
     */
    private fun initSavedTokens() {
        val saved = runCatching {
            Gson().fromJson(preferences.getString("youtube_generated_po_tokens", "[]")!!.ifEmpty { "[]" },
                Array<YoutubeGeneratePoTokenItem>::class.java).toList()
        }.getOrNull().orEmpty()
        val card = requireView().findViewById<View>(R.id.saved_potokens)
        card.isVisible = saved.any { item -> item.poTokens.any { it.token.isNotBlank() } }
        requireView().findViewById<MaterialSwitch>(R.id.saved_potokens_switch).apply {
            isChecked = saved.any { it.enabled }
            jumpDrawablesToCurrentState()
            setOnCheckedChangeListener { _, checked ->
                saved.forEach { it.enabled = checked }
                preferences.edit(commit = true) { putString("youtube_generated_po_tokens", Gson().toJson(saved)) }
            }
        }
    }

    private fun initWebViewProvider() {
        val info = requireView().findViewById<TextView>(R.id.webview_potoken_provider_info)
        requireView().findViewById<MaterialSwitch>(R.id.webview_potoken_provider_switch).apply {
            isChecked = preferences.getBoolean("use_webview_potoken_provider", false)
            info.isVisible = isChecked
            jumpDrawablesToCurrentState()

            setOnCheckedChangeListener { _, checked ->
                preferences.edit(commit = true) {
                    putBoolean("use_webview_potoken_provider", checked)
                }
                info.isVisible = checked
                // started lazily by the next yt-dlp request, only stopping is immediate
                if (checked) {
                    turnOffBgUtils()
                } else {
                    WebPoTokenServer.stop()
                }
            }

            // the checked change listener above handles the rest
            turnOffWebViewProvider = { if (isChecked) isChecked = false }
        }
    }

    private fun initBGUtils() {
        val useBgUtils = preferences.getBoolean("use_bgutils_potoken_generator", false)
        val bgUtilsMethod = preferences.getString("bgutils_potoken_method", "server")


        requireView().findViewById<LinearLayout>(R.id.bgutils_potoken_provider_collapsible).isVisible = useBgUtils

        requireView().findViewById<MaterialSwitch>(R.id.bgutils_potoken_provider_switch).apply {
            this.isChecked = useBgUtils
            val denoIsInstalled = RuntimeManager.getInstance().denoLocation.isAvailable
            val nodeIsInstalled = RuntimeManager.getInstance().nodeLocation.isAvailable

            fun updateState() {
                preferences.edit(commit = true) {
                    putBoolean("use_bgutils_potoken_generator", this@apply.isChecked)
                }
                requireView().findViewById<LinearLayout>(R.id.bgutils_potoken_provider_collapsible).isVisible = this.isChecked
            }

            turnOffBgUtils = {
                if (this.isChecked) {
                    this.isChecked = false
                    updateState()
                    BgUtilsPoTokenGeneratorUtil.stopServer(context)
                }
            }

            this.setOnClickListener {
                if (!denoIsInstalled && !nodeIsInstalled) {
                    this.isChecked = false
                    updateState()
                    Snackbar.make(requireActivity().findViewById(android.R.id.content), context.getString(R.string.please_install_package_or_package, "Deno", "NodeJS"), Snackbar.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                updateState()

                if (!this.isChecked) {
                    BgUtilsPoTokenGeneratorUtil.stopServer(context)
                } else {
                    val builder = MaterialAlertDialogBuilder(context)
                    builder.setTitle("BgUtils POT Provider")
                    builder.setMessage(getString(R.string.bgutils_pot_generation_script_info))
                    builder.setPositiveButton(R.string.ok) { di: DialogInterface?, _: Int ->
                        di?.dismiss()
                        turnOffWebViewProvider()

                        val builder = MaterialAlertDialogBuilder(context)
                        builder.setTitle("BgUtils POT Provider")
                        builder.setMessage(getString(R.string.please_wait))
                        builder.setCancelable(false)

                        val dialog = builder.create()
                        dialog.show()

                        lifecycleScope.launch {
                            val resp = withContext(Dispatchers.IO) {
                                BgUtilsPoTokenGeneratorUtil.runServer(context) { progress ->
                                    lifecycleScope.launch {
                                        withContext(Dispatchers.Main) {
                                            dialog.setMessage(progress)
                                        }
                                    }
                                }
                            }

                            resp.onSuccess {
                                dialog.dismiss()
                            }
                            resp.onFailure { error ->
                                dialog.dismiss()
                                view?.apply {
                                    Snackbar.make(this, error.message ?: "", Snackbar.LENGTH_LONG).show()
                                }
                            }
                        }

                    }
                    builder.setCancelable(false)
                    builder.setNegativeButton(getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int ->
                        this.isChecked = false
                        updateState()
                        dialogInterface.cancel()
                    }

                    val dialog = builder.create()
                    dialog.show()
                }
            }

            val scriptRadio = requireView().findViewById<RadioButton>(R.id.bgutils_pot_script_radio)
            val serverRadio = requireView().findViewById<RadioButton>(R.id.bgutils_pot_server_radio)

            scriptRadio.apply {
                isChecked = bgUtilsMethod == "generation_script" && nodeIsInstalled
                alpha = if (nodeIsInstalled) 1f else 0.3f

                setOnCheckedChangeListener { button, bool ->
                    if (nodeIsInstalled) {
                        preferences.edit(commit = true) {
                            putString("bgutils_potoken_method", "generation_script")
                        }
                        BgUtilsPoTokenGeneratorUtil.stopServer(context)
                    } else {
                        Snackbar.make(requireActivity().findViewById(android.R.id.content), context.getString(R.string.please_install_package, "NodeJS"), Snackbar.LENGTH_SHORT).show()
                        post {
                            serverRadio.performClick()
                        }
                    }
                }
            }

            serverRadio.apply {
                isChecked = bgUtilsMethod == "server"
                setOnClickListener {
                    preferences.edit(commit = true) {
                        putString("bgutils_potoken_method", "server")
                    }
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            BgUtilsPoTokenGeneratorUtil.runServer(context) {}
                        }
                    }
                }
            }
        }

        requireView().findViewById<Button>(R.id.redownload_bgutils).apply {
            this.setOnClickListener {
                val builder = MaterialAlertDialogBuilder(context)
                builder.setTitle("BgUtils POT Provider")
                builder.setMessage(getString(R.string.downloading_update))
                builder.setCancelable(false)

                val dialog = builder.create()
                dialog.show()

                lifecycleScope.launch {
                    val resp = withContext(Dispatchers.IO) {
                        BgUtilsPoTokenGeneratorUtil.downloadFiles(context, runServerAfterwards = bgUtilsMethod == "server") { progress ->
                            lifecycleScope.launch {
                                withContext(Dispatchers.Main) {
                                    dialog.setMessage(progress)
                                }
                            }
                        }
                    }

                    resp.onSuccess {
                        dialog.dismiss()
                    }
                    resp.onFailure { error ->
                        dialog.dismiss()
                        view?.apply {
                            Snackbar.make(this, error.message ?: "", Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }
}
