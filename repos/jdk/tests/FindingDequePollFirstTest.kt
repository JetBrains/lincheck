// JDK 17 — ConcurrentLinkedDeque: pollFirst() removes the second element of the deque.
// pollFirst() rechecks that its start node is still the first node (first.prev == null) and only then CASes the
// item; an addFirst() between the recheck and the CAS makes it remove an element that is no longer the first one.
// Known upstream as JDK-8256833; fails under plain interleavings.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedDeque

class FindingDequePollFirstTest {
    private val deque = ConcurrentLinkedDeque<Int>()

    @Operation fun addFirst(x: Int) = deque.addFirst(x)
    @Operation fun addLast(x: Int) = deque.addLast(x)
    @Operation fun pollFirst(): Int? = deque.pollFirst()
    @Operation fun peekLast(): Int? = deque.peekLast()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingDequePollFirstTest::addLast, 1) }
                parallel {
                    thread { actor(FindingDequePollFirstTest::pollFirst) }
                    thread {
                        actor(FindingDequePollFirstTest::addFirst, 2)
                        actor(FindingDequePollFirstTest::peekLast)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
