// JDK 17 — java.util.concurrent.ConcurrentLinkedDeque, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
// prev/next/item are volatile; unlinked nodes get their self-links and terminators with release-mode stores.
// peekFirst/peekLast are not in this class: with them the deque is not linearizable even under plain interleavings
// (FindingDequePollFirstTest), which would hide a relaxed-memory-only failure of the other operations.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedDeque

class LinkedDequeTest {
    private val deque = ConcurrentLinkedDeque<Int>()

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
