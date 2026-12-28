// apollo-client 2.5.0 — DefaultConfig: two concurrent repository changes. onRepositoryChange() is synchronized
// (DefaultConfig.java:245), so the two changes are serialized and the last one wins: the final read returns 2 or 3.
// Probe for the "invalid interleaving" that sc and jmm reported for DefaultConfigTest's (and PropertiesConfigFileTest's)
// random scenario 2 (change(2), change(2) || change(2), change(3)), whose minimization did not finish in 120 s.
import com.ctrip.framework.apollo.internals.DefaultConfig
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DefaultConfigConcurrentChangeTest {
    init { Warmup.ensure() }

    private val config = DefaultConfig("hunt", "application", FixedConfigRepository(props(KEY, "1")))

    @Operation fun getIntProperty(): Int = config.getIntProperty(KEY, -1)

    @Operation fun change(v: Int) = config.onRepositoryChange("hunt", "application", props(KEY, v.toString()))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(DefaultConfigConcurrentChangeTest::getIntProperty) }
                parallel {
                    thread { actor(DefaultConfigConcurrentChangeTest::change, 2) }
                    thread { actor(DefaultConfigConcurrentChangeTest::change, 3) }
                }
                post { actor(DefaultConfigConcurrentChangeTest::getIntProperty) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
