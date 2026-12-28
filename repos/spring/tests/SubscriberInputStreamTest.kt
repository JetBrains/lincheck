// spring-core 7.0.10 — org.springframework.core.io.buffer.SubscriberInputStream (package-private),
// reached through DataBufferUtils.subscriberInputStream(Publisher, int): an InputStream fed by a
// Reactive Streams publisher, with a work counter accessed in plain/acquire/release mode
// (getPlain, weakCompareAndSetRelease, getAcquire, weakCompareAndSetPlain), a park/unpark handshake
// (lazySet) and plain `done`/`error` fields written by the publisher and read by the reader.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

const val STREAM_ERROR = -3        // read() threw the publisher's error
const val STREAM_WOULD_BLOCK = -2  // only in the sequential specification: a real read() blocks here

class StreamTestError : RuntimeException("publisher failed")

/** The test plays the publisher: it hands out itself as the subscription and records cancellation. */
class ManualPublisher : Publisher<DataBuffer>, Subscription {
    @JvmField var subscriber: Subscriber<in DataBuffer>? = null
    private val cancelled = AtomicBoolean()

    override fun subscribe(s: Subscriber<in DataBuffer>) { subscriber = s; s.onSubscribe(this) }
    override fun request(n: Long) {}
    override fun cancel() { cancelled.set(true) }
    fun isCancelled(): Boolean = cancelled.get()
}

/** One stream with its publisher; `demand` 4 is never exceeded, so the internal queue cannot overflow. */
class StreamHarness {
    private val publisher = ManualPublisher()
    private val input: InputStream = DataBufferUtils.subscriberInputStream(publisher, 4)
    private val error = StreamTestError()
    // One-byte buffers holding 0, 1, 2 and 3, built before the checker starts: a ByteBuffer allocated
    // inside java.nio during the analysed run trips the checker (ToolGapOpaqueAllocationTest).
    private val buffers = Array(4) { DefaultDataBufferFactory.sharedInstance.wrap(byteArrayOf(it.toByte())) }

    // Publisher side: Reactive Streams signals are serial (rule 1.3), so one thread issues all of them.
    fun onNext(b: Int) = publisher.subscriber!!.onNext(buffers[b])
    fun onComplete() = publisher.subscriber!!.onComplete()
    fun onError() = publisher.subscriber!!.onError(error)

    // Reader side: one reader ("Concurrent access is not allowed"); close() may come from any thread.
    fun read(): Int = try { input.read() } catch (e: StreamTestError) { STREAM_ERROR }
    /** As [read], but any exception counts as "an error was signalled": only "data", "error" or "end of stream". */
    fun readAnyError(): Int = try { input.read() } catch (e: RuntimeException) { STREAM_ERROR }
    fun close() = input.close()
    fun cancelled(): Boolean = publisher.isCancelled()

    companion object {
        /** Loads and initialises the classes involved before the checker starts. */
        fun warmUp() {
            val h = StreamHarness()
            h.onNext(1); h.read(); h.onError(); h.read(); h.close(); h.cancelled()
        }
    }
}

/**
 * What the documentation promises, as a sequential object: bytes come out in order, "the InputStream
 * terminates after an onError or onComplete signal, and stored buffers are read", "if the InputStream
 * is closed, the Flow.Subscription is cancelled, and stored buffers released".
 * A read of an empty, unterminated stream blocks; here it returns a value no real read() returns.
 */
class SubscriberInputStreamSpec {
    private val bytes = ArrayDeque<Int>()
    private var done = false
    private var failed = false
    private var closed = false
    private var cancelled = false

    fun onNext(b: Int) { if (!done && !closed) bytes.addLast(b) }
    fun onComplete() { done = true }
    fun onError() { if (!done) { done = true; failed = true } }
    fun read(): Int = when {
        closed -> -1
        bytes.isNotEmpty() -> bytes.removeFirst()
        !done -> STREAM_WOULD_BLOCK
        failed -> { closed = true; cancelled = true; STREAM_ERROR }
        else -> { closed = true; -1 }
    }
    fun close() { if (!closed) { closed = true; cancelled = true; bytes.clear() } }
    fun cancelled(): Boolean = cancelled
}

/** Data followed by completion: the reader has to get every byte and then the end of the stream, without hanging. */
class SubscriberInputStreamTest {
    private val stream = StreamHarness()

    @Operation(nonParallelGroup = "publisher") fun onNext(b: Int) = stream.onNext(b)
    @Operation(nonParallelGroup = "publisher") fun onComplete() = stream.onComplete()
    @Operation(nonParallelGroup = "reader") fun read(): Int = stream.read()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = SubscriberInputStreamSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(SubscriberInputStreamTest::onNext, 1); actor(SubscriberInputStreamTest::onComplete) }
                    thread { actor(SubscriberInputStreamTest::read); actor(SubscriberInputStreamTest::read) }
                }
            }
            addCustomScenario {
                parallel {
                    thread {
                        actor(SubscriberInputStreamTest::onNext, 1)
                        actor(SubscriberInputStreamTest::onNext, 2)
                        actor(SubscriberInputStreamTest::onComplete)
                    }
                    thread {
                        actor(SubscriberInputStreamTest::read)
                        actor(SubscriberInputStreamTest::read)
                        actor(SubscriberInputStreamTest::read)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { StreamHarness.warmUp() } }
}
