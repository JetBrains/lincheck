// OrientDB 3.2.58 — com.orientechnologies.orient.core.storage.impl.local.paginated.wal.common.deque.MPSCFAAArrayDequeue,
// the record queue of the write-ahead log CASDiskWriteAheadLog (CASDiskWriteAheadLog.java:86): a fetch-and-add
// array queue for many producers and one consumer. offer() claims a slot with getAndIncrement on the node's
// enqidx and fills it with a CAS (MPSCFAAArrayDequeue.java:22, 40); poll() bumps the volatile deqidx and swaps
// the slot to a `taken` marker, skipping slots whose producer has not stored yet (lines 64-70).
// Thread roles as in the WAL: every logging thread offers and reads the last record (peekLast after offer,
// CASDiskWriteAheadLog.java:1202-1204, 1385); reader threads call peekFirst (lines 419, 671); only the WAL
// writer thread polls and peeks (lines 1686, 1836) — poll and peek share one non-parallel group.
// Scenarios stay inside the first node (1024 slots, Node.java:8).
import com.orientechnologies.orient.core.storage.impl.local.paginated.wal.common.deque.MPSCFAAArrayDequeue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class MPSCFAAArrayDequeueTest {
    private val q = MPSCFAAArrayDequeue<Int>()

    @Operation fun offer(x: Int) { q.offer(x) }
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()
    @Operation fun peekFirst(): Int? = q.peekFirst()?.item
    @Operation fun peekLast(): Int? = q.peekLast()?.item

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The consumer polls past a slot whose producer has claimed it but not stored yet,
            // while the producer reads the tail after its own offer.
            addCustomScenario {
                initial { actor(MPSCFAAArrayDequeueTest::offer, 1) }
                parallel {
                    thread { actor(MPSCFAAArrayDequeueTest::poll); actor(MPSCFAAArrayDequeueTest::poll) }
                    thread { actor(MPSCFAAArrayDequeueTest::offer, 2); actor(MPSCFAAArrayDequeueTest::peekLast) }
                }
                post { actor(MPSCFAAArrayDequeueTest::peekFirst) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
