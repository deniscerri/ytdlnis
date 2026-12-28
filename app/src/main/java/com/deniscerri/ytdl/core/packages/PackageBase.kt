package com.deniscerri.ytdl.core.packages

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.ZipUtils
import com.deniscerri.ytdl.database.models.GithubReleaseAsset
import com.deniscerri.ytdl.util.FileUtil
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.io.FileUtils
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

abstract class PackageBase {
    protected abstract val executableName: String      // e.g., "ffmpeg"
    protected abstract val packageFolderName: String      // e.g., "ffmpeg"
    protected abstract val bundledZipName: String   // e.g., "libffmpeg.zip.so"
    protected abstract val canUninstall: Boolean   // set false if library is essential
    protected abstract val githubRepo: String  // e.g deniscerri/ytdlnis-packages
    protected abstract val githubPackageName: String  // e.g ffmpeg
    abstract val apkPackage: String // e.g. com.deniscerri.ytdl.ffmpeg
    fun getInstance(): PackageBase = this

    abstract val bundledVersion: String?
    var downloadedVersion: String? = null

    @Serializable
    data class PackageRelease(
        @SerializedName(value = "tag_name")
        var tag_name: String,
        @SerialName("published_at")
        val published_at: String,
        @SerializedName(value = "assets")
        var assets: List<GithubReleaseAsset>,
        @SerializedName(value = "body")
        val body: String,
        var version: String = "",
        var downloadSize: Long = 0,
        var isInstalled: Boolean = false,
        var isBundled: Boolean = false,
        var oldVersion: Boolean = false
    )

    data class PackageLocation(
        val binDir: File,
        val ldDir: File,
        val executable: File,
        val isDownloaded: Boolean, // the active copy is the downloaded package
        val isBundled: Boolean,
        val isAvailable: Boolean,
        val canUninstall: Boolean,
        val hasDownloaded: Boolean = false, // the downloaded package exists, active or not
        val autoUsesDownloaded: Boolean = false // what auto mode (newer version wins) picks
    )

    // Preferences Keys
    private val downloadedVersionKey = "${executableName}_downloaded_ver"
    private val bundledVerKey = "${executableName}_bundled_ver"
    private val activeSourceKey = "${executableName}_active_source" // "downloaded" / "bundled", unset = auto

    private val packagesRoot = "packages"
    private val downloadedPackagesRoot = "downloaded_packages"


    lateinit var location: PackageLocation

    /** Command names this package provides, mapped to the binary file name in its bin dir. */
    protected open val commands: Map<String, String> get() = mapOf(executableName to "lib$executableName.so")

    /** The package's commands that exist on this device, resolved to their binaries. */
    fun commandFiles(): Map<String, File> =
        commands.mapValues { File(location.binDir, it.value) }.filterValues { it.exists() }

    companion object {
        val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .build()
        }

