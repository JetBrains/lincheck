// Undertow 2.4.4.Final — io.undertow.util.FastConcurrentDirectDeque (a copy of the JSR166 ConcurrentLinkedDeque,
// "revision 1.88 ... the version used in JDK 9 b156", with VarHandles), checked for linearizability under SC and
// under the relaxed Java memory model.
// Same operations and options as the first run's repos/jdk/tests/LinkedDequeTest.kt, which passes for the JDK 17
// ConcurrentLinkedDeque: a difference here comes from the copy, not from the algorithm as the JDK ships it today.
// prev/next/item are volatile fields; the copy writes them with plain sets before the publishing CAS
// (FastConcurrentDirectDeque.java:303, 325, 357) and self-links unlinked nodes with setRelease (478-479, 504-505, 539-540).
import io.undertow.util.FastConcurrentDirectDeque
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DirectDequeTest {
    private val deque = FastConcurrentDirectDeque<Int>()

    @Operation fun addFirst(x: Int) = deque.addFirst(x)
    @Operation fun addLast(x: Int) = deque.addLast(x)
    @Operation fun pollFirst(): Int? = deque.pollFirst()
    @Operation fun pollLast(): Int? = deque.pollLast()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
