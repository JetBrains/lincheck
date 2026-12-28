// Apktool 3.0.3 (org.apktool:brut.j.util) — BackgroundWorker, the join point of parallel decoding and building:
// ApkDecoder and ApkBuilder submit one smali job per dex file (ApkDecoder.java:151-163, ApkBuilder.java:163-175),
// keep decoding resources on the calling thread, then call waitForFinish() and read what the jobs produced
// (ApkDecoder.java:87-92: the first error; lines 220, 266, 283: SmaliDecoder.getDexFiles() and the API level).
// BackgroundWorker wraps Executors.newFixedThreadPool (BackgroundWorker.java:32-36); waitForFinish() calls get() on
// every recorded Future (lines 38-50); the list of futures is a plain ArrayList touched by the owner thread only.
//
// Litmus: the owner submits two jobs that write plain fields, waits, reads them, shuts the pool down.
// waitForFinish() must not return before both jobs ran, and their writes must be visible: always "1/2".
// The pool's two worker threads are real threads started by ThreadPoolExecutor inside the explored program;
// shutdownNow() interrupts them out of LinkedBlockingQueue.take().
import brut.util.BackgroundWorker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** What the two jobs produce: plain fields, as SmaliDecoder's output files are plain to the owner thread. */
class JobResults {
    var a = 0
    var b = 0
}

class SetA(private val r: JobResults) : Runnable {
    override fun run() { r.a = 1 }
}

class SetB(private val r: JobResults) : Runnable {
    override fun run() { r.b = 2 }
}

/** Two jobs on a two-thread worker, then waitForFinish(); returns "a/b" as the owner reads them. */
fun submitTwoAndWait(): String {
    val worker = BackgroundWorker(2)
    val r = JobResults()
    worker.submit(SetA(r))
    worker.submit(SetB(r))
    worker.waitForFinish()
    val seen = "${r.a}/${r.b}"
    worker.shutdownNow()
    return seen
}

class BackgroundWorkerLitmusTest {
    private fun exploreAll(model: Model) {
        val e = explore(model, invocations = 2000) { submitTwoAndWait() }
        println("== outcomes under $model")
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf("1/2")) {
            "outcome other than 1/2 under $model: ${e.distinctValues}, exceptions ${e.exceptions}"
        }
        check(e.exhausted || e.values.size >= 2000) { "exploration stopped early under $model" }
    }

    // 2000 invocations ran past the 120-second timeout without a report (log classic-2000-invocations.log).
    @Test fun classic() = Lincheck.runConcurrentTest(200) { check(submitTwoAndWait() == "1/2") }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)
}
