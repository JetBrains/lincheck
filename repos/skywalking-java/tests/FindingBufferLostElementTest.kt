// SkyWalking Java agent 9.6.0 (apm-agent-core; DataCarrier bundled as java-agent-datacarrier 9.6.0) —
// buffer.Channels.save -> buffer.Buffer.save with BufferStrategy.IF_POSSIBLE, the producer path of
// DataCarrier.produce in TraceSegmentServiceClient and LogReportServiceClient.
// The first run found this race in apm-datacarrier 8.8.1 (F41); this test checks the copy in the 9.6.0 agent.
import org.apache.skywalking.apm.commons.datacarrier.buffer.BufferStrategy
import org.apache.skywalking.apm.commons.datacarrier.buffer.Channels
import org.apache.skywalking.apm.commons.datacarrier.partition.SimpleRollingPartitioner
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBufferLostElementTest {
    // One channel of two slots: DataCarrier(1, 2, IF_POSSIBLE) without its EnvUtil lookups.
    private val channels = Channels<Int>(1, 2, SimpleRollingPartitioner<Int>(), BufferStrategy.IF_POSSIBLE)

    /** What DataCarrier.produce returns when no consumer driver is set. */
    @Operation fun produce(x: Int): Boolean = channels.save(x)

    /** The consumer thread's drain; sorted because the slot order is not the order of the produce() calls. */
    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int> =
        ArrayList<Int>().also { channels.getBuffer(0).obtain(it) }.sorted()

    // Two producers; the consumer drains after both have finished, so the non-atomic scan of obtain() plays no role.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBufferLostElementTest::produce, 2) }
                    thread { actor(FindingBufferLostElementTest::produce, 3); actor(FindingBufferLostElementTest::produce, 4) }
                }
                post { actor(FindingBufferLostElementTest::obtain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
