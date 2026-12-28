// Lincheck report gap met with SimpleCache.get(key, supplier), which calls get(key, null, supplier), which calls
// get(key): the classic trace folds nested calls of methods with the same name ("[recursive call x N times]") and
// drops the events that the outer frames run after the innermost call returns, with the thread switches among
// them, so the printed interleaving cannot produce the printed results (out/logs/ToolGapRecursiveTraceTest.classic.log).
// Reproducer: a lost update, with three nested calls named get like SimpleCache's: the racing read is in the
// innermost call, the racing write in the middle one after the nested call returns.
// (A first version with two levels and an innermost call without events printed a complete trace:
// out/logs/v1-toolgap-two-levels/.)
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class RecursiveCallBox {
    private var value = 0

    fun get(): Int = get(1)

    fun get(delta: Int): Int {
        val seen = get(delta, false)    // the racing read is inside this nested call
        value = seen + delta            // the racing write comes after it returns
        return seen
    }

    fun get(delta: Int, unused: Boolean): Int = value
}

class ToolGapRecursiveTraceTest {
    private val box = RecursiveCallBox()

    @Operation fun inc(): Int = box.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapRecursiveTraceTest::inc) }
                    thread { actor(ToolGapRecursiveTraceTest::inc) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
