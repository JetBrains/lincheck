// log4j-api 2.26.1 — Lazy.lazy(supplier) (LazyUtil.SafeLazy), the strict twin of Lazy.pure: the same scenario as
// FindingPureLazyUnsafePublicationTest, but the value field is volatile and the supplier runs under a lock.
// Lazy.lazy is what log4j-core uses (Log4jProvider, BasicContextSelector, ClassLoaderContextSelector).
import org.apache.logging.log4j.util.Lazy
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SafeLazyPublicationTest {
    private val lazy: Lazy<IntArray> = Lazy.lazy(TableSupplier())

    @Operation fun first(): Int = lazy.value()[0]
    @Operation fun isInitialized(): Boolean = lazy.isInitialized

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(SafeLazyPublicationTest::first) }
                    thread { actor(SafeLazyPublicationTest::first) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(SafeLazyPublicationTest::first) }
                    thread { actor(SafeLazyPublicationTest::isInitialized); actor(SafeLazyPublicationTest::first) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
