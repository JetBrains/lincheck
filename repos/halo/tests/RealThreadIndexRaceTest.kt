// Halo 2.28.0-beta.3 — verifier's check of F1, F2 and F3 without Lincheck: real threads on the real JDK 21
// ConcurrentSkipListMap and the real DefaultIndices (its own Caffeine lock cache). The index key type compares like a
// string; its compareTo can pause one chosen thread at a comparison made inside a chosen frame, which emulates a
// preemption at that point. Nothing else of the library or the JDK is replaced, so each outcome below is an execution
// of the real code. The test asserts the correct behaviour: it FAILS when the races show.
package run.halo.app.extension.index

import org.junit.Test
import run.halo.app.extension.AbstractExtension
import run.halo.app.extension.Metadata
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An index key that compares like its string and lets [Gate] pause the armed thread at a comparison. */
class GateKey(val s: String) : Comparable<GateKey> {
    override fun compareTo(other: GateKey): Int {
        Gate.maybePause()
        return s.compareTo(other.s)
    }

    override fun equals(other: Any?) = other is GateKey && other.s == s
    override fun hashCode() = s.hashCode()
    override fun toString() = s
}

/** Pauses the armed thread once, at its first key comparison made while `cls.method` is on its stack. */
object Gate {
    @Volatile private var armed: Thread? = null
    @Volatile private var frameClass = ""
    @Volatile private var frameMethod = ""
    @Volatile private var paused = CountDownLatch(1)
    @Volatile private var resume = CountDownLatch(1)

    fun arm(t: Thread, cls: String, method: String) {
        frameClass = cls
        frameMethod = method
        paused = CountDownLatch(1)
        resume = CountDownLatch(1)
        armed = t
    }

    fun maybePause() {
        if (armed !== Thread.currentThread()) return
        val onStack = Thread.currentThread().stackTrace.any { it.className == frameClass && it.methodName == frameMethod }
        if (!onStack) return
        armed = null
        paused.countDown()
        check(resume.await(30, TimeUnit.SECONDS)) { "not resumed" }
    }

    fun awaitPaused(): Boolean = paused.await(30, TimeUnit.SECONDS)

    fun release() = resume.countDown()
}

/** A minimal extension with one [GateKey] field. */
class GDoc(name: String, val key: GateKey?) : AbstractExtension() {
    init {
        val m = Metadata()
        m.name = name
        metadata = m
    }
}

class RealThreadIndexRaceTest {
    private val csl = "java.util.concurrent.ConcurrentSkipListMap"
    private val svi = "run.halo.app.extension.index.SingleValueIndex"

    @Suppress("UNCHECKED_CAST")
    private fun single(unique: Boolean): SingleValueIndex<GDoc, GateKey> = SingleValueIndex(
        IndexSpecs.single<GDoc, GateKey>("spec.key", GateKey::class.java)
            .indexFunc { it.key }
            .unique(unique)
            .nullable(false)
            .build() as SingleValueIndexSpec<GDoc, GateKey>
    )

    @Suppress("UNCHECKED_CAST")
    private fun multi(): MultiValueIndex<GDoc, GateKey> = MultiValueIndex(
        IndexSpecs.multi<GDoc, GateKey>("spec.tags", GateKey::class.java)
            .indexFunc { d -> java.util.Set.of(d.key!!) }
            .unique(false)
            .nullable(true)
            .build() as MultiValueIndexSpec<GDoc, GateKey>
    )

    /** The real DefaultIndices, as DefaultIndicesManager builds it (its own Caffeine lock cache). */
    private fun indicesOf(index: Index<GDoc, *>): DefaultIndices<GDoc> {
        val list = java.util.ArrayList<Index<GDoc, *>>()
        list.add(index)
        return DefaultIndices(list)
    }

    private fun k(s: String) = GateKey(s)

    /**
     * Runs [first] on a thread that pauses at its first comparison inside `cls.method`, runs [whilePaused] on the
     * test thread, resumes the first thread and waits for it. Returns what [whilePaused] returned.
     */
    private fun <T> race(cls: String, method: String, first: () -> Unit, whilePaused: () -> T): T {
        var error: Throwable? = null
        val t1 = Thread {
            try {
                first()
            } catch (e: Throwable) {
                error = e
            }
        }
        Gate.arm(t1, cls, method)
        t1.start()
        check(Gate.awaitPaused()) { "the first thread never reached $cls.$method" }
        val r = whilePaused()
        Gate.release()
        t1.join(30_000)
        check(!t1.isAlive) { "the first thread did not finish" }
        error?.let { throw AssertionError("the first thread threw", it) }
        return r
    }

