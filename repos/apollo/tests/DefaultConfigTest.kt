// apollo-client 2.5.0 — DefaultConfig (the Config behind ConfigService.getConfig) and its base AbstractConfig.
// getProperty() reads the AtomicReference<Properties> snapshot (DefaultConfig.java:113-119, 174-201).
// getIntProperty() creates its Guava cache with double-checked locking on a volatile field and caches parsed values
// under a version check: it reads m_configVersion, reads the property, and stores the parsed value only if the
// version is unchanged, under the config's monitor (AbstractConfig.java:122-140, 403-431). The repository thread's
// onRepositoryChange() (synchronized) publishes the new snapshot, then clears the caches and bumps the version
// (DefaultConfig.java:245-265, 286-289; AbstractConfig.java:445-454).
import com.ctrip.framework.apollo.internals.DefaultConfig
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** No system property or environment variable has this name, so DefaultConfig takes it from the repository. */
const val KEY = "hunt.key"

@Param(name = "v", gen = IntGen::class, conf = "2:3")
class DefaultConfigTest {
    init { Warmup.ensure() }

    private val config = DefaultConfig("hunt", "application", FixedConfigRepository(props(KEY, "1")))

    @Operation fun getProperty(): String? = config.getProperty(KEY, null)

    @Operation fun getIntProperty(): Int = config.getIntProperty(KEY, -1)

    /** The repository thread delivers a new release of the namespace: hunt.key=<v>. */
    @Operation fun change(@Param(name = "v") v: Int) =
        config.onRepositoryChange("hunt", "application", props(KEY, v.toString()))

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
