// okhttp-jvm 5.5.1 — fakes and immutable fixtures shared by the tests.
//
// Everything okhttp keeps in static state (Platform, the IDNA mapping table behind toCanonicalHost(),
// TaskRunner.INSTANCE, the connection pool of a client) is initialised here, once, before Lincheck starts:
// every test class touches `Shared` from its companion object. The objects in `Shared` are immutable
// (a client configuration, a request, DNS messages); every mutable object under test is created per invocation,
// and the tests build what the object under test references inside the run as well (tool gap G1 in RESULT.md).
@file:OptIn(OkHttpInternalApi::class)

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.concurrent.TaskRunner
import okhttp3.internal.dns.DnsMessage
import okhttp3.internal.dns.DnsQuery
import okhttp3.internal.dns.Question
import okhttp3.internal.dns.ResourceRecord
import okhttp3.internal.dns.TYPE_A
import okhttp3.internal.dns.TYPE_AAAA

object Shared {
    /** A cleartext-only client: no TLS machinery; it shares one connection pool with every client built from it. */
    val client: OkHttpClient = OkHttpClient.Builder().connectionSpecs(listOf(ConnectionSpec.CLEARTEXT)).build()
    val request: Request = Request.Builder().url("http://a.test/").build()

    init {
        // Run the code paths of the scenarios once outside Lincheck.
        Dns.Record.IpAddress("a.test", InetAddress.getByAddress("a.test", byteArrayOf(10, 0, 0, 1)))
        TaskRunner.INSTANCE
        client.newBuilder().build().newCall(request)
    }

    fun touch() {}
}

/** Successful transport answers with a TTL of 40 s, built per invocation. */
class DnsAnswers {
    val responseA: DnsMessage = DnsMessage.response(
        questions = listOf(Question("a.test", TYPE_A)),
        answers = listOf(ResourceRecord.IpAddress("a.test", 40, InetAddress.getByAddress("a.test", byteArrayOf(10, 0, 0, 1)))),
    )
    val responseAAAA: DnsMessage = DnsMessage.response(
        questions = listOf(Question("a.test", TYPE_AAAA)),
        answers = listOf(
            ResourceRecord.IpAddress(
                "a.test", 40, InetAddress.getByAddress("a.test", ByteArray(16).also { it[0] = 0xfd.toByte(); it[15] = 1 }),
            ),
        ),
    )
}

/**
 * Prints the stacks of all threads if the test is still running after [seconds]: hunt-run kills a hanging JVM at its
 * timeout without a thread dump. The daemon thread is started by the JUnit method, outside the Lincheck run.
 */
object ThreadDumpWatchdog {
    fun start(seconds: Long) {
        val t = Thread {
            Thread.sleep(seconds * 1000)
            val sb = StringBuilder("WATCHDOG thread dump after $seconds s\n")
            for ((thread, stack) in Thread.getAllStackTraces()) {
                sb.append("\"${thread.name}\" ${thread.state}\n")
                for (frame in stack.take(60)) sb.append("    at $frame\n")
            }
            println(sb)
            System.out.flush()
        }
        t.isDaemon = true
        t.name = "hunt-watchdog"
        t.start()
    }
}

/**
 * A [TaskRunner.Backend] without threads: [execute] records the runnable, [drain] runs the recorded runnables
 * in the calling thread. The clock stands still, so every task is due immediately and the coordinator never waits.
 */
class RecordingBackend : TaskRunner.Backend {
    private val pending = ConcurrentLinkedQueue<Runnable>()

    override fun nanoTime(): Long = 0L
    override fun coordinatorNotify(taskRunner: TaskRunner) {}
    override fun coordinatorWait(taskRunner: TaskRunner, nanos: Long) {
        throw IllegalStateException("no delayed task expected")
    }
    override fun <T> decorate(queue: BlockingQueue<T>): BlockingQueue<T> = queue
    override fun execute(taskRunner: TaskRunner, runnable: Runnable) {
        pending.add(runnable)
    }

    fun drain() {
        while (true) (pending.poll() ?: return).run()
    }
}

/** A manual monotonic clock; [advance] is the only way time passes. */
class ManualTimeSource : TimeSource.WithComparableMarks {
    private val nanos = AtomicLong()

    fun advance(d: Duration) {
        nanos.addAndGet(d.inWholeNanoseconds)
    }

    override fun markNow(): ComparableTimeMark = Mark(nanos.get())

