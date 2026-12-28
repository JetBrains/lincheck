// Apache Ignite 2.18.0 — org.jsr166.ConcurrentLinkedDeque8: pollFirst() returns the last element of a deque whose
// first element was added before it (the shape of JDK-8188900, fixed in the JDK 10 ConcurrentLinkedDeque and in
// JSR-166 after revision 1.33, the revision Ignite copied).
// pollFirst() finds the first node once and then only walks forward; a node linked in front of it is never seen.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.jsr166.ConcurrentLinkedDeque8
import org.junit.Test

class FindingDeque8AddFirstAddLastTest {
    private val deque = ConcurrentLinkedDeque8<Int>()

    @Operation fun addFirst(x: Int) = deque.addFirst(x)
    @Operation fun addLast(x: Int) = deque.addLast(x)
    @Operation fun pollFirst(): Int? = deque.pollFirst()

    // An empty deque; one thread adds 0 at the front and then 42 at the back, the other polls the front.
    // Every sequential order lets pollFirst() return null or 0, never 42.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingDeque8AddFirstAddLastTest::addFirst, 0)
                        actor(FindingDeque8AddFirstAddLastTest::addLast, 42)
                    }
                    thread { actor(FindingDeque8AddFirstAddLastTest::pollFirst) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ConcurrentLinkedDeque8<Int>()
            warm.addFirst(0); warm.addLast(42)
            check(warm.pollFirst() == 0 && warm.pollFirst() == 42)
        }
    }
}
