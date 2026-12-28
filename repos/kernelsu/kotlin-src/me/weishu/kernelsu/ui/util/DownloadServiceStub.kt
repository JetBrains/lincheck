// STUB (not upstream code). DownloadService.kt at github:tiann/KernelSU@fdd2012b is an Android foreground Service
// (notifications, MediaStore, OkHttp). DownloadManager only uses its intent constants and the
// DownloadCompletionAction enum, which are copied here verbatim (DownloadService.kt:42-45, 53-72).
// The service itself never runs in the tests: they call DownloadManager.markCompleted themselves, as the
// service's download coroutine does (DownloadService.kt:240).
package me.weishu.kernelsu.ui.util

enum class DownloadCompletionAction {
    INSTALL_MODULE,
    OPEN_FILE,
}

class DownloadService {
    companion object {
        const val CHANNEL_ID = "download_channel"
        const val ACTION_DOWNLOAD = "me.weishu.kernelsu.action.DOWNLOAD"
        const val ACTION_CANCEL = "me.weishu.kernelsu.action.CANCEL_DOWNLOAD"
        const val ACTION_DISMISS_DOWNLOAD = "me.weishu.kernelsu.action.DISMISS_DOWNLOAD"
        const val ACTION_INSTALL_MODULE = "me.weishu.kernelsu.action.INSTALL_MODULE"
        const val EXTRA_URL = "url"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_FILE_NAME = "fileName"
        const val EXTRA_DOWNLOAD_ID = "downloadId"
        const val EXTRA_MODULE_URI = "moduleUri"
        const val EXTRA_EXPECTED_SIZE = "expectedSize"
        const val EXTRA_EXPECTED_SHA256 = "expectedSha256"
        const val EXTRA_TARGET_PATH = "targetPath"
        const val EXTRA_MIME_TYPE = "mimeType"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_USER_AGENT = "userAgent"
        const val EXTRA_COMPLETION_ACTION = "completionAction"
        const val EXTRA_DELETE_FILE_ON_DISMISS = "deleteFileOnDismiss"
    }
}
