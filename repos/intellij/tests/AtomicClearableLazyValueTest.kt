// JetBrains/intellij-community c181c0d2 — com.intellij.openapi.util.AtomicClearableLazyValue
// (the thread-safe flavour of ClearableLazyValue, also returned by ClearableLazyValue.createAtomic).
// getValue() and drop() are synchronized; isCached() is "Not synchronized on purpose to avoid freezes"
// and reads the non-volatile field ClearableLazyValue.myValue without the monitor.
import com.intellij.openapi.util.AtomicClearableLazyValue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * A lazy value whose compute() returns the number of the computation (1, 2, ...), so that a recomputation
 * after drop() is visible in the results. compute() runs only inside getValue(), i.e. under the monitor of
 * the lazy value, so the counter is not a shared-memory race of the test.
 */
class CountingLazyValue : AtomicClearableLazyValue<Int>() {
    private var computations = 0
    override fun compute(): Int = ++computations
}

/**
 * Minimized scenario: one thread computes the value while another asks isCached() twice.
 * No drop() runs, so once isCached() has returned true it must stay true.
 */
class FindingAtomicClearableLazyIsCachedTest {
    private val lazy = CountingLazyValue()

    @Operation fun getValue(): Int = lazy.value
    @Operation fun isCached(): Boolean = lazy.isCached

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAtomicClearableLazyIsCachedTest::getValue) }
                    thread {
                        actor(FindingAtomicClearableLazyIsCachedTest::isCached)
                        actor(FindingAtomicClearableLazyIsCachedTest::isCached)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** All three operations, random scenarios. */
class AtomicClearableLazyValueTest {
    private val lazy = CountingLazyValue()

    @Operation fun getValue(): Int = lazy.value
    @Operation fun isCached(): Boolean = lazy.isCached
    @Operation fun drop() = lazy.drop()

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
