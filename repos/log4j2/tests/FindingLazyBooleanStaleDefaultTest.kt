// log4j-api 2.26.1 — LazyBoolean.getAsBoolean() returns the default `false` although the supplier always answers
// `true`: two threads ask for the value for the first time at the same time.
import org.apache.logging.log4j.util.LazyBoolean
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLazyBooleanStaleDefaultTest {
    private val lazy = LazyBoolean(TrueSupplier())

    @Operation fun get(): Boolean = lazy.getAsBoolean()

    // A fresh LazyBoolean; two threads call getAsBoolean() once each.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLazyBooleanStaleDefaultTest::get) }
                    thread { actor(FindingLazyBooleanStaleDefaultTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
