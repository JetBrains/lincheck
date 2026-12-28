// Netty 4.2.21.Final — PlatformDependent.newFixedMpscQueue(capacity): on JDK 17 with Unsafe this is the shaded
// io.netty.util.internal.shaded.org.jctools.queues.MpscArrayQueue (JCTools 4.0.7).
// Contract (PlatformDependent Javadoc): "Create a new Queue which is safe to use for multiple producers
// (different threads) and a single consumer (one thread!) with the given fixes capacity."
// One test that the shaded copy behaves like the upstream class (see ../jctools, finding F1).
import io.netty.util.internal.PlatformDependent
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Queue

class ShadedMpscArrayQueueTest {
    companion object { init { NettyWarmUp.touch() } }

    private val q: Queue<Int> = PlatformDependent.newFixedMpscQueue(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    // Random scenarios plus the scenario of jctools F1: one element in a queue of capacity 2,
    // the consumer polls twice while a producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(ShadedMpscArrayQueueTest::offer, 0) }
                parallel {
                    thread { actor(ShadedMpscArrayQueueTest::poll); actor(ShadedMpscArrayQueueTest::poll) }
                    thread { actor(ShadedMpscArrayQueueTest::offer, 1); actor(ShadedMpscArrayQueueTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
