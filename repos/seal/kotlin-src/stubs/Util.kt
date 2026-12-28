// Stubs for the com.junkfood.seal.util objects that DownloaderV2.kt, Task.kt and TaskFactory.kt name.
// Upstream: app/src/main/java/com/junkfood/seal/util/{DownloadUtil,FileUtil,NotificationUtil,PreferenceUtil,TextUtil}.kt
// at 5a4f5fb920e668424b4ffffa321d36f269c2e019. They wrap yt-dlp, Android notifications, files and MMKV (native).
// None of their behaviour takes part in the tested race: the tests never run the worker coroutines (fetch,
// download, custom command) nor the init-block collectors, so every function the tests do not reach throws.
// DownloadPreferences is copied verbatim (lines 189-297), because Task, the map key, includes it in equals/hashCode.
package com.junkfood.seal.util

import android.app.PendingIntent
import android.content.Intent
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.download.Task
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.serialization.Serializable

object DownloadUtil {
    @Serializable
    data class DownloadPreferences(
        val extractAudio: Boolean,
        val createThumbnail: Boolean,
        val downloadPlaylist: Boolean,
        val subdirectoryExtractor: Boolean,
        val subdirectoryPlaylistTitle: Boolean,
        val commandDirectory: String,
        val downloadSubtitle: Boolean,
        val embedSubtitle: Boolean,
        val keepSubtitle: Boolean,
        val subtitleLanguage: String,
        val autoSubtitle: Boolean,
        val autoTranslatedSubtitles: Boolean,
        val convertSubtitle: Int,
        val concurrentFragments: Int,
        val sponsorBlock: Boolean,
        val sponsorBlockCategory: String,
        val cookies: Boolean,
        val aria2c: Boolean,
        val useCustomAudioPreset: Boolean,
        val audioFormat: Int,
        val audioQuality: Int,
        val convertAudio: Boolean,
        val formatSorting: Boolean,
        val sortingFields: String,
        val audioConvertFormat: Int,
        val videoFormat: Int,
        val formatIdString: String,
        val videoResolution: Int,
        val privateMode: Boolean,
        val rateLimit: Boolean,
        val maxDownloadRate: String,
        val privateDirectory: Boolean,
        val cropArtwork: Boolean,
        val sdcard: Boolean,
        val sdcardUri: String,
        val embedThumbnail: Boolean,
        val videoClips: List<VideoClip>,
        val splitByChapter: Boolean,
        val debug: Boolean,
        val proxy: Boolean,
        val proxyUrl: String,
        val newTitle: String,
        val userAgentString: String,
        val outputTemplate: String,
        val useDownloadArchive: Boolean,
        val embedMetadata: Boolean,
        val restrictFilenames: Boolean,
        val supportAv1HardwareDecoding: Boolean,
        val forceIpv4: Boolean,
        val mergeAudioStream: Boolean,
        val mergeToMkv: Boolean,
    ) {
        companion object {
            val EMPTY =
                DownloadPreferences(
                    extractAudio = false,
                    createThumbnail = false,
                    downloadPlaylist = false,
                    subdirectoryExtractor = false,
                    subdirectoryPlaylistTitle = false,
                    commandDirectory = "",
                    downloadSubtitle = false,
                    embedSubtitle = false,
                    keepSubtitle = false,
                    subtitleLanguage = "",
                    autoSubtitle = false,
                    autoTranslatedSubtitles = false,
                    convertSubtitle = 0,
                    concurrentFragments = 0,
                    sponsorBlock = false,
                    sponsorBlockCategory = "",
                    cookies = false,
                    aria2c = false,
                    audioFormat = 0,
                    audioQuality = 0,
                    convertAudio = false,
                    formatSorting = false,
                    sortingFields = "",
                    audioConvertFormat = 0,
                    videoFormat = 0,
                    formatIdString = "",
                    videoResolution = 0,
                    privateMode = false,
                    rateLimit = false,
                    maxDownloadRate = "",
                    privateDirectory = false,
                    cropArtwork = false,
                    sdcard = false,
                    sdcardUri = "",
                    embedThumbnail = false,
                    videoClips = emptyList(),
                    splitByChapter = false,
                    debug = false,
                    proxy = false,
                    proxyUrl = "",
                    newTitle = "",
                    userAgentString = "",
                    outputTemplate = "",
                    useDownloadArchive = false,
                    embedMetadata = false,
                    restrictFilenames = false,
                    supportAv1HardwareDecoding = false,
                    forceIpv4 = false,
                    mergeAudioStream = false,
                    mergeToMkv = false,
                    useCustomAudioPreset = false,
                )

            fun createFromPreferences(): DownloadPreferences = throw UnsupportedOperationException("stub")
        }
    }

    fun fetchVideoInfoFromUrl(
        url: String,
        playlistIndex: Int? = null,
        taskKey: String? = null,
        preferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<VideoInfo> = throw UnsupportedOperationException("stub")

    fun downloadVideo(
        videoInfo: VideoInfo? = null,
        playlistUrl: String = "",
        playlistItem: Int = 0,
        taskId: String,
        downloadPreferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Result<List<String>> = throw UnsupportedOperationException("stub")

    fun executeCustomCommandTask(
        urlString: String,
        taskId: String,
        template: CommandTemplate,
        preferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit),
    ): Result<YoutubeDLResponse> = throw UnsupportedOperationException("stub")
}

object FileUtil {
    fun createIntentForOpeningFile(path: String?): Intent? = throw UnsupportedOperationException("stub")
}

/** Android notifications: no-ops (posting or cancelling a notification does not touch the task map). */
object NotificationUtil {
    fun notifyProgress(
        title: String,
        notificationId: Int = 0,
        progress: Int = 0,
        taskId: String? = null,
        text: String? = null,
    ) {}

    fun finishNotification(
        notificationId: Int = 0,
        title: String? = null,
        text: String? = null,
        intent: PendingIntent? = null,
    ) {}

    fun cancelNotification(notificationId: Int) {}

    fun notifyError(title: String, textId: Int = 0, notificationId: Int, report: String) {}

    fun makeNotificationForCustomCommand(
        notificationId: Int,
        taskId: String,
        progress: Int,
        text: String? = null,
        templateName: String,
        taskUrl: String,
    ) {}
}

object PreferenceUtil {
    fun encodeTaskListBackup(map: Map<Task, Task.State>): Unit = throw UnsupportedOperationException("stub")

    fun decodeTaskListBackup(): Map<Task, Task.State> = throw UnsupportedOperationException("stub")
}

// Verbatim from TextUtil.kt:80-81.
fun String?.toHttpsUrl(): String =
    this?.run { if (matches(Regex("^(http:).*"))) replaceFirst("http", "https") else this } ?: ""
