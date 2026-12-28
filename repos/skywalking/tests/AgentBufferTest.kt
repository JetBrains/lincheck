// SkyWalking agent-side twin, apm-datacarrier 8.8.1 — buffer.Buffer, the "self implementation ring queue":
// plain Object[] slots, an AtomicRangeInteger slot index, strategy IF_POSSIBLE.
// (The same source file was shipped by the OAP in library-datacarrier-queue 8.9.0 – 9.6.0.)
//
// Threading contract (ConsumeDriver.allocateBuffer2Thread): any number of producers call save(),
// each buffer is drained by exactly one consumer thread.
import org.apache.skywalking.apm.commons.datacarrier.buffer.BufferStrategy
import org.apache.skywalking.apm.commons.datacarrier.buffer.Channels
import org.apache.skywalking.apm.commons.datacarrier.buffer.QueueBuffer
import org.apache.skywalking.apm.commons.datacarrier.partition.SimpleRollingPartitioner
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Buffer's constructor is package-private: the public way to get one is a one-channel IF_POSSIBLE [Channels]. */
fun <T> newAgentBuffer(slots: Int): QueueBuffer<T> =
    Channels<T>(1, slots, SimpleRollingPartitioner<T>(), BufferStrategy.IF_POSSIBLE).getBuffer(0)

private fun bufferOptions() = LincheckSettings {
    modelChecking()
    scenarioGeneration {
        randomScenarios = 30
        invocationsPerScenario = 3000
        threads = 2
        operationsPerThread = 2
        operationsBefore = 1
        operationsAfter = 1
    }
}

/**
 * One slot, one producer thread, one consumer thread.
 * With a single slot obtain() inspects one location, so it is not affected by the non-atomic scan over several slots.
 */
@Param(name = "x", gen = IntGen::class, conf = "1:5")
class AgentBufferSpscTest {
    private val buffer = newAgentBuffer<Int?>(1)

    @Operation(nonParallelGroup = "producer") fun save(@Param(name = "x") x: Int): Boolean = buffer.save(x)
    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int?> = ArrayList<Int?>().also { buffer.obtain(it) }

    @Test fun classic() = Lincheck.runConcurrentTest(bufferOptions(), this::class.java)
    @Test fun sc() = bufferOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = bufferOptions().model(Model.JMM).checkOrFail(this::class.java)
}

/** One slot, several producer threads, one consumer thread: the configuration the agent uses. */
@Param(name = "x", gen = IntGen::class, conf = "1:5")
class AgentBufferMpscTest {
    private val buffer = newAgentBuffer<Int?>(1)

    @Operation fun save(@Param(name = "x") x: Int): Boolean = buffer.save(x)
    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int?> = ArrayList<Int?>().also { buffer.obtain(it) }

    @Test fun classic() = Lincheck.runConcurrentTest(bufferOptions(), this::class.java)
    @Test fun sc() = bufferOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = bufferOptions().model(Model.JMM).checkOrFail(this::class.java)
}
