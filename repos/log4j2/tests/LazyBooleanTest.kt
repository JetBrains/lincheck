// log4j-api 2.26.1 — LazyBoolean: a boolean computed once by a supplier, behind a ReentrantLock and two volatile
// fields (`initialized`, `value`). Its only user in Log4j is LoaderUtil.GET_CLASS_LOADER_DISABLED, a static field
// read by every thread that resolves a class loader.
import org.apache.logging.log4j.util.LazyBoolean
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.BooleanSupplier

/**
 * The supplier of the lazy value; it always answers `true`
 * (what `LoaderUtil.GET_CLASS_LOADER_DISABLED` computes under a SecurityManager that denies `getClassLoader`).
 */
class TrueSupplier : BooleanSupplier {
    override fun getAsBoolean(): Boolean = true
}

class LazyBooleanTest {
    private val lazy = LazyBoolean(TrueSupplier())

    @Operation fun get(): Boolean = lazy.getAsBoolean()
    @Operation fun set(b: Boolean) = lazy.setAsBoolean(b)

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
