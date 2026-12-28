// KernelSU @fdd2012b — helpers shared by the tests.
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.core.content.ContextCompat
import com.topjohnwu.superuser.io.FakeSuFiles
import kotlinx.coroutines.flow.MutableStateFlow
import me.weishu.kernelsu.ui.util.DownloadManager
import me.weishu.kernelsu.ui.util.DownloadService
import me.weishu.kernelsu.ui.webui.file.FileInputStreamInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Access to the state of `DownloadManager`, a Kotlin `object`: its download map, callback map and counter are static
 * fields (DownloadManager.kt:41-46) and would carry over from one invocation to the next.
 *
 * [reset] runs in every test constructor, before Lincheck starts an invocation: no download, no callback, no started
 * service, nothing posted to the main thread. The download map is reachable only through reflection (it is private;
 * the public `downloads` is a read-only wrapper); the reset itself goes through the normal `MutableStateFlow` and
 * `ConcurrentHashMap` methods.
 */
object DownloadManagerState {
    @Suppress("UNCHECKED_CAST")
    private val downloads = DownloadManager::class.java.getDeclaredField("_downloads")
        .apply { isAccessible = true }.get(null) as MutableStateFlow<Map<Int, DownloadManager.DownloadState>>

    @Suppress("UNCHECKED_CAST")
    private val callbacks = DownloadManager::class.java.getDeclaredField("completionCallbacks")
        .apply { isAccessible = true }.get(null) as ConcurrentHashMap<Int, (Uri) -> Unit>

    init {
        // Warm-up, once: allocate the tables of the static collections, so that every invocation starts from the
        // same internal layout (the experimental checker caches initial values across executions, defect L20).
        callbacks[-1] = {}
        callbacks.remove(-1)
        ContextCompat.startForegroundService(Context(), Intent(Context(), DownloadService::class.java))
        ContextCompat.clearStarted()
        Looper.getMainLooper().clearPending()
    }

    fun reset() {
        downloads.value = emptyMap()
        callbacks.clear()
        ContextCompat.clearStarted()
        Looper.getMainLooper().clearPending()
    }

    /**
     * What `DownloadService` does when the downloads it was started for finish: `DownloadManager.markCompleted(id, uri)`
     * (DownloadService.kt:240). The service learns about a download only from the intent that `enqueue` starts
     * (DownloadManager.kt:123-138), so only those downloads are completed.
     */
    fun completeStarted(uri: Uri) {
        for (intent in ContextCompat.drainStarted()) {
            DownloadManager.markCompleted(intent.getIntExtra(DownloadService.EXTRA_DOWNLOAD_ID, -1), uri)
        }
    }
}

/** The static maps of `KsuIO` (KsuIO.kt:13-14) get their tables once, before any invocation (defect L20). */
object KsuIOWarmUp {
    init {
        val fis = FileInputStreamInterface()
        fis.close(fis.open("/warm-up"))
        FakeSuFiles.reset()
    }

    fun ensure() = Unit
}
