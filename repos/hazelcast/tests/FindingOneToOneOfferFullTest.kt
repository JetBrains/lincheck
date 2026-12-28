// Hazelcast 5.7.0 — com.hazelcast.internal.util.concurrent.OneToOneConcurrentArrayQueue ("Single producer to single
// consumer concurrent queue backed by an array. Adapted from the Agrona project."): offer() reports "full" and
// poll() reports "empty" in the same execution of a capacity-2 queue that holds one element in between.
// The first run found the same store-buffering outcome in Agrona's original (rejected as BY-DESIGN).
import com.hazelcast.internal.util.concurrent.OneToOneConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingOneToOneOfferFullTest {
    private val q = OneToOneConcurrentArrayQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; the consumer polls twice while the producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingOneToOneOfferFullTest::offer, 0) }
                parallel {
                    thread { actor(FindingOneToOneOfferFullTest::poll); actor(FindingOneToOneOfferFullTest::poll) }
                    thread { actor(FindingOneToOneOfferFullTest::offer, 1); actor(FindingOneToOneOfferFullTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
