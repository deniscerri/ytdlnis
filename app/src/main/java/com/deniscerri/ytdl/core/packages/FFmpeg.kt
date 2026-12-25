package com.deniscerri.ytdl.core.packages

import com.deniscerri.ytdl.BuildConfig

object FFmpeg : PackageBase() {
    override val executableName: String get() = "ffmpeg"
    override val packageFolderName: String get() = "ffmpeg"
    override val bundledZipName: String get() = "libffmpeg.zip.so"
    override val canUninstall: Boolean get() = false
    override val bundledVersion: String get() = if (BuildConfig.FLAVOR == "izzy") "v7.0.1" else "v9.0.2"
    override val githubRepo: String  get() = "deniscerri/ytdlnis-packages"
    override val githubPackageName: String get() = "ffmpeg"
    override val apkPackage: String get() = "com.deniscerri.ytdl.ffmpeg"
    override val commands: Map<String, String> get() = super.commands + ("ffprobe" to "libffprobe.so")
}