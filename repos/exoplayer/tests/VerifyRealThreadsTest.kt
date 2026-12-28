// Verifier's reproducers of F1 and F2 on real threads: no Lincheck, the 2.19.1 classes run uninstrumented.
// Each method prints what it saw and fails when the defect shows.
//
// f1RealThreads: RunnableFutureTask.cancel(false) while doWork() runs, next to the JDK's FutureTask doing the same.
// f2RealThreads: ProgressiveDownloader.download() on one thread; cancel() and then an interrupt of the download thread on
//   another, as DownloadManager.Task.cancel() does (DownloadManager.java:1326-1329). Many runs; a spin of varying length
//   shifts the canceler against the downloader so that some cancels land between download()'s isCanceled check
//   (ProgressiveDownloader.java:106) and its store of downloadRunnable (line 108). A run counts as a lost cancel when
//   downloadRunnable was still null right after cancel() returned and download() published a task afterwards: that task
//   was never cancelled. Four configurations:
//   A  default executor (Runnable::run, line 66), a source that ignores interrupts (the scout's setting);
//   B  default executor, a source that throws InterruptedIOException once its thread is interrupted (as Okio-based
//      stacks do: okio.Timeout.throwIfReached());
//   C  an executor that runs the task on its own thread (DownloadManager(..., Executor); the demo app passes
//      Executors.newFixedThreadPool(6)), with the interrupt-aware source of B;
//   D  default executor, a PriorityTaskManager on the CacheDataSource.Factory with the playback priority registered
//      (download() waits for it in proceed(), line 122).
import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.offline.ProgressiveDownloader
import com.google.android.exoplayer2.upstream.DataSource
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.TransferListener
import com.google.android.exoplayer2.upstream.cache.CacheDataSource
import com.google.android.exoplayer2.util.PriorityTaskManager
import com.google.android.exoplayer2.util.RunnableFutureTask
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A resource of [size] bytes served one byte per read; counts the calls that start after the canceler's cancel(). */
class VerifyUpstream(private val size: Int, private val honourInterrupt: Boolean) : DataSource {
    @Volatile var cancelReturned = false
    val callsAfterCancel = AtomicInteger()
    private var served = 0
    private var uri: Uri? = null

    private fun startCall() {
        if (honourInterrupt && Thread.currentThread().isInterrupted) throw InterruptedIOException("interrupted")
        if (cancelReturned) callsAfterCancel.incrementAndGet()
    }

    override fun addTransferListener(transferListener: TransferListener) {}

    override fun open(dataSpec: DataSpec): Long {
        startCall()
        uri = dataSpec.uri
        served = 0
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        startCall()
        if (served == size) return C.RESULT_END_OF_INPUT
        buffer[offset] = 7
        served++
        return 1
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
    }
}

@Volatile private var spinSource = 0

private fun spin(n: Int) {
    var s = 0
    for (i in 0 until n) s += spinSource
    if (s == 42) println()
}

