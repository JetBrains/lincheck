// Quasar 0.8.0 — SingleConsumerLinkedArrayObjectQueue (buffer of unbounded channels and of actor mailboxes;
// many producers, one consumer). Its relaxed accesses (setOpaque of head/next/prev, plain reads and writes of
// consumed slots) are confined to the consumer or race only with volatile reads that accept any non-null value,
// so no relaxed-memory finding is expected; the test is a coverage run.
import co.paralleluniverse.strands.queues.BasicSingleConsumerQueue
import co.paralleluniverse.strands.queues.SingleConsumerLinkedArrayObjectQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Class loading and static initialisers (VarHandle lookups, co.paralleluniverse.common.util.Debug)
// happen here, before a checker is attached. Twelve elements cross the block boundary (BLOCK_SIZE = 10).
private fun warmUp() {
    val q: BasicSingleConsumerQueue<Int> = SingleConsumerLinkedArrayObjectQueue<Int>()
    for (i in 1..12) q.enq(i)
    for (i in 1..13) q.poll()
}

@Param(name = "v", gen = IntGen::class, conf = "1:5")
class LinkedArrayQueueTest {
    private val q: BasicSingleConsumerQueue<Int> = SingleConsumerLinkedArrayObjectQueue<Int>()

    @Operation fun enq(@Param(name = "v") x: Int): Boolean = q.enq(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // Random scenarios stay inside the first block of ten slots. The custom scenario puts the consumer at the
    // last slot of a full block while one producer appends a new block (a single producer: with two, poll()
    // may return null while the first one links its block — "we'll get it next time" in the source).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial {
                    for (i in 1..10) actor(LinkedArrayQueueTest::enq, i)
                    for (i in 1..9) actor(LinkedArrayQueueTest::poll)
                }
                parallel {
                    thread { actor(LinkedArrayQueueTest::poll); actor(LinkedArrayQueueTest::poll) }
                    thread { actor(LinkedArrayQueueTest::enq, 11); actor(LinkedArrayQueueTest::enq, 12) }
                }
                post { actor(LinkedArrayQueueTest::poll); actor(LinkedArrayQueueTest::poll) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
