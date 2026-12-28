// Signal-Android @a012ce59 — ResettableLazy.getValue() returns the UNINITIALIZED sentinel when reset() runs
// between its check (ResettableLazy.kt:29) and its return (line 38); the caller's cast then throws ClassCastException.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.core.util.ResettableLazy

class FindingResettableLazyResetTest {
    // Written only by the initializer, which ResettableLazy runs under its own monitor.
    private var created = 0
    private val holder = ResettableLazy { ++created }
    private val value: Int by holder

    @Operation fun get(): Int = value
    @Operation fun reset() = holder.reset()

    // The value is initialised (1); one thread reads it while another resets it.
    // Every sequential order gives get() = 1 or 2; no order makes get() throw.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingResettableLazyResetTest::get) }
                parallel {
                    thread { actor(FindingResettableLazyResetTest::get) }
                    thread { actor(FindingResettableLazyResetTest::reset) }
                }
                post { actor(FindingResettableLazyResetTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads ResettableLazy and its companion (the UNINITIALIZED sentinel) once, outside the model checker.
        init {
            val warm = FindingResettableLazyResetTest()
            check(warm.get() == 1)
            warm.reset()
            check(warm.get() == 2)
        }
    }
}
