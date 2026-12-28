// Undertow 2.4.4.Final — the first run's F65 (JDK ConcurrentLinkedDeque, JDK-8256833) in Undertow's copy:
// pollFirst() removes an element that is no longer the first one.
// The scenario of repos/jdk/tests/FindingDequePollFirstTest.kt, unchanged: pollFirst() reads the item 1 of the only
// node and is preempted; addFirst(2) puts a new node in front and peekLast() still sees 1; pollFirst() then CASes
// the item of the second node and returns 1. The JDK rechecks "first.prev != null" (and still has a window between
// the recheck and the CAS); Undertow's copy has no recheck at all (FastConcurrentDirectDeque.java:914-924).
import io.undertow.util.FastConcurrentDirectDeque
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDirectDequeRemovesSecondTest {
    private val deque = FastConcurrentDirectDeque<Int>()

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
                initial { actor(FindingDirectDequeRemovesSecondTest::addLast, 1) }
                parallel {
                    thread { actor(FindingDirectDequeRemovesSecondTest::pollFirst) }
                    thread {
                        actor(FindingDirectDequeRemovesSecondTest::addFirst, 2)
                        actor(FindingDirectDequeRemovesSecondTest::peekLast)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
