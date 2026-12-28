// apm-datacarrier 8.8.1 (same source in OAP library-datacarrier-queue 8.9.0 – 9.6.0) — buffer.Buffer:
// one producer saves one element while the single consumer drains.
// The slot is written and read with plain array accesses only, so nothing orders the producer's
// initialisation of the element before the consumer's use of it.
import org.apache.skywalking.oap.server.library.datacarrier.buffer.BufferStrategy
import org.apache.skywalking.oap.server.library.datacarrier.buffer.Channels
import org.apache.skywalking.oap.server.library.datacarrier.partition.SimpleRollingPartitioner
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBufferUnsafeHandoffTest {
    private val buffer = newAgentBuffer<Payload?>(1)

    @Operation(nonParallelGroup = "producer") fun save(x: Int): Boolean {
        val p = Payload()
        p.v = x
        return buffer.save(p)
    }

    /**
     * The `v` field of every drained element, read by the consumer thread itself.
     * Null elements are skipped on purpose: this test isolates "the element is there but its field is not";
     * the other outcomes of the same race are enumerated by AgentBufferHandoffLitmusTest.
     */
    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int> =
        ArrayList<Payload?>().also { buffer.obtain(it) }.mapNotNull { it?.v }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBufferUnsafeHandoffTest::save, 1) }
                    thread { actor(FindingBufferUnsafeHandoffTest::obtain) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * The same hand-off on the OAP 10.1.0 buffer (ArrayBlockingQueueBuffer, the replacement of `Buffer` since 9.7.0),
 * with nothing skipped and a second drain after both threads have finished:
 * offer() and drainTo() run under one lock, which orders the producer's writes before the consumer's reads.
 */
class HandoffArrayBlockingQueueTwinTest {
    private val buffer = Channels<Payload?>(1, 1, SimpleRollingPartitioner<Payload?>(), BufferStrategy.IF_POSSIBLE).getBuffer(0)

    @Operation(nonParallelGroup = "producer") fun save(x: Int): Boolean {
        val p = Payload()
        p.v = x
        return buffer.save(p)
    }

    /** The `v` field of every drained element; `null` stands for a null element. */
    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int?> =
        ArrayList<Payload?>().also { buffer.obtain(it) }.map { it?.v }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(HandoffArrayBlockingQueueTwinTest::save, 1) }
                    thread { actor(HandoffArrayBlockingQueueTwinTest::obtain) }
                }
                post { actor(HandoffArrayBlockingQueueTwinTest::obtain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
