// Tool-gap probe, second half of ToolGapWaitInOperationTest: the same wait/notify box, but with DefaultRequestFuture's
// bug — the volatile flag is written before the value — so get() can return null. ToolGapWaitInOperationTest (correct
// box) passes; if this one times out instead of reporting get(): null, the checkers hang after finding a failure in
// an execution that blocks in Object.wait() — which is what FindingDefaultRequestFutureTest did under all three.
// Expected (no tool gap): FAIL with get(): null under all three checkers.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class EarlyFlagWaitBox {
    @Volatile private var done = false
    private var value: String? = null

    fun set(v: String) {
        done = true
        value = v
        synchronized(this) { (this as Object).notifyAll() }
    }

    fun get(): String? {
        synchronized(this) {
            while (!done) (this as Object).wait()
        }
        return value
    }
}

class ToolGapWaitFailureHangTest {
    private val box = EarlyFlagWaitBox()

    @Operation fun set() = box.set("x")
    @Operation fun get(): String = box.get() ?: "null"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapWaitFailureHangTest::set) }
                    thread { actor(ToolGapWaitFailureHangTest::get) }
                }
                post { actor(ToolGapWaitFailureHangTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
