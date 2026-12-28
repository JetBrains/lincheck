// Signal-Android @a012ce59 — core-util-jvm org.signal.core.util.ResettableLazy:
// a double-checked lazy value (volatile field + synchronized initialisation) with an unsynchronized reset().
// The value is read through a delegated property, as AppDependencies and NetworkDependenciesModule read theirs.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.core.util.ResettableLazy

class ResettableLazyTest {
    // Written only by the initializer, which ResettableLazy runs under its own monitor.
    private var created = 0
    private val holder = ResettableLazy { ++created }
    private val value: Int by holder

    @Operation fun get(): Int = value
    @Operation fun reset() = holder.reset()
    @Operation fun isInitialized(): Boolean = holder.isInitialized()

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

    companion object {
        // Loads ResettableLazy and its companion (the UNINITIALIZED sentinel) once, outside the model checker.
        init {
            val warm = ResettableLazyTest()
            check(warm.get() == 1)
            warm.reset()
            check(!warm.isInitialized() && warm.get() == 2)
        }
    }
}
