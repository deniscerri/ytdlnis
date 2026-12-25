package com.deniscerri.ytdl.util

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.util.DisplayMetrics
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.CommandTemplate
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.GalleryDlData
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.database.models.matchingUrl
import com.deniscerri.ytdl.database.models.parseData
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.repository.ResultRepository
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.google.gson.Gson

/**
 * Builds download items from the user's preferences, for either engine. Shared by the UI and the download worker,
 * so both agree on what an item for an engine looks like. Calls the database: use it off the main thread.
 */
class DownloadItemUtil(private val context: Context) {
    private val sharedPreferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val commandTemplateDao = DBManager.getInstance(context).commandTemplateDao
    private val formatUtil = FormatUtil(context)
    private val galleryDlUtil by lazy { GalleryDlUtil(context) }
    private val resources: Resources = Resources(context.assets, DisplayMetrics(), Configuration(context.resources.configuration).apply {
        setLocale(LocaleUtil.currentLocale())
    })

    private val urlsForAudioType = listOf(
        "music",
        "audio",
        "soundcloud"
    )

    private val extraCommandTemplates by lazy {
        if (!sharedPreferences.getBoolean("use_extra_commands", false)) emptyMap()
        else mapOf(
            DownloadType.audio to commandTemplateDao.getAllTemplatesAsExtraCommandsForAudio(),
            DownloadType.video to commandTemplateDao.getAllTemplatesAsExtraCommandsForVideo(),
            DownloadType.gallery to commandTemplateDao.getAllTemplatesAsExtraCommandsForGallery()
        )
    }

    /** The extra command templates the user applies to every [type] download of [url]. */
    fun extraCommands(type: DownloadType, url: String): String =
        extraCommandTemplates[type].orEmpty().matchingUrl(url).joinToString(" ") { it.content }

    fun getDownloadType(t: DownloadType? = null, url: String) : DownloadType {
        var type = t

        if (type == null){
            val preferredDownloadType = sharedPreferences.getString("preferred_download_type", DownloadType.auto.toString())
            type = if (sharedPreferences.getBoolean("remember_download_type", false)){
                DownloadType.valueOf(sharedPreferences.getString("last_used_download_type",
                    preferredDownloadType)!!)
            }else{
                DownloadType.valueOf(preferredDownloadType!!)
            }
        }

        return when(type){
            DownloadType.auto -> {
                if (urlsForAudioType.any { url.contains(it) }){
                    DownloadType.audio
                }else{
                    DownloadType.video
                }
            }

            else -> type
        }
    }

