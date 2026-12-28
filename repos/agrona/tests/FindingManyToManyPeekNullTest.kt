// Agrona 2.7.1 — ManyToManyConcurrentArrayQueue: peek() returns null although the queue is never empty.
// Run with HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED
//                         -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote" (see RESULT.md).
import org.agrona.concurrent.ManyToManyConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingManyToManyPeekNullTest {
    private val q = ManyToManyConcurrentArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()

    // Two elements; one consumer polls once while another thread peeks: an element is always present,
    // and no offer is in progress.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingManyToManyPeekNullTest::offer, 1); actor(FindingManyToManyPeekNullTest::offer, 2) }
                parallel {
                    thread { actor(FindingManyToManyPeekNullTest::poll) }
                    thread { actor(FindingManyToManyPeekNullTest::peek) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
