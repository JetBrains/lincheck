// Seal @5a4f5fb9 — F1 with two real threads, no Lincheck (verifier's test).
// In every trial one task is Running; an "output thread" calls the real progress callback of download()
// (DownloaderV2.kt:293-309) for 200 lines, as youtubedl-android's StreamProcessExtractor does, and a "main thread"
// calls cancel() once, after a delay that varies from trial to trial. If cancel() returned true, the task must end
// Canceled: a line handled before the cancel is overwritten by it, and one handled after it sees a task that is not
// Running and does nothing. The test fails when a trial ends with cancel() == true and the task Running.
import com.junkfood.seal.download.Task
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.Test

class FindingDownloaderV2CancelProgressRealThreadsTest {
    @Test fun realThreads() {
        val trials = 3_000
        var cancelTrue = 0
        var stuck = 0
        var stuckWithCancelledJob = 0
        var restartThrows = 0
        var example: String? = null
        var error: Throwable? = null
        for (i in 0 until trials) {
            val task = SealSupport.TASK
            val downloader = SealSupport.newDownloader().apply { enqueue(task, SealSupport.runningState()) }
            val onProgress = SealSupport.progressCallback(downloader, task)
            val go = CountDownLatch(1)
            var canceled = false
            val delay = i % 50 * 20
            val output = thread {
                try {
                    go.await()
                    for (line in 1..200) onProgress(line / 2f, 0L, "[download] ${line / 2f}%")
                } catch (t: Throwable) { error = t }
            }
            val main = thread {
                try {
                    go.await()
                    repeat(delay) { Thread.onSpinWait() }
                    canceled = downloader.cancel(task)
                } catch (t: Throwable) { error = t }
            }
            go.countDown()
            output.join()
            main.join()
            error?.let { throw it }
            val state = downloader.getTaskStateMap()[task]!!.downloadState
            if (canceled) cancelTrue++
            if (canceled && state is Task.DownloadState.Running) {
                stuck++
                if (state.job.isCancelled) stuckWithCancelledJob++
                // The download list offers no Resume for a Running task; restart() rejects it (DownloaderV2.kt:388-390).
                if (runCatching { downloader.restart(task) }.isFailure) restartThrows++
                if (example == null) example = "trial $i: cancel()=true, state=${SealSupport.describe(state)}"
            }
        }
        println(
            "trials=$trials cancelTrue=$cancelTrue stuckRunning=$stuck " +
                "stuckRunningWithCancelledJob=$stuckWithCancelledJob restartThrows=$restartThrows"
        )
        example?.let { println("first: $it") }
        check(stuck == 0) { "cancel() returned true but the task ended Running in $stuck of $trials trials" }
    }
}
