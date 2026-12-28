// Seal @5a4f5fb9 — DownloaderV2Impl: a progress line of yt-dlp that arrives while the user cancels the download
// overwrites the Canceled state with Running. The progress callback checks `downloadState is Running` and then
// writes `Running(progress)` (DownloaderV2.kt:295-298); cancel() writes `Canceled` (line 360) between the check and
// the write. Each step is one atomic SnapshotStateMap get or put; nothing makes the check-then-write atomic.
import com.junkfood.seal.download.Task
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDownloaderV2CancelProgressTest {
    private val task: Task = SealSupport.TASK
    private val downloader = SealSupport.newDownloader().apply { enqueue(task, SealSupport.runningState()) }
    private val onProgress = SealSupport.progressCallback(downloader, task)

    /** The Cancel button of the download list (DownloadPageV2.kt:220) or of the notification: main thread. */
    @Operation fun cancel(): Boolean = downloader.cancel(task)

    /** youtubedl-android's output thread (StreamProcessExtractor) reports one `[download]  50.0%` line. */
    @Operation fun progress(percent: Int) = onProgress(percent.toFloat(), 0L, "[download] $percent%")

    /** What the download list shows for the task afterwards. */
    @Operation fun state(): String = SealSupport.describe(downloader.getTaskStateMap()[task]?.downloadState)

    // The task is downloading; the user cancels it while the output thread handles one more progress line.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDownloaderV2CancelProgressTest::cancel) }
                    thread { actor(FindingDownloaderV2CancelProgressTest::progress, 50) }
                }
                post { actor(FindingDownloaderV2CancelProgressTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
