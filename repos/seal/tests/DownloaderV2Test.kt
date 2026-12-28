// Seal @5a4f5fb9 — DownloaderV2Impl, the download queue of the app, checked for linearizability on one task that is
// downloading. In the app, cancel() and restart() run on the main thread (DownloadPageV2.kt:220-222,
// NotificationActionReceiver.kt:54) and the progress callback runs on youtubedl-android's output thread
// (StreamProcessExtractor.kt:46-48), so each group is confined to one thread of the scenario.
import com.junkfood.seal.download.Task
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "percent", gen = IntGen::class, conf = "10:12")
class DownloaderV2Test {
    private val task: Task = SealSupport.TASK
    private val downloader = SealSupport.newDownloader().apply { enqueue(task, SealSupport.runningState()) }
    private val onProgress = SealSupport.progressCallback(downloader, task)

    @Operation(nonParallelGroup = "main") fun cancel(): Boolean = downloader.cancel(task)

    /** `restart` throws IllegalStateException unless the task is Canceled or failed (DownloaderV2.kt:379-392). */
    @Operation(nonParallelGroup = "main")
    fun restart(): String = runCatching { downloader.restart(task); "ok" }.getOrElse { it.javaClass.simpleName }

    @Operation(nonParallelGroup = "main")
    fun state(): String = SealSupport.describe(downloader.getTaskStateMap()[task]?.downloadState)

    @Operation(nonParallelGroup = "extractor")
    fun progress(@Param(name = "percent") percent: Int) = onProgress(percent.toFloat(), 0L, "[download] $percent%")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 300
            // The first run (1000 invocations, minimization on) found an invalid interleaving in scenario 1 under
            // classic and jmm and then spent its 120 s minimizing; report the failing scenario as it is instead.
            minimizeFailedScenario = false
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
