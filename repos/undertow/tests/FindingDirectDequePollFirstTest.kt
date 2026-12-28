// Undertow 2.4.4.Final — FastConcurrentDirectDeque.pollFirst() returns the element at the end of the deque
// although another element is in front of it the whole time.
// The scenario is the JDK's regression test for JDK-8188900 ("ConcurrentLinkedDeque linearizability",
// test/jdk/java/util/concurrent/tck/ConcurrentLinkedDequeTest.java, testBug8188900): an empty deque,
// one thread runs addFirst(0); addLast(42), the other pollFirst(), which may return null or 0 but never 42.
// The JDK fixed it in October 2017 (commit 10dded5f) by rechecking "first.prev != null" before taking an item;
// Undertow's copy is based on the JDK 9 b156 code and has no recheck (FastConcurrentDirectDeque.java:914-924).
import io.undertow.util.FastConcurrentDirectDeque
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDirectDequePollFirstTest {
    private val deque = FastConcurrentDirectDeque<Int>()

    @Operation fun addFirst(x: Int) = deque.addFirst(x)
    @Operation fun addLast(x: Int) = deque.addLast(x)
    @Operation fun pollFirst(): Int? = deque.pollFirst()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDirectDequePollFirstTest::pollFirst) }
                    thread {
                        actor(FindingDirectDequePollFirstTest::addFirst, 0)
                        actor(FindingDirectDequePollFirstTest::addLast, 42)
                    }
                }
                post { actor(FindingDirectDequePollFirstTest::pollFirst) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
