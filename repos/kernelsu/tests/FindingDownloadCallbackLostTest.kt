// KernelSU @fdd2012b — DownloadManager (ui/util/DownloadManager.kt): two screens download the same ZIP at the same
// time; the download completes, but only one of the two completion callbacks ever runs.
// The first enqueue() publishes its new download (line 112) before it stores its callback (line 120). The second
// enqueue() finds that download as in flight (lines 80-86) and merges its callback into the map (line 89); the first
// then overwrites the merged entry with its own callback (line 120: `completionCallbacks[id] = onCompleted`).
// Collaborators as in DownloadManagerTest: fake main looper, fake ContextCompat that records the started intents.
import android.content.Context
import android.net.Uri
import android.os.Looper
import me.weishu.kernelsu.ui.util.DownloadManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDownloadCallbackLostTest {
    private val context = Context()
    private val uri = Uri.parse("content://media/external/downloads/7")
    private var callsA = 0
    private var callsB = 0

    init {
        DownloadManagerState.reset()
    }

    /** `download(url, "m.zip", onDownloaded = A)` (Downloader.kt:29-35). */
    @Operation fun enqueueA() {
        DownloadManager.enqueue(context, URL, FILE, onCompleted = { callsA++ })
    }

    /** `download(url, "m.zip", onDownloaded = B)` from a second screen. */
    @Operation fun enqueueB() {
        DownloadManager.enqueue(context, URL, FILE, onCompleted = { callsB++ })
    }

    /** DownloadService finishes every download it has been started for (DownloadService.kt:240). */
    @Operation fun complete() = DownloadManagerState.completeStarted(uri)

    /** The main thread runs what was posted to it; returns how often each callback has run. */
    @Operation(nonParallelGroup = "main")
    fun callbacks(): String {
        Looper.getMainLooper().runPending()
        return "A=$callsA B=$callsB"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDownloadCallbackLostTest::enqueueA) }
                    thread { actor(FindingDownloadCallbackLostTest::enqueueB) }
                }
                post {
                    actor(FindingDownloadCallbackLostTest::complete)
                    actor(FindingDownloadCallbackLostTest::callbacks)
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
