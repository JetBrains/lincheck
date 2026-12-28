// Agrona 2.7.1 — ManyToManyConcurrentArrayQueue: offer() reports "full" and poll() reports "empty"
// in the same execution of a capacity-2 queue that holds exactly one element in between.
// Run with HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED
//                         -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote" (see RESULT.md).
import org.agrona.concurrent.ManyToManyConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingManyToManyOfferFullTest {
    private val q = ManyToManyConcurrentArrayQueue<Int>(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // One element in a queue of capacity 2; one consumer polls twice while one producer offers twice.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingManyToManyOfferFullTest::offer, 0) }
                parallel {
                    thread { actor(FindingManyToManyOfferFullTest::poll); actor(FindingManyToManyOfferFullTest::poll) }
                    thread { actor(FindingManyToManyOfferFullTest::offer, 1); actor(FindingManyToManyOfferFullTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
