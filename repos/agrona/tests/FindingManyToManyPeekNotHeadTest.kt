// Agrona 2.7.1 — ManyToManyConcurrentArrayQueue: peek() returns an element that is not the head of the queue.
// Run with HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED
//                         -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote" (see RESULT.md).
import org.agrona.concurrent.ManyToManyConcurrentArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingManyToManyPeekNotHeadTest {
    private val q = ManyToManyConcurrentArrayQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    /**
     * `peek() == 3`. The queue holds 1 and 2 when the parallel part starts and nobody removes 2,
     * so 3 is never at the head: the only sequential result is `false`.
     * (Reporting a Boolean keeps the `peek() == null` outcome of FindingManyToManyPeekNullTest out of this test.)
     */
    @Operation fun peekIsThree(): Boolean = q.peek() == 3

    // [1, 2]; one thread polls 1 and offers 3 (into the slot 1 occupied) while another thread peeks.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingManyToManyPeekNotHeadTest::offer, 1); actor(FindingManyToManyPeekNotHeadTest::offer, 2) }
                parallel {
                    thread { actor(FindingManyToManyPeekNotHeadTest::poll); actor(FindingManyToManyPeekNotHeadTest::offer, 3) }
                    thread { actor(FindingManyToManyPeekNotHeadTest::peekIsThree) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
