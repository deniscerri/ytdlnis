package com.deniscerri.ytdl.util

import java.io.File

/**
 * Resolves where temp/part files go: under the configured cache path when it
 * is actually writable, otherwise [fallbackDir] (internal storage).
 *
 * The configured cache path may live on an SD card. It is picked through SAF
 * and converted to a raw filesystem path, but the native yt-dlp/python
 * processes cannot use SAF grants, and an SD card's filesystem may not be
 * directly writable without all-files access. Pointing TMPDIR there
 * unconditionally would break every runtime, so writability is probed with a
 * real file instead of trusting mkdirs()/canWrite() alone.
 */
object TmpDirResolver {

    fun resolve(configuredCachePath: String?, fallbackDir: File): File {
        if (!configuredCachePath.isNullOrBlank()) {
            val tmpDir = File(configuredCachePath, "tmp")
            if (isWritable(tmpDir)) return tmpDir
        }
        fallbackDir.mkdirs()
        return fallbackDir
    }

    private fun isWritable(dir: File): Boolean {
        return try {
            dir.mkdirs()
            if (!dir.isDirectory) return false
            val probe = File.createTempFile(".write-test-", null, dir)
            probe.delete()
            true
        } catch (e: Exception) {
            false
        }
    }
}