    private fun onThread(body: () -> Unit) {
        var error: Throwable? = null
        val t = Thread {
            try {
                body()
            } catch (e: Throwable) {
                error = e
            }
        }
        t.start()
        t.join(30_000)
        check(!t.isAlive) { "the second thread did not finish" }
        error?.let { throw AssertionError("the second thread threw", it) }
    }

    /** F1, SingleValueIndex: n1 moves k1 -> k2; T1 pauses inside doRemove of removeKey's computeIfPresent. */
    private fun f1Single(): Pair<String, Boolean> {
        val idx = single(false)
        val indices = indicesOf(idx)
        indices.insert(GDoc("n1", k("k1")))
        var seenWhilePaused = ""
        race(csl, "doRemove", { indices.update(GDoc("n1", k("k2"))) }) {
            seenWhilePaused = sorted(idx.equal(k("k1")))
            onThread { indices.insert(GDoc("n2", k("k1"))) }
        }
        val eq1 = sorted(idx.equal(k("k1")))
        val eq2 = sorted(idx.equal(k("k2")))
        val key2 = idx.getKey("n2")
        val text = "F1 SingleValueIndex: insert(n1,k1); T1 update(n1,k2) paused in ConcurrentSkipListMap.doRemove " +
            "(equal(k1) then = $seenWhilePaused); T2 insert(n2,k1) ran to completion; T1 resumed. " +
            "After: equal(k1)=$eq1 equal(k2)=$eq2 keyOf(n2)=$key2 (expected equal(k1)=[n2])"
        return text to (eq1 != "[n2]")
    }

    /** F1, MultiValueIndex: the same race in MultiValueIndex.UpsertTransactionalOperation.commit. */
    private fun f1Multi(): Pair<String, Boolean> {
        val idx = multi()
        val indices = indicesOf(idx)
        indices.insert(GDoc("n1", k("k1")))
        race(csl, "doRemove", { indices.update(GDoc("n1", k("k2"))) }) {
            onThread { indices.insert(GDoc("n2", k("k1"))) }
        }
        val eq1 = sorted(idx.equal(k("k1")))
        val eq2 = sorted(idx.equal(k("k2")))
        val text = "F1 MultiValueIndex: same scenario. After: equal(k1)=$eq1 equal(k2)=$eq2 (expected equal(k1)=[n2])"
        return text to (eq1 != "[n2]")
    }

    /** F2: update(n1) keeps key k1; T1 pauses in addKey, after removeKey finished; a query runs meanwhile. */
    private fun f2(): Pair<String, Boolean> {
        val idx = single(false)
        val indices = indicesOf(idx)
        indices.insert(GDoc("n0", k("k0")))
        indices.insert(GDoc("n1", k("k1")))
        val mid = race(svi, "addKey", { indices.update(GDoc("n1", k("k1"))) }) {
            sorted(idx.equal(k("k1")))
        }
        val after = sorted(idx.equal(k("k1")))
        val text = "F2: insert(n0,k0), insert(n1,k1); T1 update(n1,k1) paused at the start of addKey (removeKey done); " +
            "query equal(k1) meanwhile = $mid; after = $after (expected [n1] both times)"
        return text to (mid != "[n1]")
    }

    /** F3: unique index; T1 insert(n1,k1) pauses in addKey, after its unique check; T2 insert(n2,k1) runs. */
    private fun f3(): Pair<String, Boolean> {
        val idx = single(true)
        val indices = indicesOf(idx)
        indices.insert(GDoc("n0", k("k0")))
        var r1 = "ok"
        var r2 = "ok"
        race(svi, "addKey", {
            try {
                indices.insert(GDoc("n1", k("k1")))
            } catch (e: org.springframework.dao.DuplicateKeyException) {
                r1 = "duplicate"
            }
        }) {
            onThread {
                try {
                    indices.insert(GDoc("n2", k("k1")))
                } catch (e: org.springframework.dao.DuplicateKeyException) {
                    r2 = "duplicate"
                }
            }
        }
        val eq1 = sorted(idx.equal(k("k1")))
        val text = "F3 (unique index): T1 insert(n1,k1) paused at the start of addKey (its prepare check passed); " +
            "T2 insert(n2,k1) = $r2; T1 insert(n1,k1) = $r1; equal(k1)=$eq1 (expected one insert to be rejected)"
        return text to (r1 == "ok" && r2 == "ok")
    }

    @Test
    fun realThreads() {
        val results = listOf(f1Single(), f1Multi(), f2(), f3())
        for ((text, bug) in results) println((if (bug) "BUG SHOWN  " else "no bug     ") + text)
        check(results.none { it.second }) {
            "races shown with real threads: " + results.filter { it.second }.joinToString(" | ") { it.first }
        }
    }
}
