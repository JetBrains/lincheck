// VERIFIER contrast for F1: the scenario, options and collaborators of FindingDownloadCallbackLostTest, run against
// DownloadManagerFixed (tests/FixedDownloadManagerCopy.kt: DownloadManager.kt with line 120 merging instead of
// overwriting). The static state of the copy is reset in every test constructor exactly as DownloadManagerState does
// for the original (reflection to reach the private fields, then MutableStateFlow.value and ConcurrentHashMap.clear()),
// so a pass here shows that the reset does not produce the failure of the original.
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import me.weishu.kernelsu.ui.util.DownloadManagerFixed
import me.weishu.kernelsu.ui.util.DownloadService
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

object DownloadManagerFixedState {
    @Suppress("UNCHECKED_CAST")
    private val downloads = DownloadManagerFixed::class.java.getDeclaredField("_downloads")
        .apply { isAccessible = true }.get(null) as MutableStateFlow<Map<Int, DownloadManagerFixed.DownloadState>>

    @Suppress("UNCHECKED_CAST")
    private val callbacks = DownloadManagerFixed::class.java.getDeclaredField("completionCallbacks")
        .apply { isAccessible = true }.get(null) as ConcurrentHashMap<Int, (Uri) -> Unit>

    init {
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

    fun completeStarted(uri: Uri) {
        for (intent in ContextCompat.drainStarted()) {
            DownloadManagerFixed.markCompleted(intent.getIntExtra(DownloadService.EXTRA_DOWNLOAD_ID, -1), uri)
        }
    }
}

class FindingDownloadCallbackLostFixedTest {
    private val context = Context()
    private val uri = Uri.parse("content://media/external/downloads/7")
    private var callsA = 0
    private var callsB = 0

    init {
        DownloadManagerFixedState.reset()
    }

    @Operation fun enqueueA() {
        DownloadManagerFixed.enqueue(context, URL, FILE, onCompleted = { callsA++ })
    }

    @Operation fun enqueueB() {
        DownloadManagerFixed.enqueue(context, URL, FILE, onCompleted = { callsB++ })
    }

    @Operation fun complete() = DownloadManagerFixedState.completeStarted(uri)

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
                    thread { actor(FindingDownloadCallbackLostFixedTest::enqueueA) }
                    thread { actor(FindingDownloadCallbackLostFixedTest::enqueueB) }
                }
                post {
                    actor(FindingDownloadCallbackLostFixedTest::complete)
                    actor(FindingDownloadCallbackLostFixedTest::callbacks)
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
