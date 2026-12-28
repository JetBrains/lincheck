// Stubs for the parts of com.junkfood.seal.App and the generated R class that DownloaderV2.kt names.
// Upstream: app/src/main/java/com/junkfood/seal/App.kt (an android.app.Application). startService()/stopService()
// bind/unbind the foreground DownloadService; DownloaderV2Impl calls them only from its init-block collector,
// which the tests never run.
package com.junkfood.seal

class App {
    companion object {
        fun startService() {}

        fun stopService() {}
    }
}

/** Resource ids (values are arbitrary; they are only passed to the stubbed notification and Context calls). */
object R {
    object string {
        const val download_error_msg = 1
        const val fetch_info_error_msg = 2
        const val status_completed = 3
        const val download_finish_notification = 4
    }
}
