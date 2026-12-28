// Conversant Disruptor 1.2.21 — ConcurrentStack: push/pop under a sequence lock, peek as an optimistic read.
import com.conversantmedia.util.concurrent.ConcurrentStack
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * "Concurrent "lock-free" version of a stack." Capacity 2, all operations from any thread.
 */
class ConcurrentStackTest {
    private val s = ConcurrentStack<Int>(2)

    @Operation fun push(x: Int): Boolean = s.push(x)
    @Operation fun pop(): Int? = s.pop()
    @Operation fun peek(): Int? = s.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}
