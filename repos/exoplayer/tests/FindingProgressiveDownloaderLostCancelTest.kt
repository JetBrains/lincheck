// ExoPlayer 2.19.1 (exoplayer-core) — com.google.android.exoplayer2.offline.ProgressiveDownloader: a cancel() that
// runs while download() starts is lost, and the download runs to the end.
// download() checks the volatile `isCanceled` (ProgressiveDownloader.java:106) and only then publishes the new task in
// the volatile `downloadRunnable` (line 108). cancel() sets `isCanceled` (line 152) and cancels the task it reads
// from `downloadRunnable` (lines 153-156). When cancel() runs between line 106 and line 108, it finds no task, and
// download() runs the task it has just created (lines 124-127): its CacheWriter is never canceled (cancelWork,
// lines 117-118), and CacheWriter only checks its own flag (CacheWriter.java:98, 237-238).
// The canceling thread does what DownloadManager.Task.cancel() does (DownloadManager.java:1327-1329): it calls
// downloader.cancel() and then interrupts the download thread; then it reads how many network calls have started.
// Property: once cancel() has returned, the downloader makes at most one more call to the network (the one it may
// already be about to make when CacheWriter.cancel() lands); every other call starts behind a throwIfCanceled() check
// (CacheWriter.java:118, 132, 176, 194). The resource is two bytes: open, read, read, end of input = 4 calls.
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.offline.ProgressiveDownloader
import com.google.android.exoplayer2.upstream.cache.CacheDataSource
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** How download() returned, and how many network calls started after cancel() had returned. */
class DownloadOutcome(val how: String, val callsAfterCancel: Int) {
    override fun toString() = "$how|$callsAfterCancel"
}

/** download() on one thread, cancel() + interrupt on another, as DownloadManager runs them. */
fun downloadWhileCanceling(): DownloadOutcome {
    val upstream = CountingUpstream()
    val cacheDataSourceFactory = CacheDataSource.Factory()
        .setCache(EmptyCache())
        .setCacheReadDataSourceFactory { UnusedCacheReadSource() }
        .setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory { upstream }
    // The two-argument constructor runs the download task on the calling thread (Runnable::run, line 66), as
    // DefaultDownloaderFactory does by default.
    val downloader = ProgressiveDownloader(MediaItem.fromUri("u:v"), cacheDataSourceFactory)
    var outcome = "?"
    var callsWhenCancelReturned = 0
    val downloadThread = thread {
        outcome = try {
            downloader.download(null)
            "returned"
        } catch (e: Throwable) {
            e.javaClass.simpleName
        }
    }
    val cancelThread = thread {
        downloader.cancel()
        downloadThread.interrupt()
        callsWhenCancelReturned = upstream.calls.get()
    }
    downloadThread.join()
    cancelThread.join()
    return DownloadOutcome(outcome, upstream.calls.get() - callsWhenCancelReturned)
}

class FindingProgressiveDownloaderLostCancelTest {
    private fun checkModel(model: Model) {
        // Stops at the first execution whose outcome breaks the property, keeping its execution graph.
        // A budget of 300 executions timed out (120 s) under both sc and jmm in the first run.
        val e = explore(model, invocations = 30, stopOnException = true) {
            val o = downloadWhileCanceling()
            check(o.callsAfterCancel <= 1) { "lost cancel: $o" }
            o.toString()
        }
        println(e)
        println(e.stats)
        // With stopOnException, a broken property also comes back as `failure` (with the execution graph).
        check(e.exceptions.isEmpty()) { "the property is broken: ${e.exceptions.first()}" }
        check(e.failure == null) { "checker failure, see above" }
        check(e.values.isNotEmpty()) { "no execution completed" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(3000) {
        val o = downloadWhileCanceling()
        check(o.callsAfterCancel <= 1) { "lost cancel: $o" }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}
