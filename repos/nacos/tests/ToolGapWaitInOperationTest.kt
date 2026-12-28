// Tool-gap probe: an untimed Object.wait() loop inside a Lincheck @Operation, the shape of
// DefaultRequestFuture.get() (FindingDefaultRequestFutureTest timed out under all three checkers without a report).
// The box is correct: the value is written before the volatile flag, the waiter checks the flag under its own monitor
// (synchronized(this) and this.wait(), as in DefaultRequestFuture).
// Expected: PASS under all three checkers; get() returns "x".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class WaitBox {
    @Volatile private var done = false
    private var value: String? = null
    fun set(v: String) {
        value = v
        done = true
        synchronized(this) { (this as Object).notifyAll() }
    }

    fun get(): String? {
        synchronized(this) {
            while (!done) (this as Object).wait()
        }
        return value
    }
}

class ToolGapWaitInOperationTest {
    private val box = WaitBox()

    @Operation fun set() = box.set("x")
    @Operation fun get(): String = box.get() ?: "null"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapWaitInOperationTest::set) }
                    thread { actor(ToolGapWaitInOperationTest::get) }
                }
                post { actor(ToolGapWaitInOperationTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
