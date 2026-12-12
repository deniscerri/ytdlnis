package com.deniscerri.ytdl.ui.more.settings.gallery

import android.os.Bundle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.more.settings.BaseSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.SettingsRegistry

class GallerySettingsFragment : BaseSettingsFragment() {
    override val title: Int = R.string.gallery

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.gallery_preferences, rootKey)
        SettingsRegistry.bindFragment(this, R.xml.gallery_preferences)
    }
}
