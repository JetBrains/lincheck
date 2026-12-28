// Apache Ignite 2.18.0 — org.jsr166.ConcurrentLinkedDeque8: the first run's JDK finding (JDK-8256833) in Ignite's copy.
// The same custom scenario as repos/jdk/tests/FindingDequePollFirstTest.kt: pollFirst() reads the item of the first
// live node and only later CASes it to null; an addFirst() in between makes it remove an element that is no longer
// the first one. Ignite's copy (JSR-166 CVS revision 1.33) has not even the "recheck for linearizability" of the JDK.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.jsr166.ConcurrentLinkedDeque8
import org.junit.Test

class FindingDeque8PollFirstTest {
    private val deque = ConcurrentLinkedDeque8<Int>()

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
                initial { actor(FindingDeque8PollFirstTest::addLast, 1) }
                parallel {
                    thread { actor(FindingDeque8PollFirstTest::pollFirst) }
                    thread {
                        actor(FindingDeque8PollFirstTest::addFirst, 2)
                        actor(FindingDeque8PollFirstTest::peekLast)
                    }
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
            warm.addLast(1); warm.addFirst(2)
            check(warm.peekLast() == 1 && warm.pollFirst() == 2)
        }
    }
}
