// Tool gap G2 (verifier's reduction): random scenario 5 of CachedCompositePropertySourceTest as one custom scenario.
// The classic checker fails it; sc reported "exploration exhausted" without a failure on it.
// Results the bug can produce here: T1 names() = "a,b", names() = "a,b"; T2 names() = "a,b", update(3).
// They have a sequential witness (T1's two calls, T2's names(), then update(3)) unless T1's second names() started
// after update(3) had returned, so the only violation this scenario can show is one of real-time order.
// Minimization is off so that the classic report shows this scenario's own results.
import com.ctrip.framework.apollo.model.ConfigChangeEvent
import com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections

class ToolGapScRealTimeOrderTest {
    init { Warmup.ensure() }

    private val source = SnapshotPropertySource("application")
    private val composite = CachedCompositePropertySource("ApolloPropertySources").also { it.addPropertySource(source) }

    @Operation fun names(): String = render(composite.propertyNames)

    @Operation fun update(v: Int) {
        source.keys = snapshotOf(v)
        composite.onChange(ConfigChangeEvent("hunt", "application", Collections.emptyMap()))
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ToolGapScRealTimeOrderTest::update, 2) }
                parallel {
                    thread {
                        actor(ToolGapScRealTimeOrderTest::names)
                        actor(ToolGapScRealTimeOrderTest::names)
                    }
                    thread {
                        actor(ToolGapScRealTimeOrderTest::names)
                        actor(ToolGapScRealTimeOrderTest::update, 3)
                    }
                }
                post { actor(ToolGapScRealTimeOrderTest::update, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
