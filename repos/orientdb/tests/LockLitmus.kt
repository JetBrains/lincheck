// Litmus programs for the two hand-written readers-writer locks of OrientDB 3.2.58.
// Both locks keep per-thread state in a ThreadLocal (OReadersWriterSpinLock.java:41-43, ScalableRWLock.java:110),
// which the event-structure checker cannot replay when the same worker threads run many executions
// (OReadersWriterSpinLockTest and ScalableRWLockTest fail under sc on the first operation with
// "Expected to replay event ... Alloc"). Here every execution starts fresh threads, so each has a fresh
// ThreadLocal map. The critical sections write two plain fields: a lock that excludes and publishes lets a
// reader see only equal values, and two writers never lose an increment.
import com.orientechnologies.common.concur.lock.OReadersWriterSpinLock
import com.orientechnologies.common.concur.lock.ScalableRWLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import kotlin.concurrent.thread

class Shared {
    var x = 0
    var y = 0

    fun bump() {
        val s = x
        x = s + 1
        y = s + 1
    }

    fun look(): String = "$x$y"
}

/** One lock under test: write/read critical sections around [Shared]. */
interface RwLockUnderTest {
    fun write(s: Shared)
    fun read(s: Shared): String
}

class SpinLockUnderTest : RwLockUnderTest {
    private val lock = OReadersWriterSpinLock()
    override fun write(s: Shared) { lock.acquireWriteLock(); try { s.bump() } finally { lock.releaseWriteLock() } }
    override fun read(s: Shared): String { lock.acquireReadLock(); try { return s.look() } finally { lock.releaseReadLock() } }
}

class ScalableLockUnderTest : RwLockUnderTest {
    private val lock = ScalableRWLock()
    override fun write(s: Shared) { lock.exclusiveLock(); try { s.bump() } finally { lock.exclusiveUnlock() } }
    override fun read(s: Shared): String { lock.sharedLock(); try { return s.look() } finally { lock.sharedUnlock() } }
}

/** The lock is created inside the explored block, so no object of it exists before the execution starts. */
fun newLock(spin: Boolean): RwLockUnderTest = if (spin) SpinLockUnderTest() else ScalableLockUnderTest()

/**
 * Writer thread: two write sections (the second reuses state the first one left: a recycled queue node,
 * a cached reader-state array). Reader thread: one read section. Outcome: what the reader saw.
 */
fun writerTwiceVersusReader(spin: Boolean): String {
    val lock = newLock(spin)
    val s = Shared()
    var seen = ""
    val w = thread { lock.write(s); lock.write(s) }
    val r = thread { seen = lock.read(s) }
    w.join()
    r.join()
    return seen
}

/** Two writer threads, one write section each. Outcome: the final value of both fields. */
fun twoWriters(spin: Boolean): String {
    val lock = newLock(spin)
    val s = Shared()
    val w1 = thread { lock.write(s) }
    val w2 = thread { lock.write(s) }
    w1.join()
    w2.join()
    return s.look()
}

val READER_ALLOWED = setOf("00", "11", "22")
val WRITERS_ALLOWED = setOf("22")

fun requireIn(allowed: Set<String>, outcome: String) {
    if (outcome !in allowed) throw IllegalStateException("outcome outside the specification: $outcome")
}

fun classicLock(spin: Boolean) {
    Lincheck.runConcurrentTest(2000) { requireIn(READER_ALLOWED, writerTwiceVersusReader(spin)) }
    Lincheck.runConcurrentTest(2000) { requireIn(WRITERS_ALLOWED, twoWriters(spin)) }
}

fun exploreLock(model: Model, spin: Boolean) {
    val programs = listOf<Triple<String, Set<String>, () -> String>>(
        Triple("writerTwiceVersusReader", READER_ALLOWED) { writerTwiceVersusReader(spin) },
        Triple("twoWriters", WRITERS_ALLOWED) { twoWriters(spin) },
    )
    val problems = mutableListOf<String>()
    for ((name, allowed, program) in programs) {
        // jmm explores far more executions per program: 2000 timed out after 180 s on the spin lock, so it
        // gets a smaller budget; the result line says whether the space was exhausted.
        val invocations = if (model == Model.JMM) 400 else 2000
        val e = explore(model, invocations = invocations, block = program)
        println("== $name under $model")
        println(e)
        println(e.stats)
        if (e.failure != null) problems += "$name: checker failure"
        if (e.exceptions.isNotEmpty()) problems += "$name: exceptions ${e.exceptions.map { it.toString() }.toSet()}"
        val unexpected = e.distinctValues - allowed
        if (unexpected.isNotEmpty()) problems += "$name: outcomes outside the specification: $unexpected"
    }
    check(problems.isEmpty()) { problems.joinToString("\n") }
}