    fun createDownloadItemFromResult(result: ResultItem?, url: String = "", givenType: DownloadType) : DownloadItem {
        val resultItem = result ?: createEmptyResultItem(url)

        val embedSubs = sharedPreferences.getBoolean("embed_subtitles", false)
        val saveSubs = sharedPreferences.getBoolean("write_subtitles", false)
        val saveAutoSubs = sharedPreferences.getBoolean("write_auto_subtitles", false)
        val burnSubs = sharedPreferences.getBoolean("burn_subtitles", false)
        val recodeVideo = sharedPreferences.getBoolean("recode_video", false)
        val compatibilityMode = sharedPreferences.getBoolean("compatible_video", false)
        val removeAudio = sharedPreferences.getBoolean("remove_audio", false)
        val alsoDownloadAudio = sharedPreferences.getBoolean("also_download_audio", false)
        val addChapters = sharedPreferences.getBoolean("add_chapters", false)
        val saveThumb = sharedPreferences.getBoolean("write_thumbnail", false)
        val embedThumb = sharedPreferences.getBoolean("embed_thumbnail", false)
        val videoEmbedThumb = sharedPreferences.getBoolean("video_embed_thumbnail", false)
        val cropThumb = sharedPreferences.getBoolean("crop_thumbnail", false)

        val engine = resultItem.engine
        var type = getDownloadType(givenType, resultItem.url)
        if (type !in engine.downloadTypes) type = engine.defaultType
        if (type == DownloadType.command && commandTemplateDao.getTotalNumber(engine) == 0) type = engine.defaultType

        var customFileNameTemplate = when(type) {
            DownloadType.audio -> sharedPreferences.getString("file_name_template_audio", "%(uploader).30B - %(title).170B")!!
            DownloadType.video -> sharedPreferences.getString("file_name_template", "%(uploader).30B - %(title).170B")!!
            else -> ""
        }
        customFileNameTemplate = applySubdirectoryPreferences(customFileNameTemplate)

        val downloadPath = when(type){
            DownloadType.audio -> sharedPreferences.getString("music_path", FileUtil.getDefaultAudioPath())
            DownloadType.video -> sharedPreferences.getString("video_path",  FileUtil.getDefaultVideoPath())
            DownloadType.gallery -> sharedPreferences.getString("gallery_path", FileUtil.getDefaultGalleryPath())
            else -> sharedPreferences.getString("command_path", FileUtil.getDefaultCommandPath())
        }

        val container = when(type){
            DownloadType.audio -> sharedPreferences.getString("audio_format", "")
            else -> sharedPreferences.getString("video_format", "")
        }


        val sponsorblock = sharedPreferences.getStringSet("sponsorblock_filters", emptySet())
        val bitrate = sharedPreferences.getString("audio_bitrate", "")

        val audioPreferences = AudioPreferences(
            embedThumb, cropThumb,false, ArrayList(sponsorblock!!), bitrate!!,
            embedLyrics = sharedPreferences.getBoolean("embed_lyrics", false),
            saveLrc = sharedPreferences.getBoolean("save_lrc", false)
        )


        val preferredAudioFormats = getPreferredAudioFormats(resultItem.formats)
        val subsLanguages = sharedPreferences.getString("subs_lang", ".*-orig")!!

        val videoPreferences = VideoPreferences(
            embedSubs,
            addChapters, false,
            ArrayList(sponsorblock),
            saveSubs,
            saveAutoSubs,
            burnSubs,
            subsLanguages,
            audioFormatIDs = preferredAudioFormats,
            recodeVideo = recodeVideo,
            compatibilityMode = compatibilityMode,
            embedThumbnail = videoEmbedThumb,
            removeAudio = removeAudio,
            alsoDownloadAsAudio = alsoDownloadAudio
        )

        return DownloadItem(0,
            resultItem.url,
            resultItem.title,
            resultItem.author,
            resultItem.thumb,
            resultItem.duration,
            type,
            getFormat(resultItem.formats, type, resultItem.url, engine = engine),
            container!!,
            "",
            resultItem.formats.toMutableList(),
            downloadPath!!, resultItem.website,
            "",
            if (resultItem.playlistTitle == ResultRepository.YTDLNIS_SEARCH) "" else resultItem.playlistTitle,
            audioPreferences,
            videoPreferences,
            extraCommands(type, resultItem.url),
            customFileNameTemplate,
            saveThumb,
            DownloadRepository.Status.Queued.toString(),
            0,
            null,
            playlistURL = resultItem.playlistURL,
            playlistIndex = resultItem.playlistIndex,
            incognito = sharedPreferences.getBoolean("incognito", false),
            availableSubtitles = resultItem.availableSubtitles,
            engine = engine,
            engineOptions = if (engine != Engine.gallerydl) null else galleryDlUtil.defaultOptions().apply {
                // only a complete file list gives a real count; a truncated preview leaves progress open-ended
                expectedFiles = (resultItem.parseData() as? GalleryDlData)?.takeIf { !it.truncated }?.files
                    ?.count { fileTypes.isEmpty() || it.type in fileTypes } ?: 0
            }
        )
    }

    /**
     * [item] rebuilt for [engine], with the type, format, paths and options that engine gives a new download,
     * keeping what belongs to the download itself: its link, details, row, log and schedule.
     */
    fun switchEngine(item: DownloadItem, engine: Engine): DownloadItem =
        createDownloadItemFromResult(createResultItemFromDownload(item, engine), givenType = getDownloadType(url = item.url)).apply {
            id = item.id
            status = item.status
            downloadStartTime = item.downloadStartTime
            logID = item.logID
            incognito = item.incognito
        }

    fun createResultItemFromDownload(downloadItem: DownloadItem, engine: Engine = downloadItem.engine) : ResultItem {
        return ResultItem(
            0,
            downloadItem.url,
            downloadItem.title,
            downloadItem.author,
            downloadItem.duration,
            downloadItem.thumb,
            downloadItem.website,
            downloadItem.playlistTitle,
            downloadItem.allFormats,
            "",
            arrayListOf(),
            downloadItem.playlistURL,
            downloadItem.playlistIndex,
            System.currentTimeMillis(),
            engine = engine
        )
    }

    fun createEmptyResultItem(url: String, engine: Engine = Engine.preferred(sharedPreferences)) : ResultItem {
        return ResultItem(
            0,
            url,
            "",
            "",
            "",
            "",
            "",
            "",
            arrayListOf(),
            "",
            arrayListOf(),
            "",
            null,
            System.currentTimeMillis(),
            engine = engine
        )
    }

