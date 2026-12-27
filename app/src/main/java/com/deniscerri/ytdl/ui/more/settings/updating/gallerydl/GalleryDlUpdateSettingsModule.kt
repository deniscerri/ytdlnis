package com.deniscerri.ytdl.ui.more.settings.updating.gallerydl

import android.content.Context
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.GalleryDlUpdater
import com.deniscerri.ytdl.ui.more.settings.SettingHost
import com.deniscerri.ytdl.ui.more.settings.SettingModule
import com.deniscerri.ytdl.ui.more.settings.updating.UpdateStatusCardPreference
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


object GalleryDlUpdateSettingsModule : SettingModule {

    override fun bindLogic(pref: Preference, host: SettingHost) {
        val context = pref.context
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)

        when(pref.key) {
            "gallerydl_status_card" -> {
                (pref as UpdateStatusCardPreference).apply {
                    status = restingStatus(context, preferences.getBoolean("auto_update_gallerydl", true))
                    onButtonClick = { checkForUpdates(context, host, this) }
                    refreshDetails(context, this)
                }
            }
            "auto_update_gallerydl" -> {
                pref.setOnPreferenceChangeListener { _, newValue ->
                    (host.findPref("gallerydl_status_card") as? UpdateStatusCardPreference)?.apply {
                        if (status == UpdateStatusCardPreference.Status.UP_TO_DATE || status == UpdateStatusCardPreference.Status.UNKNOWN) {
                            status = restingStatus(context, newValue as Boolean)
                        }
                    }
                    true
                }
            }
        }
    }

    private fun restingStatus(context: Context, autoUpdate: Boolean) =
        if (autoUpdate && !GalleryDlUpdater.version(context).isNullOrBlank()) UpdateStatusCardPreference.Status.UP_TO_DATE
        else UpdateStatusCardPreference.Status.UNKNOWN

    private fun refreshDetails(context: Context, card: UpdateStatusCardPreference) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        card.version = GalleryDlUpdater.version(context).takeUnless { it.isNullOrBlank() }
            ?: context.getString(R.string.gallery_dl_not_installed)
        card.detail = UpdateStatusCardPreference.buildDetail(context, preferences.getLong(GalleryDlUpdater.LAST_CHECK_KEY, 0L))
    }

    private fun checkForUpdates(context: Context, host: SettingHost, card: UpdateStatusCardPreference) {
        host.hostLifecycleOwner.lifecycleScope.launch {
            card.status = UpdateStatusCardPreference.Status.CHECKING

            withContext(Dispatchers.IO) { runCatching { GalleryDlUpdater.update(context) } }
                .onSuccess { card.status = UpdateStatusCardPreference.Status.UP_TO_DATE }
                .onFailure {
                    card.status = UpdateStatusCardPreference.Status.ERROR
                    val view = host.hostView
                    if (view != null && view.isAttachedToWindow) {
                        Snackbar.make(view, it.message ?: context.getString(R.string.errored), Snackbar.LENGTH_LONG).show()
                    }
                }

            refreshDetails(context, card)
        }
    }
}
