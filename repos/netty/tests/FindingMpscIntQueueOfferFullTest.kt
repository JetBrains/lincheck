// Netty 4.2.21.Final — MpscIntQueue: offer() reports "full" for a queue that a completed poll() has made room in.
import io.netty.util.concurrent.MpscIntQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMpscIntQueueOfferFullTest {
    companion object { init { NettyWarmUp.touch() } }

    // Capacity 2, "empty" value -1.
    private val q = MpscIntQueue.create(2, -1)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int = q.poll()

    // One element in a queue of capacity 2; the consumer polls twice while a producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingMpscIntQueueOfferFullTest::offer, 1) }
                parallel {
                    thread {
                        actor(FindingMpscIntQueueOfferFullTest::poll)
                        actor(FindingMpscIntQueueOfferFullTest::poll)
                    }
                    thread {
                        actor(FindingMpscIntQueueOfferFullTest::offer, 2)
                        actor(FindingMpscIntQueueOfferFullTest::offer, 3)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