    //pass for video download for audio format sorter, so that it wont apply certain preferences that should be only for audio downloads
    fun getFormat(formats: List<Format>, type: DownloadType, url: String? = null, forVideoDownload: Boolean = false, downloadItemContext: DownloadItem? = null, engine: Engine = Engine.ytdlp) : Format {
        when(type) {
            // gallery-dl picks files, not formats
            DownloadType.gallery -> return Format()
            DownloadType.audio -> {
                return cloneFormat (
                    try {
                        val theFormats = formats.filter { it.vcodec.isBlank() || it.vcodec == "none" }.ifEmpty {
                            formatUtil.getGenericAudioFormats(resources).sortedByDescending { it.filesize }
                        }
                        FormatUtil(context).sortAudioFormats(theFormats, forVideoDownload).first()
                    }catch (e: Exception){
                        formatUtil.getGenericAudioFormats(resources).first()
                    }
                )

            }
            DownloadType.video -> {
                return cloneFormat(
                    try {
                        val theFormats = formats.filter { it.vcodec.isNotBlank() && it.vcodec != "none" }.ifEmpty {
                            formatUtil.getGenericVideoFormats(resources).sortedByDescending { it.filesize }
                        }

                        FormatUtil(context).sortVideoFormats(theFormats, downloadItemContext).first()
                    }catch (e: Exception){
                        formatUtil.getGenericVideoFormats(resources).first()
                    }
                )
            }
            else -> {
                val preferredCommandTemplates = commandTemplateDao.getPreferredCommandTemplates(engine)
                var template : CommandTemplate? = null
                if (url != null) {
                    template = preferredCommandTemplates.firstOrNull { it.urlRegex.isEmpty() || it.urlRegex.any { u ->
                        Regex(u).containsMatchIn(url)
                    } }
                }

                if (template == null) {
                    template = commandTemplateDao.getFirst(engine)
                }
                return generateCommandFormat(
                    template ?: CommandTemplate(
                        0,
                        "",
                        sharedPreferences.getString(engine.lastCommandKey, "") ?: "",
                        useAsExtraCommand = false,
                        useAsExtraCommandAudio = false,
                        useAsExtraCommandVideo = false,
                        useAsExtraCommandDataFetching = false
                    )
                )
            }
        }
    }

    private fun cloneFormat(item: Format) : Format {
        val string = Gson().toJson(item, Format::class.java)
        return Gson().fromJson(string, Format::class.java)
    }

    fun getPreferredAudioFormats(formats: List<Format>) : ArrayList<String>{
        val preferredAudioFormats = arrayListOf<String>()
        val audioFormatIDPreference = sharedPreferences.getString("format_id_audio", "").toString().split(",").filter { it.isNotEmpty() }
        for (f in formats.sortedBy { it.format_id }){
            val fId = audioFormatIDPreference.sorted().find { it.contains(f.format_id) }
            if (fId != null) {
                if (fId.split("+").all { formats.map { f-> f.format_id }.contains(it) }){
                    preferredAudioFormats.addAll(fId.split("+"))
                    break
                }
            }
        }
        if (preferredAudioFormats.isEmpty()){
            val audioF = getFormat(formats, DownloadType.audio, forVideoDownload = true)
            if (!formatUtil.getGenericAudioFormats(resources).contains(audioF)){
                preferredAudioFormats.add(audioF.format_id)
            }
        }
        return preferredAudioFormats
    }

    fun generateCommandFormat(c: CommandTemplate) : Format {
        return Format(
            c.title,
            c.id.toString(),
            "",
            "",
            "",
            0,
            c.content.replace("\n", " ")
        )
    }

    fun applySubdirectoryPreferences(currentTemplate: String) : String {
        var customFileNameTemplate = currentTemplate
        val subDirectories = sharedPreferences.getStringSet("save_subdirectory", setOf())!!
        if (subDirectories.isNotEmpty()) {
            if (customFileNameTemplate.isBlank()) {
                customFileNameTemplate = "%(title)s [%(id)s].%(ext)s"
            }

            if (subDirectories.contains("media_type")) {
                customFileNameTemplate = "%(media_type|)s/$customFileNameTemplate"
            }
            if (subDirectories.contains("playlist")) {
                customFileNameTemplate = "%(playlist|)s/$customFileNameTemplate"
            }
            if (subDirectories.contains("website")) {
                customFileNameTemplate = "%(fldr_website|)s/$customFileNameTemplate"
            }

            customFileNameTemplate = "./$customFileNameTemplate"
        }

        return customFileNameTemplate
    }
}
