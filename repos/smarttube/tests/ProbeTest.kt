// Diagnostics for the timeouts of the first runs of SabrLivePrefetcherFetchTest and SimpleDecoderTest (not a finding test;
// it ran before those two were changed to bounded programs and smaller budgets): each step runs a tiny budget and prints its time,
// from the simplest program to the riskiest, so the last line printed names the step that hangs.
import com.google.android.exoplayer2.source.sabr.prefetchBurst
import com.google.android.exoplayer2.source.sabr.prefetchError
import com.google.android.exoplayer2.source.sabr.prefetchHandoff
import com.google.android.exoplayer2.source.sabr.initPrefetcherClasses
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.IOException
import kotlin.concurrent.thread

private inline fun step(name: String, block: () -> Any?) {
    println("START $name")
    val t0 = System.nanoTime()
    val r = block()
    println("END $name ${(System.nanoTime() - t0) / 1_000_000} ms: $r")
}

/** An IOException thrown and caught in a spawned thread, no library code. */
fun throwInThread(): String {
    val got = arrayOfNulls<String>(1)
    val t = thread {
        got[0] = try {
            throw IOException("x")
        } catch (e: IOException) {
            "caught"
        }
    }
    t.join()
    return got[0] ?: "null"
}

/** A Thread subclass declared and started in instrumented code, joined through a variable of type Thread. */
fun subclassThread(): String {
    val got = arrayOfNulls<String>(1)
    val t: Thread = object : Thread() {
        override fun run() {
            got[0] = "ran"
        }
    }
    t.start()
    t.join()
    return got[0] ?: "null"
}

fun decoderCreateRelease(): String {
    val d = EchoDecoder()
    d.release()
    return "ok"
}

fun decoderQueueRelease(): Long {
    val d = EchoDecoder()
    val a = d.dequeueInputBuffer()!!
    a.timeUs = 1
    d.queueInputBuffer(a)
    d.release()
    val out = d.dequeueOutputBuffer()
    return out?.timeUs ?: -1L
}

class ProbeTest {
    @Test fun prefetcher() {
        initPrefetcherClasses()
        step("sc throwInThread 20") { explore(Model.SC, invocations = 20) { throwInThread() } }
        step("classic throwInThread 20") { Lincheck.runConcurrentTest(20) { check(throwInThread() == "caught") } }
        step("classic handoff 20") { Lincheck.runConcurrentTest(20) { val o = prefetchHandoff(); check(o == "123" || o == "9") } }
        step("classic error 20") { Lincheck.runConcurrentTest(20) { check(prefetchError() == "9") } }
        step("sc error 20") { explore(Model.SC, invocations = 20) { prefetchError() } }
        step("sc burst 20") { explore(Model.SC, invocations = 20) { prefetchBurst() } }
        step("jmm handoff 100") { explore(Model.JMM, invocations = 100) { prefetchHandoff() } }
    }

    @Test fun decoder() {
        step("sc subclassThread 20") { explore(Model.SC, invocations = 20) { subclassThread() } }
        step("classic subclassThread 20") { Lincheck.runConcurrentTest(20) { check(subclassThread() == "ran") } }
        step("classic createRelease 5") { Lincheck.runConcurrentTest(5) { check(decoderCreateRelease() == "ok") } }
        step("sc createRelease 5") { explore(Model.SC, invocations = 5) { decoderCreateRelease() } }
        step("classic queueRelease 5") { Lincheck.runConcurrentTest(5) { decoderQueueRelease() } }
        step("sc queueRelease 5") { explore(Model.SC, invocations = 5) { decoderQueueRelease() } }
        step("classic twoSamplesInOrder 5") { Lincheck.runConcurrentTest(5) { check(twoSamplesInOrder(Int.MAX_VALUE) == "10;20;") } }
        step("sc twoSamplesInOrder 5") { explore(Model.SC, invocations = 5) { twoSamplesInOrder(Int.MAX_VALUE) } }
    }
}
