// OrientDB 3.2.58 — OReadersWriterSpinLock: under the relaxed model a reader and a writer are inside the lock
// at the same time. Candidate from OReadersWriterSpinLockLitmusTest (jmm: the reader saw x != y).
// The reader announces itself with LongAdder.increment() and then reads `tail` (OReadersWriterSpinLock.java:130-133);
// the writer swaps `tail` and then reads LongAdder.sum() (lines 181, 191). LongAdder.increment() updates `base`
// with Striped64.casBase, a weakCompareAndSetRelease on JDK 9+: a release write, which does not order the
// reader's following volatile read of `tail` after it — the shape of store buffering.
import com.orientechnologies.common.concur.lock.OReadersWriterSpinLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** One write section against one read section on a fresh lock. Outcome: what the reader saw ("xy"). */
fun spinLockOneWriteVersusRead(): String {
    val lock = OReadersWriterSpinLock()
    val s = Shared()
    var seen = ""
    val w = thread {
        lock.acquireWriteLock()
        try { s.bump() } finally { lock.releaseWriteLock() }
    }
    val r = thread {
        lock.acquireReadLock()
        try { seen = s.look() } finally { lock.releaseReadLock() }
    }
    w.join()
    r.join()
    return seen
}

/** A lock that excludes the writer lets the reader see the fields before ("00") or after ("11") the write. */
fun requireExcluded(outcome: String): String {
    if (outcome != "00" && outcome != "11") throw IllegalStateException("reader saw a write in progress: $outcome")
    return outcome
}

class FindingSpinLockReaderEntersTest {
    private fun exploreBoth(model: Model) {
        val all = explore(model, invocations = 2000) { spinLockOneWriteVersusRead() }
        println("== outcomes under $model")
        println(all)
        println(all.stats)
        // Second pass: stop at the first execution with a bad outcome and print its execution graph.
        val first = explore(model, invocations = 2000, stopOnException = true) { requireExcluded(spinLockOneWriteVersusRead()) }
        println("== first bad execution under $model")
        println(first)
        val bad = all.distinctValues - setOf("00", "11")
        check(all.failure == null && all.exceptions.isEmpty() && bad.isEmpty() && first.exceptions.isEmpty()) {
            "outcomes outside the specification under $model: $bad"
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(5000) { requireExcluded(spinLockOneWriteVersusRead()) }
    @Test fun sc() = exploreBoth(Model.SC)
    @Test fun jmm() = exploreBoth(Model.JMM)
}
