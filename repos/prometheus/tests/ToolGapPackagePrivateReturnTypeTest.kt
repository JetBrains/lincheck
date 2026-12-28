// Tool gap of Lincheck 64b0c39d (verifier's reproduction), not a finding of the library.
// Counter.Builder is public and inherits withoutExemplars() from the package-private StatefulMetric.Builder.
// The method returns the type variable B, erased to StatefulMetric$Builder, so the call site compiled here is
// `invokevirtual Counter$Builder.withoutExemplars()LStatefulMetric$Builder;` followed by `checkcast Counter$Builder`:
// it never names StatefulMetric$Builder as a class constant, and it runs on a plain JVM.
// Under sc and jmm, MethodCallTransformer passes the result through Injections.afterMethodCallReturnOrIntercepted
// and casts it back to the descriptor's return type (`unbox(returnType)`, a `checkcast StatefulMetric$Builder`),
// which this default-package class may not access: IllegalAccessError while the test instance is created.
// classic has the same cast only on the intercepted-result branch, which does not run, and passes.
import io.prometheus.metrics.core.metrics.Counter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapPackagePrivateReturnTypeTest {
    companion object { init { PromWarmUp.ensure() } }

    private val counter: Counter = Counter.builder(freshConfig()).name("c").withoutExemplars().build()

    @Operation fun name(): String? = counter.prometheusName

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapPackagePrivateReturnTypeTest::name) }
                    thread { actor(ToolGapPackagePrivateReturnTypeTest::name) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
