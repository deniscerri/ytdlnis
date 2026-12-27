package com.deniscerri.ytdl.core

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.models.ExecuteException
import org.apache.commons.io.FileUtils
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL

/** Keeps gallery-dl current by downloading its pure-python wheel from PyPI. */
internal object GalleryDlUpdater {
    private const val API_URL = "https://pypi.org/pypi/gallery-dl/json"
    private const val VERSION_KEY = "galleryDlVersion"
    const val LAST_CHECK_KEY = "gallerydl_last_update_check"

    @Throws(IOException::class, ExecuteException::class)
    fun update(appContext: Context): RuntimeManager.UpdateStatus {
        val preferences = PreferenceManager.getDefaultSharedPreferences(appContext)
        val json = JSONObject(URL(API_URL).readText())
        val newVersion = json.getJSONObject("info").getString("version")
        val wheel = RuntimeManager.galleryDlWheel(appContext)
        if (newVersion == version(appContext) && wheel.exists()) {
            preferences.edit { putLong(LAST_CHECK_KEY, System.currentTimeMillis()) }
            return RuntimeManager.UpdateStatus.ALREADY_UP_TO_DATE
        }

        val urls = json.getJSONArray("urls")
        val wheelUrl = (0 until urls.length()).map { urls.getJSONObject(it) }
            .firstOrNull { it.optString("packagetype") == "bdist_wheel" }
            ?.getString("url") ?: throw ExecuteException("No gallery-dl wheel in release $newVersion")

        val tmp = File.createTempFile("gallery_dl", ".whl", appContext.cacheDir)
        try {
            FileUtils.copyURLToFile(URL(wheelUrl), tmp, 10000, 30000)
            wheel.parentFile?.mkdirs()
            // swap in place only after a full download, so a failed update keeps the old working wheel
            FileUtils.copyFile(tmp, wheel)
        } finally {
            tmp.delete()
        }

        preferences.edit {
            putString(VERSION_KEY, newVersion)
            putLong(LAST_CHECK_KEY, System.currentTimeMillis())
        }
        return RuntimeManager.UpdateStatus.DONE
    }

    fun version(appContext: Context): String? =
        PreferenceManager.getDefaultSharedPreferences(appContext).getString(VERSION_KEY, "")
}
