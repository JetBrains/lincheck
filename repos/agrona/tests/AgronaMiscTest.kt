// Agrona 2.7.1 — the remaining on-heap concurrent classes that do not sit on an AtomicBuffer.
// Run with HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED
//                         -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote" (see RESULT.md).
import org.agrona.concurrent.Agent
import org.agrona.concurrent.CachedEpochClock
import org.agrona.concurrent.DynamicCompositeAgent
import org.agrona.concurrent.SnowflakeIdGenerator
import org.agrona.concurrent.UnsafeBuffer
import org.agrona.concurrent.status.AtomicCounter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private fun defaultOptions() = LincheckSettings {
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
 * SnowflakeIdGenerator ("This implementation is lock-less") driven by a CachedEpochClock
 * ("Instances are threadsafe with the read being volatile"): ids from any thread, the clock is advanced by one thread
 * (`advance` is a read followed by a `lazySet`, i.e. a single-writer operation).
 */
class SnowflakeIdGeneratorTest {
    private val clock = CachedEpochClock().apply { update(1) }
    private val generator = SnowflakeIdGenerator(10, 12, 1, 0, clock)

    @Operation fun nextId(): Long = generator.nextId()
    @Operation fun time(): Long = clock.time()
    @Operation(nonParallelGroup = "clock") fun advance() = clock.advance(1)

    @Test fun classic() = Lincheck.runConcurrentTest(defaultOptions(), this::class.java)
    @Test fun sc() = defaultOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = defaultOptions().model(Model.JMM).checkOrFail(this::class.java)
}

class OneWorkAgent(private val name: String) : Agent {
    override fun doWork(): Int = 1
    override fun roleName(): String = name
}

/**
 * DynamicCompositeAgent: "This class is threadsafe for add and remove."
 * Add and remove requests come from any thread, the duty cycle (`doWork`) runs on one thread;
 * `doWork` returns the number of member agents (each reports one unit of work).
 */
@Param(name = "agent", gen = IntGen::class, conf = "0:1")
class DynamicCompositeAgentTest {
    private val agents = arrayOf(OneWorkAgent("a"), OneWorkAgent("b"))
    private val composite = DynamicCompositeAgent("composite").also { it.onStart() }

    @Operation fun tryAdd(@Param(name = "agent") i: Int): Boolean = composite.tryAdd(agents[i])
    @Operation fun tryRemove(@Param(name = "agent") i: Int): Boolean = composite.tryRemove(agents[i])
    @Operation fun hasAddAgentCompleted(): Boolean = composite.hasAddAgentCompleted()
    @Operation fun hasRemoveAgentCompleted(): Boolean = composite.hasRemoveAgentCompleted()
    @Operation(nonParallelGroup = "dutyCycle") fun doWork(): Int = composite.doWork()

    @Test fun classic() = Lincheck.runConcurrentTest(defaultOptions(), this::class.java)
    @Test fun sc() = defaultOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = defaultOptions().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * AtomicCounter over an UnsafeBuffer that wraps a heap byte[]: only the operations documented as atomic
 * ("Perform an atomic increment that will not lose updates across threads", getAndAdd, getAndSet, compareAndSet)
 * with the volatile get/set. The counter is a long read and written inside a byte[], which the checker
 * does not model (GUIDE §5) — this class probes whether that gap bites here.
 */
@Param(name = "v", gen = IntGen::class, conf = "0:2")
class AtomicCounterTest {
    private val counter = AtomicCounter(UnsafeBuffer(ByteArray(128)), 0)

    @Operation fun increment(): Long = counter.increment()
    @Operation fun getAndAdd(@Param(name = "v") d: Int): Long = counter.getAndAdd(d.toLong())
    @Operation fun getAndSet(@Param(name = "v") v: Int): Long = counter.getAndSet(v.toLong())
    @Operation fun compareAndSet(@Param(name = "v") e: Int, @Param(name = "v") u: Int): Boolean =
        counter.compareAndSet(e.toLong(), u.toLong())
    @Operation fun set(@Param(name = "v") v: Int) = counter.set(v.toLong())
    @Operation fun get(): Long = counter.get()

    @Test fun classic() = Lincheck.runConcurrentTest(defaultOptions(), this::class.java)
    @Test fun sc() = defaultOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = defaultOptions().model(Model.JMM).checkOrFail(this::class.java)
}
