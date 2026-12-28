// apollo-client 2.5.0 — DefaultConfig: a reader sees the new value through getProperty() and then the old one
// through getIntProperty(). onRepositoryChange() publishes the new properties snapshot (DefaultConfig.java:288)
// before it clears the typed-value caches (line 289, AbstractConfig.java:445-454); getIntProperty() returns a
// cached value without taking the monitor (AbstractConfig.java:403-411), getProperty() reads the snapshot.
import com.ctrip.framework.apollo.internals.DefaultConfig
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDefaultConfigReadSkewTest {
    init { Warmup.ensure() }

    private val config = DefaultConfig("hunt", "application", FixedConfigRepository(props(KEY, "1")))

    @Operation fun getProperty(): String? = config.getProperty(KEY, null)

    @Operation fun getIntProperty(): Int = config.getIntProperty(KEY, -1)

    @Operation fun change(v: Int) = config.onRepositoryChange("hunt", "application", props(KEY, v.toString()))

    // The int cache holds 1 before the parallel part. Sequentially the reader gets ("1", 1), ("1", 2) or ("2", 2).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingDefaultConfigReadSkewTest::getIntProperty) }
                parallel {
                    thread {
                        actor(FindingDefaultConfigReadSkewTest::getProperty)
                        actor(FindingDefaultConfigReadSkewTest::getIntProperty)
                    }
                    thread { actor(FindingDefaultConfigReadSkewTest::change, 2) }
                }
                post { actor(FindingDefaultConfigReadSkewTest::getIntProperty) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
