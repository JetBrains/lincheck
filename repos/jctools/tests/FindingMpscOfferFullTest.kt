// JCTools 4.0.7 — MpscArrayQueue: offer() reports "full" for a queue that a completed poll() has emptied.
import org.jctools.queues.MpscArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMpscOfferFullTest {
    private val q = MpscArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; the consumer polls twice while a producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingMpscOfferFullTest::offer, 0) }
                parallel {
                    thread { actor(FindingMpscOfferFullTest::poll); actor(FindingMpscOfferFullTest::poll) }
                    thread { actor(FindingMpscOfferFullTest::offer, 1); actor(FindingMpscOfferFullTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
