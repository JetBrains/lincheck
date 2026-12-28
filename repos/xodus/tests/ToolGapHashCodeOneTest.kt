// Lincheck defect, no library involved: a value-based hashCode() of 1 becomes 0 for an object created in the
// analysed code. The object tracker overwrites the identity hash of every new object with 1, and
// Injections.hashCodeDeterministic returns 0 whenever obj.hashCode() == System.identityHashCode(obj).
// Expected: hash(1) = 1, hash(2) = 2. Observed under classic, sc and jmm: hash(1) = 0.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapHashCodeOneTest {
    data class Key(val v: Int)   // hashCode() == v

    @Operation fun hash(v: Int): Int = Key(v).hashCode()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapHashCodeOneTest::hash, 1) }
                    thread { actor(ToolGapHashCodeOneTest::hash, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
