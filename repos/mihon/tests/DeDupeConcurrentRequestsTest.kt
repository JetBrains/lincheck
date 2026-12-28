// mihon @ 2cf5477 — DeDupeConcurrentRequests (eu.kanade.tachiyomi.data.coil.DeDupeConcurrentRequests): "The first
// caller runs `block`. If it succeeds, the waiting callers run `block` too [...]. If it fails or is canceled, one of
// them runs it instead." (DeDupeConcurrentRequests.kt:133-139). A synchronized map of CompletableDeferreds (lines
// 145-171).
//
// Two callers of apply("page") on two threads. Each coroutine is started with startCoroutine and no dispatcher, so a
// waiter is resumed on the leader's thread inside request.complete (line 169). The block counts its runs and notes
// whether two runs ever overlap.
// Program "fail": the first run of the block throws. Expected: one caller gets the exception, the other runs the
// block itself and gets 2; no caller stays suspended; runs never overlap: "E v2 runs=2 overlap=false".
// Program "ok": every run succeeds. Expected: "v1 v2 runs=2 overlap=false" (the waiter runs the block after the leader).
import eu.kanade.tachiyomi.data.coil.DeDupeConcurrentRequests
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class DedupeState(private val failFirst: Boolean) {
    val dedupe = DeDupeConcurrentRequests<Int>()
    val runs = AtomicInteger()
    private val inBlock = AtomicInteger()
    @Volatile var overlap = false
    val results = AtomicReferenceArray<String>(2)

    fun runBlock(): Int {
        if (inBlock.incrementAndGet() > 1) overlap = true
        val n = runs.incrementAndGet()
        inBlock.decrementAndGet()
        if (failFirst && n == 1) throw IllegalStateException("first run fails")
        return n
    }

    fun outcome(): String {
        val a = results.get(0).toString()
        val b = results.get(1).toString()
        val pair = if (a <= b) "$a $b" else "$b $a"
        return "$pair runs=${runs.get()} overlap=$overlap"
    }
}

class DedupeCaller(private val s: DedupeState, private val index: Int) : Runnable {
    override fun run() {
        val state = s
        val i = index
        val call: suspend () -> Int = { state.dedupe.apply("page") { state.runBlock() } }
        call.startCoroutine(Continuation(EmptyCoroutineContext) { r ->
            state.results.set(i, if (r.isSuccess) "v" + r.getOrNull() else "E")
        })
    }
}

fun dedupeProgram(failFirst: Boolean): String {
    val s = DedupeState(failFirst)
    val t1 = Thread(DedupeCaller(s, 0))
    val t2 = Thread(DedupeCaller(s, 1))
    t1.start(); t2.start()
    t1.join(); t2.join()
    return s.outcome()
}

const val DEDUPE_FAIL_EXPECTED = "E v2 runs=2 overlap=false"
const val DEDUPE_OK_EXPECTED = "v1 v2 runs=2 overlap=false"

class DeDupeConcurrentRequestsTest {
    private fun verify(label: String, e: Exploration<String>, expected: String) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.exhausted) { "$label: not exhausted" }
        check(e.distinctValues == setOf(expected)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(1000) {
        val a = dedupeProgram(failFirst = true)
        check(a == DEDUPE_FAIL_EXPECTED) { "fail: $a" }
        val b = dedupeProgram(failFirst = false)
        check(b == DEDUPE_OK_EXPECTED) { "ok: $b" }
    }

    @Test fun sc() {
        verify("sc fail", explore(Model.SC, invocations = 5000) { dedupeProgram(true) }, DEDUPE_FAIL_EXPECTED)
        verify("sc ok", explore(Model.SC, invocations = 5000) { dedupeProgram(false) }, DEDUPE_OK_EXPECTED)
    }

    @Test fun jmm() {
        verify("jmm fail", explore(Model.JMM, invocations = 5000) { dedupeProgram(true) }, DEDUPE_FAIL_EXPECTED)
        verify("jmm ok", explore(Model.JMM, invocations = 5000) { dedupeProgram(false) }, DEDUPE_OK_EXPECTED)
    }

    companion object {
        // Loads and initialises the classes once, outside the model checker.
        init {
            check(dedupeProgram(true) == DEDUPE_FAIL_EXPECTED)
            check(dedupeProgram(false) == DEDUPE_OK_EXPECTED)
        }
    }
}