    private inner class Mark(val at: Long) : ComparableTimeMark {
        override fun elapsedNow(): Duration = (nanos.get() - at).nanoseconds
        override fun plus(duration: Duration): ComparableTimeMark = Mark(at + duration.inWholeNanoseconds)
        override fun minus(other: ComparableTimeMark): Duration = (at - (other as Mark).at).nanoseconds
        override fun equals(other: Any?): Boolean = other is Mark && other.at == at
        override fun hashCode(): Int = at.hashCode()
        override fun toString(): String = "t=$at"
    }
}

/** An executor that never runs anything; it keeps the submitted calls (like okhttp's own RecordingExecutor). */
class RecordingExecutor : AbstractExecutorService() {
    val calls = ConcurrentLinkedQueue<Runnable>()

    override fun execute(command: Runnable) {
        calls.add(command)
    }
    override fun shutdown() = throw UnsupportedOperationException()
    override fun shutdownNow(): List<Runnable> = throw UnsupportedOperationException()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = false
}

object NoopCallback : Callback {
    override fun onFailure(call: Call, e: IOException) {}
    override fun onResponse(call: Call, response: Response) {}
}

/** Counts [EventListener.canceled] events. */
class CanceledCounter : EventListener() {
    val count = AtomicInteger()
    override fun canceled(call: Call) {
        count.incrementAndGet()
    }
}

/**
 * A transport-layer DNS query (UDP, DNS over HTTPS…) that the test completes by hand.
 * Like any transport it reports one result at most; [cancel] reports the cancellation through the callback,
 * as the cache's own query does (RealDnsCache.kt:176-201).
 */
class FakeTransportQuery(val question: Question) : DnsQuery {
    @Volatile private var callback: DnsQuery.Callback? = null
    private val done = AtomicBoolean()
    @Volatile var succeeded = false
    @Volatile var failed = false

    val isDone: Boolean get() = done.get()

    override fun enqueue(callback: DnsQuery.Callback) {
        this.callback = callback
    }

    fun respond(message: DnsMessage): Boolean {
        if (!done.compareAndSet(false, true)) return false
        succeeded = true
        callback!!.onResponse(message)
        return true
    }

    fun fail(): Boolean {
        if (!done.compareAndSet(false, true)) return false
        failed = true
        callback!!.onFailure(IOException("transport failed"))
        return true
    }

    override fun cancel() {
        if (!done.compareAndSet(false, true)) return
        failed = true
        callback!!.onFailure(IOException("canceled"))
    }
}

/**
 * The underlying transport of a DNS cache: counts the queries it was asked to send and how many are in flight
 * at the same time. A query is in flight from [DnsQuery.enqueue] until the test answers it.
 */
class FakeNetwork : DnsQuery.Factory {
    private val response = DnsAnswers().responseA
    private val outstanding = ConcurrentLinkedQueue<NetQuery>()
    private val inFlight = AtomicInteger()
    val sent = AtomicInteger()
    val maxInFlight = AtomicInteger()

    override fun newQuery(question: Question): DnsQuery = NetQuery()

    /** Answers the oldest query in flight; false if none is in flight. */
    fun respondOldest(success: Boolean): Boolean {
        val q = outstanding.poll() ?: return false
        inFlight.decrementAndGet()
        val cb = q.callback!!
        if (success) cb.onResponse(response) else cb.onFailure(IOException("nxdomain"))
        return true
    }

    inner class NetQuery : DnsQuery {
        @Volatile var callback: DnsQuery.Callback? = null

        override fun enqueue(callback: DnsQuery.Callback) {
            this.callback = callback
            sent.incrementAndGet()
            val n = inFlight.incrementAndGet()
            while (true) {
                val m = maxInFlight.get()
                if (n <= m || maxInFlight.compareAndSet(m, n)) break
            }
            outstanding.add(this)
        }

        override fun cancel() {
            throw IllegalStateException("the cache never cancels the network query (RealDnsCache.kt:172-175)")
        }
    }
}

/** The application callback of one cache query: how often it was called and with what. */
class QueryRecorder : DnsQuery.Callback {
    val calls = AtomicInteger()
    @Volatile var outcome: String? = null

    override fun onResponse(dnsResponse: DnsMessage) {
        calls.incrementAndGet()
        outcome = "response"
    }

    override fun onFailure(e: IOException) {
        calls.incrementAndGet()
        outcome = "failure: ${e.message}"
    }
}
