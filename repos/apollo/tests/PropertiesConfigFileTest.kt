// apollo-client 2.5.0 — PropertiesConfigFile, the ConfigFile that ConfigService.getConfigFile(ns, Properties) returns.
// getContent() fills a lazily computed content cache (AtomicReference m_contentCache) with a check-then-set and reads
// the cache a second time to return it (PropertiesConfigFile.java:52-57); the repository thread replaces the
// properties and clears the cache in onRepositoryChange -> update() (AbstractConfigFile.java:105-117,
// PropertiesConfigFile.java:46-49), under the file's monitor, which getContent() does not take.
// Random scenarios over the reader API and the repository's change callback.
import com.ctrip.framework.apollo.internals.PropertiesConfigFile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "2:3")
class PropertiesConfigFileTest {
    init { Warmup.ensure() }

    // The namespace "application" holds k=1 when the file is created.
    private val file = PropertiesConfigFile("hunt", "application", FixedConfigRepository(props("k", "1")))

    /** An application thread reads the file content ("k=<v>\n"). */
    @Operation fun getContent(): String? = file.content

    @Operation fun hasContent(): Boolean = file.hasContent()

    /** The repository thread delivers a new release of the namespace: k=<v>. */
    @Operation fun change(@Param(name = "v") v: Int) =
        file.onRepositoryChange("hunt", "application", props("k", v.toString()))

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