private fun getNow(f: java.util.concurrent.Future<Int>): String =
    try {
        "value=" + f.get(0, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        "TimeoutException"
    } catch (e: CancellationException) {
        "CancellationException"
    }

private const val SIZE = 20 // bytes: open + 20 reads + end of input = 22 network calls

private class VerifyRun(val lost: Boolean, val outcome: String, val callsAfterCancel: Int, val hung: Thread?)

private val downloadRunnableField =
    ProgressiveDownloader::class.java.getDeclaredField("downloadRunnable").apply { isAccessible = true }

private fun oneRun(cfg: Char, delay: Int): VerifyRun {
    val upstream = VerifyUpstream(SIZE, honourInterrupt = cfg != 'A')
    val factory = CacheDataSource.Factory()
        .setCache(EmptyCache())
        .setCacheReadDataSourceFactory { UnusedCacheReadSource() }
        .setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory { upstream }
    if (cfg == 'D') {
        val ptm = PriorityTaskManager()
        ptm.add(C.PRIORITY_PLAYBACK) // the player is playing
        factory.setUpstreamPriorityTaskManager(ptm)
    }
    val mediaItem = MediaItem.fromUri("u:v")
    val downloader =
        if (cfg == 'C') ProgressiveDownloader(mediaItem, factory, Executor { r -> Thread(r).apply { isDaemon = true }.start() })
        else ProgressiveDownloader(mediaItem, factory)
    val ready = AtomicInteger()
    val go = AtomicBoolean(false)
    var outcome = "?"
    var taskAfterCancel: Any? = "?"
    val downloadThread = Thread {
        ready.incrementAndGet()
        while (!go.get()) Thread.onSpinWait()
        if (delay < 0) spin(-delay)
        outcome = try {
            downloader.download(null)
            "returned"
        } catch (e: Throwable) {
            e.javaClass.simpleName
        }
    }.apply { isDaemon = true }
    val cancelThread = Thread {
        ready.incrementAndGet()
        while (!go.get()) Thread.onSpinWait()
        if (delay > 0) spin(delay)
        downloader.cancel()
        taskAfterCancel = downloadRunnableField.get(downloader)
        upstream.cancelReturned = true
        downloadThread.interrupt()
    }.apply { isDaemon = true }
    downloadThread.start()
    cancelThread.start()
    while (ready.get() < 2) Thread.onSpinWait()
    go.set(true)
    cancelThread.join()
    downloadThread.join(if (cfg == 'D') 500 else 10_000)
    val lost = taskAfterCancel == null && downloadRunnableField.get(downloader) != null
    if (downloadThread.isAlive) return VerifyRun(lost, "still running", upstream.callsAfterCancel.get(), downloadThread)
    return VerifyRun(lost, outcome, upstream.callsAfterCancel.get(), null)
}

class VerifyRealThreadsTest {
    @Test fun f1RealThreads() {
        // RunnableFutureTask: doWork() waits until released.
        val inWork = CountDownLatch(1)
        val release = CountDownLatch(1)
        val task = object : RunnableFutureTask<Int, IOException>() {
            override fun doWork(): Int {
                inWork.countDown()
                release.await()
                return 42
            }
        }
        val worker = Thread { task.run() }.apply { isDaemon = true; start() }
        inWork.await()
        val cancelled = task.cancel(false)
        val isCancelled = task.isCancelled
        val isDone = task.isDone
        val now = getNow(task)
        var blockingGet = "still blocked"
        val getter = Thread {
            blockingGet = try { "value=" + task.get() } catch (e: Exception) { e.javaClass.simpleName }
        }.apply { isDaemon = true; start() }
        getter.join(1000)
        val getterBlockedFor1s = getter.isAlive
        release.countDown()
        worker.join()
        getter.join(5000)
        println("RunnableFutureTask, cancel(false) while doWork() runs: cancel=$cancelled isCancelled=$isCancelled " +
            "isDone=$isDone get(0,ms)=$now; a blocking get() was still blocked 1 s later: $getterBlockedFor1s; " +
            "after doWork() returned: isDone=${task.isDone} get(0,ms)=${getNow(task)} blocking get=$blockingGet")

        // The JDK's FutureTask, the same steps.
        val jInWork = CountDownLatch(1)
        val jRelease = CountDownLatch(1)
        val ft = FutureTask {
            jInWork.countDown()
            jRelease.await()
            42
        }
        val jWorker = Thread(ft).apply { isDaemon = true; start() }
        jInWork.await()
        val jCancelled = ft.cancel(false)
        println("FutureTask, the same: cancel=$jCancelled isCancelled=${ft.isCancelled} isDone=${ft.isDone} " +
            "get(0,ms)=${getNow(ft)}")
        jRelease.countDown()
        jWorker.join()

        check(!(cancelled && !isDone)) {
            "F1: cancel() returned true but isDone() is false and get() blocks until doWork() returns"
        }
    }

    @Test fun f2RealThreads() {
        val rnd = Random(2026)
        val failures = mutableListOf<String>()
        for (cfg in charArrayOf('A', 'B', 'C', 'D')) {
            val start = System.nanoTime()
            var runs = 0
            var lost = 0
            var lostFull = 0
            var nonLostMaxCalls = 0
            val lostOutcomes = sortedMapOf<String, Int>()
            val allOutcomes = sortedMapOf<String, Int>()
            val hung = mutableListOf<Thread>()
            while (runs < 10_000 && System.nanoTime() - start < 20_000_000_000L && hung.size < 3) {
                val r = oneRun(cfg, rnd.nextInt(3500) - 500)
                runs++
                allOutcomes.merge(r.outcome, 1) { a, b -> a + b }
                if (r.hung != null) hung.add(r.hung)
                if (r.lost) {
                    lost++
                    if (r.callsAfterCancel >= SIZE) lostFull++
                    lostOutcomes.merge("${r.outcome}|${r.callsAfterCancel}", 1) { a, b -> a + b }
                } else {
                    nonLostMaxCalls = maxOf(nonLostMaxCalls, r.callsAfterCancel)
                }
            }
            var stillHung = 0
            if (hung.isNotEmpty()) {
                Thread.sleep(3000)
                stillHung = hung.count { t -> t.isAlive && t.stackTrace.any { it.methodName == "blockUninterruptible" } }
                println("  config $cfg: a hung download thread, 3 s later:")
                hung[0].stackTrace.take(6).forEach { println("    at $it") }
            }
            println("config $cfg: runs=$runs lostCancels=$lost lostWithWholeResourceAfterCancel=$lostFull " +
                "lostOutcomes(outcome|callsAfterCancel)=$lostOutcomes hung=${hung.size} stillHungAfter3s=$stillHung " +
                "maxCallsAfterCancelWhenNotLost=$nonLostMaxCalls outcomes=$allOutcomes " +
                "seconds=${(System.nanoTime() - start) / 1_000_000_000.0}")
            if (lostFull > 0) failures += "$cfg: $lostFull lost cancels downloaded the whole resource"
            if (stillHung > 0) failures += "$cfg: $stillHung download threads hang in blockUntilFinished"
        }
        check(failures.isEmpty()) { "F2: $failures" }
    }
}
