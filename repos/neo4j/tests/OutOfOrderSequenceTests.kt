// Neo4j 2026.10.2 (neo4j-concurrent) — org.neo4j.util.concurrent.ArrayQueueOutOfOrderSequence
// ("A crude, synchronized implementation of OutOfOrderSequence."): the writers (offer, set) are synchronized and
// publish with setRelease; get(), getHighestGapFreeNumber(), highestEverSeen() and the fast path of
// reverseSnapshot() read with getAcquire without the lock.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.neo4j.util.concurrent.ArrayQueueOutOfOrderSequence
import org.neo4j.util.concurrent.OutOfOrderSequence

/** Meta data that names its number, so that get() can be checked for a matching (number, meta) pair. */
fun metaOf(n: Long): OutOfOrderSequence.Meta = OutOfOrderSequence.Meta(n, n, 1.toByte(), 0, n, n, n)

/** highestGapFree/highestEverSeen/[missing ids] */
fun renderReverse(rs: OutOfOrderSequence.ReverseSnapshot): String {
    val ids = rs.missingIds()
    val sb = StringBuilder()
    sb.append(rs.highestGapFree()).append('/').append(rs.highestEverSeen()).append("/[")
    for (i in ids.indices) {
        if (i > 0) sb.append(',')
        sb.append(ids[i])
    }
    sb.append(']')
    return sb.toString()
}

/**
 * Linearizability of offer against one kind of lock-free reader at a time.
 * Every number is offered once and is higher than the gap-free number, as offer requires.
 * Reading through two different accessors in one thread (for example highestEverSeen() and then get()) is left out:
 * offer publishes its fields one after the other, so such pairs are not atomic even under plain interleavings.
 */
class OutOfOrderSequenceTest {
    private val seq = ArrayQueueOutOfOrderSequence(0L, 4, OutOfOrderSequence.EMPTY_META)

    @Operation fun offer(n: Int): Boolean = seq.offer(n.toLong(), metaOf(n.toLong()))

    @Operation fun get(): String {
        val g = seq.get()
        return "${g.number()}:${g.meta().logVersion()}"
    }

    @Operation fun gapFree(): Long = seq.getHighestGapFreeNumber()
    @Operation fun everSeen(): Long = seq.highestEverSeen()
    @Operation fun reverse(): String = renderReverse(seq.reverseSnapshot())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(OutOfOrderSequenceTest::offer, 1); actor(OutOfOrderSequenceTest::get) }
                    thread { actor(OutOfOrderSequenceTest::offer, 2); actor(OutOfOrderSequenceTest::get) }
                }
                post { actor(OutOfOrderSequenceTest::get); actor(OutOfOrderSequenceTest::everSeen) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(OutOfOrderSequenceTest::offer, 2); actor(OutOfOrderSequenceTest::reverse) }
                    thread { actor(OutOfOrderSequenceTest::offer, 1); actor(OutOfOrderSequenceTest::reverse) }
                }
                post { actor(OutOfOrderSequenceTest::reverse) }
            }
            addCustomScenario {
                initial { actor(OutOfOrderSequenceTest::offer, 3) }
                parallel {
                    thread { actor(OutOfOrderSequenceTest::offer, 1); actor(OutOfOrderSequenceTest::gapFree) }
                    thread { actor(OutOfOrderSequenceTest::offer, 2); actor(OutOfOrderSequenceTest::gapFree) }
                }
                post { actor(OutOfOrderSequenceTest::gapFree); actor(OutOfOrderSequenceTest::reverse) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(OutOfOrderSequenceTest::reverse); actor(OutOfOrderSequenceTest::reverse) }
                    thread { actor(OutOfOrderSequenceTest::offer, 1); actor(OutOfOrderSequenceTest::offer, 2) }
                }
                post { actor(OutOfOrderSequenceTest::reverse) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Single-threaded: the reverse snapshot is cached in a field that offer() and set(highestSeen, meta, missingNumbers)
 * reset, but set(number, meta) and the constructor that takes missing numbers do not.
 * "stale=true" marks a sequence whose reverseSnapshot() disagrees with its own getHighestGapFreeNumber().
 */
fun staleReverseSnapshotReport(): String {
    val meta = OutOfOrderSequence.EMPTY_META

    // (a) set(number, meta) on a sequence whose cache still holds the snapshot made by the constructor
    val a = ArrayQueueOutOfOrderSequence(0L, 4, meta)
    a.set(5L, meta)
    val ra = a.reverseSnapshot()
    val staleA = ra.highestGapFree() != a.getHighestGapFreeNumber()

    // (b) the constructor with missing numbers: highest seen 10, numbers 7 and 9 missing
    val b = ArrayQueueOutOfOrderSequence(10L, 8, meta, longArrayOf(7L, 9L))
    val rb = b.reverseSnapshot()
    val staleB = rb.highestGapFree() != b.getHighestGapFreeNumber()

    // (c) control: the same state as (a) reached through set(highestSeen, meta, missingNumbers)
    val c = ArrayQueueOutOfOrderSequence(0L, 4, meta)
    c.set(5L, meta, LongArray(0))
    val rc = c.reverseSnapshot()
    val staleC = rc.highestGapFree() != c.getHighestGapFreeNumber()

    // (d) control: the same state as (b) reached through set(highestSeen, meta, missingNumbers)
    val d = ArrayQueueOutOfOrderSequence(0L, 8, meta)
    d.set(10L, meta, longArrayOf(7L, 9L))
    val rd = d.reverseSnapshot()
    val staleD = rd.highestGapFree() != d.getHighestGapFreeNumber()

    return "(a) set(5,meta): gapFree=${a.getHighestGapFreeNumber()} everSeen=${a.highestEverSeen()} reverse=${renderReverse(ra)} stale=$staleA" +
        " | (b) new(10,8,meta,[7,9]): gapFree=${b.getHighestGapFreeNumber()} everSeen=${b.highestEverSeen()} reverse=${renderReverse(rb)} stale=$staleB" +
        " | (c) set(5,meta,[]): gapFree=${c.getHighestGapFreeNumber()} everSeen=${c.highestEverSeen()} reverse=${renderReverse(rc)} stale=$staleC" +
        " | (d) set(10,meta,[7,9]): gapFree=${d.getHighestGapFreeNumber()} everSeen=${d.highestEverSeen()} reverse=${renderReverse(rd)} stale=$staleD"
}

class FindingStaleReverseSnapshotTest {
    private fun verify(checker: String, reports: Collection<String>) {
        for (r in reports.toSet()) println("$checker: $r")
        check(reports.isNotEmpty()) { "no outcome" }
        check(reports.none { it.contains("stale=true") }) { "reverseSnapshot() does not reflect the sequence: ${reports.toSet()}" }
    }

    private fun explored(model: Model) {
        val e = explore(model) { staleReverseSnapshotReport() }
        printExploration("ArrayQueueOutOfOrderSequence.reverseSnapshot, sequential, $model", e)
        check(e.failure == null) { "checker failure" }
        check(e.exceptions.isEmpty()) { "exceptions: ${e.exceptions}" }
        verify(model.toString(), e.values)
    }

    /** No model checker at all: the program is sequential, so this is a plain unit test on real memory. */
    @Test fun classic() = verify("plain JVM", listOf(staleReverseSnapshotReport()))

    @Test fun sc() = explored(Model.SC)
    @Test fun jmm() = explored(Model.JMM)
}