        /** Part by part on the digit groups, so v1.10.0 > v1.9.9 and 2025-04-26 works. Blank/null is lowest. */
        fun compareVersions(a: String?, b: String?): Int {
            fun parts(v: String?) = v.orEmpty().split(Regex("\\D+")).mapNotNull { it.toLongOrNull() }
            val pa = parts(a)
            val pb = parts(b)
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val diff = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
                if (diff != 0) return diff
            }
            return 0
        }
    }

    fun init(context: Context) {
        val baseDir = File(context.noBackupFilesDir, RuntimeManager.BASENAME)
        val packageDir = File(baseDir, "$packagesRoot/$packageFolderName")
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        //try init bundled
        val bundledZip = File(context.applicationInfo.nativeLibraryDir, bundledZipName)
        initBundled(context, bundledZip, packageDir)
        if (apkPackage.isNotBlank()) {
            //try init from package apk
            try {
                context.packageManager.getApplicationInfo(apkPackage, 0)
            } catch(e: Exception) {
                null
            }?.apply {
                val apkBundledZip = File(this.nativeLibraryDir, bundledZipName)
                initBundled(context, apkBundledZip, getDownloadedDir(context), packageApkVersion = getDownloadedPackageAppVersion(context))
            }
        }

        location = getLocation(context, baseDir)
        downloadedVersion = if (location.hasDownloaded) {
            getDownloadedPackageAppVersion(context) ?: prefs.getString(downloadedVersionKey, null)
        } else {
            // package gone (maybe uninstalled outside the app), drop the user's choice with it
            prefs.edit {
                remove(activeSourceKey)
                remove(downloadedVersionKey)
            }
            ""
        }
    }

    /** Pick which copy is active. Storing nothing when it matches auto lets a newer bundled version win again later. */
    fun setActiveSource(context: Context, useDownloaded: Boolean) {
        val loc = getOrResolveLocation(context)
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            if (useDownloaded == loc.autoUsesDownloaded) remove(activeSourceKey)
            else putString(activeSourceKey, if (useDownloaded) "downloaded" else "bundled")
        }
    }

    fun clearActiveSource(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit { remove(activeSourceKey) }
    }

    private fun initBundled(context: Context, bundledZip: File, targetDir: File, packageApkVersion: String? = null) {
        if (!bundledZip.exists()) {
            if (packageApkVersion != null) {
                PreferenceManager.getDefaultSharedPreferences(context).edit {
                    putString(downloadedVersionKey, packageApkVersion)
                }
            }
            return
        }

        val currentSize = bundledZip.length().toString()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)

        val bundleVerKey = prefs.getString(bundledVerKey, "")
        val downloadedVerKey = prefs.getString(downloadedVersionKey, "")

        val sizeMismatch = if (packageApkVersion != null) downloadedVerKey != packageApkVersion else bundleVerKey != currentSize

        if (!targetDir.exists() || sizeMismatch) {
            FileUtils.deleteQuietly(targetDir)
            targetDir.mkdirs()
            try {
                ZipUtils.unzip(bundledZip, targetDir)
                prefs.edit {
                    if (packageApkVersion != null) {
                        putString(downloadedVersionKey, packageApkVersion)
                    } else {
                        putString(bundledVerKey, currentSize)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun getDownloadedDir(context: Context) : File {
        val baseDir = File(context.noBackupFilesDir, RuntimeManager.BASENAME)
        return File(baseDir, "$downloadedPackagesRoot/$packageFolderName")
    }

    /**
     * Returns the location set by init, or resolves it directly if init failed or hasn't reached this package yet
     */
    fun getOrResolveLocation(context: Context): PackageLocation {
        if (!::location.isInitialized) {
            location = getLocation(context, File(context.noBackupFilesDir, RuntimeManager.BASENAME))
        }
        return location
    }

    fun getLocation(context: Context, baseDir: File): PackageLocation {
        //downloaded apk location
        var packageBinDir: String? = null
        if (apkPackage.isNotBlank()) {
            try {
                packageBinDir = context.packageManager.getApplicationInfo(apkPackage, 0).nativeLibraryDir
            } catch (e: Exception) {}
        }
        val downloadedBinDir = File(packageBinDir ?: "")
        val downloadedLDDir = getDownloadedDir(context)
        val downloadedExe = File(packageBinDir, "lib$executableName.so")

        //bundled location
        val bundledBinDir = File(context.applicationInfo.nativeLibraryDir)
        val bundledLDDir = File(File(baseDir, packagesRoot), packageFolderName)
        val bundledExe = File(bundledBinDir, "lib$executableName.so")

        val hasDownloaded = downloadedExe.exists()
        val isBundleActive = bundledExe.exists()
        // tie goes to the downloaded package, as before
        val autoUsesDownloaded = hasDownloaded && (!isBundleActive ||
            compareVersions(getDownloadedPackageAppVersion(context), bundledVersion) >= 0)
        val isPackageActive = hasDownloaded && when (PreferenceManager.getDefaultSharedPreferences(context).getString(activeSourceKey, null)) {
            "downloaded" -> true
            "bundled" -> !isBundleActive
            else -> autoUsesDownloaded
        }

        val finalExe: File
        val binDir: File
        val ldDir: File

        if (isPackageActive) {
            finalExe = downloadedExe
            binDir = downloadedBinDir
            ldDir = downloadedLDDir
        } else {
            finalExe = bundledExe
            binDir = bundledBinDir
            ldDir = bundledLDDir
        }

        return PackageLocation(
            binDir = binDir,
            ldDir = ldDir,
            executable = finalExe,
            isDownloaded = isPackageActive,
            isBundled = isBundleActive,
            isPackageActive || isBundleActive,
            canUninstall,
            hasDownloaded,
            autoUsesDownloaded
        )
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag", "Range")
    suspend fun downloadReleaseApk(release: PackageRelease, onProgress: (Long) -> Unit) : Result<File> {
        return withContext(Dispatchers.IO) {
            try {
                File(FileUtil.getDefaultApksPath()).mkdirs()
                val tempApk = File(FileUtil.getDefaultApksPath(), "${packageFolderName}_${release.version.replace(".", "")}.apk")
                val asset = release.assets.first()
                if (tempApk.exists() && tempApk.length() == asset.size) {
                    onProgress(100)
                    return@withContext Result.success(tempApk)
                }
                tempApk.delete()

                val request = Request.Builder()
                    .url(asset.browser_download_url)
                    .build()

                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).mkdirs()
                val response = sharedClient.newCall(request).execute()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Throwable(response.body.string()))
                }

                val body = response.body
                val totalBytes = body.contentLength()
                var bytesDownloaded = 0L

                body.byteStream().use { inputStream ->
                    tempApk.outputStream().use { outputStream ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int

                        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                            if (!isActive) throw CancellationException("Download cancelled by user")

                            outputStream.write(buffer, 0, bytesRead)
                            bytesDownloaded += bytesRead
                            val progress = ((bytesDownloaded * 100) / totalBytes)
                            onProgress(progress)
                        }
                    }
                }

                Result.success(tempApk)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    fun uninstallDownloadedRuntimeDir(context: Context): Result<Unit> {
        return kotlin.runCatching {
            val runtimeDir = getDownloadedDir(context)

            if (runtimeDir.exists()) {
                val deleted = runtimeDir.deleteRecursively()
                if (!deleted) {
                    throw Exception("Failed to delete runtime directory at ${runtimeDir.path}")
                }
            }

            Result.success(Unit)
        }.getOrElse {
            Result.failure(it)
        }
    }

    private fun applyExecutablePermissions(file: File) {
        Runtime.getRuntime().exec(arrayOf("chmod", "-R", "755", file.absolutePath)).waitFor()
    }

    private fun saveState(context: Context, version: String) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit {
            putString(downloadedVersionKey, version)
        }
    }

    suspend fun getReleases() : Result<List<PackageRelease>> {
        if (githubRepo.isEmpty()) return Result.success(listOf())

        val request = Request.Builder()
            .url("https://api.github.com/repos/${githubRepo}/releases")
            .build()

        return withContext(Dispatchers.IO) {
            try {
                val response = sharedClient.newCall(request).execute()
                val jsonString = response.body.string()
                val json = Json { ignoreUnknownKeys = true }
                if (response.isSuccessful && jsonString.isNotEmpty()) {
                    val supportedArch = getArchSuffix()

                    val releases = json.decodeFromString<List<PackageRelease>>(jsonString)
                        .filter {
                            it.tag_name.contains(githubPackageName)
                        }
                        .onEach {
                            // e.g. nodejs-1.0.0-arm64-v8a
                            it.version = it.tag_name.split("-")[1]
                            it.assets = it.assets.filter { a -> a.name.contains(supportedArch) }
                            it.downloadSize = it.assets.first().size
                            it.isInstalled = downloadedVersion == "v${it.version}"
                            it.isBundled = location.isBundled && bundledVersion == "v${it.version}"

                            val latestVersion = listOf(bundledVersion, downloadedVersion).maxWithOrNull(::compareVersions)
                            it.oldVersion = compareVersions(latestVersion, it.version) > 0
                        }

                    Result.success(releases)
                } else {
                    Result.failure(Throwable(JSONObject(jsonString).getString("message")))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    fun getDownloadedPackageAppVersion(context: Context): String? {
        if (apkPackage.isBlank()) return null
        return try {
            val packageManager = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val info = packageManager.getPackageInfo(apkPackage, PackageManager.PackageInfoFlags.of(0))
                "v${info.versionName}"
            } else {
                @Suppress("DEPRECATION")
                val info = packageManager.getPackageInfo(apkPackage, 0)
                "v${info.versionName}"
            }
        } catch (e: PackageManager.NameNotFoundException) {
            null // Package not installed
        }
    }

    fun isPackageAppInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(apkPackage, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }


    fun getArchSuffix(): String {
        val abi = Build.SUPPORTED_ABIS[0]
        return when {
            abi.startsWith("arm64") -> "arm64-v8a"
            abi.startsWith("armeabi") -> "armeabi-v7a"
            abi.startsWith("x86_64") -> "x86_64"
            else -> "arm64-v8a"
        }
    }
}