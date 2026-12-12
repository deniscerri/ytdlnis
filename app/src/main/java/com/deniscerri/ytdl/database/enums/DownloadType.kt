package com.deniscerri.ytdl.database.enums

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.deniscerri.ytdl.R

/** Stored by name, so never rename the constants. Every screen shows a type with these, [smallIcon] being the 16dp list variant. */
enum class DownloadType(@StringRes val label: Int, @DrawableRes val icon: Int, @DrawableRes val smallIcon: Int) {
    auto(R.string.auto, R.drawable.ic_down, R.drawable.ic_down),
    audio(R.string.audio, R.drawable.ic_music, R.drawable.ic_music_formatcard),
    video(R.string.video, R.drawable.ic_video, R.drawable.ic_video_formatcard),
    command(R.string.command, R.drawable.ic_terminal, R.drawable.ic_terminal_formatcard),
    gallery(R.string.gallery, R.drawable.ic_image, R.drawable.ic_image_formatcard)
}
