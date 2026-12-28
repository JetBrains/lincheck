// KernelSU @fdd2012b — DownloadManager (manager/app/src/main/java/me/weishu/kernelsu/ui/util/DownloadManager.kt), the
// process-wide registry of downloads behind `download()` (Downloader.kt:18-47).
// enqueue() shares an in-flight download of the same file, URL and verification and merges the caller's completion
// callback into it (lines 79-100), otherwise registers a new download, stores the callback and starts DownloadService
// (lines 102-138); markCompleted() publishes the result and posts the callbacks to the main thread (lines 150-160).
// Checked: once every started download has completed, every completion callback has run exactly once.
// Collaborators: fake main looper (posted callbacks run in `callbacks()`), fake ContextCompat that records the started
// service intents; `complete()` plays DownloadService for exactly those downloads.
import android.content.Context
import android.net.Uri
import android.os.Looper
import me.weishu.kernelsu.ui.util.DownloadManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DownloadManagerTest {
    private val context = Context()
    private val uri = Uri.parse("content://media/external/downloads/7")
    private var callsA = 0
    private var callsB = 0

    init {
        DownloadManagerState.reset()
    }

    /** A screen downloads a module ZIP: `download(url, fileName, onDownloaded = ...)` (Downloader.kt:29-35). */
    @Operation fun enqueueA() {
        DownloadManager.enqueue(context, URL, FILE, onCompleted = { callsA++ })
    }

    /** A second screen downloads the same ZIP. */
    @Operation fun enqueueB() {
        DownloadManager.enqueue(context, URL, FILE, onCompleted = { callsB++ })
    }

    /** DownloadService finishes every download it has been started for. */
    @Operation fun complete() = DownloadManagerState.completeStarted(uri)

    /** The main thread runs what was posted to it; returns how often each callback has run so far. */
    @Operation(nonParallelGroup = "main")
    fun callbacks(): String {
        Looper.getMainLooper().runPending()
        return "A=$callsA B=$callsB"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // Small budget: one execution has ~800 events (StateFlow update, map copies, callback map), and the first
            // run with 6 random scenarios x 1000 invocations timed out under all three checkers.
            randomScenarios = 2
            invocationsPerScenario = 150
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 2
            // The path the code handles explicitly: a download finishes while a second caller joins it (lines 90-97).
            addCustomScenario {
                initial { actor(DownloadManagerTest::enqueueA) }
                parallel {
                    thread { actor(DownloadManagerTest::enqueueB) }
                    thread { actor(DownloadManagerTest::complete) }
                }
                post {
                    actor(DownloadManagerTest::complete)
                    actor(DownloadManagerTest::callbacks)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val URL = "https://example.org/releases/m.zip"
        const val FILE = "m.zip"
    }
}
