// apollo-client 2.5.0 — PropertiesConfigFile.getContent() returns null for a file that always has content.
// getContent() (PropertiesConfigFile.java:52-57) checks m_contentCache, and returns m_contentCache.get() — a second
// read. A change that the repository thread delivers in between clears the cache (update(), line 48) before it
// refills it (AbstractConfigFile.java:117), so the second read can see null. ConfigFile.getContent() promises
// "file content, null if there is no content" (ConfigFile.java:27-28); k=1 and k=2 both are content.
import com.ctrip.framework.apollo.internals.PropertiesConfigFile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPropertiesConfigFileNullContentTest {
    init { Warmup.ensure() }

    private val file = PropertiesConfigFile("hunt", "application", FixedConfigRepository(props("k", "1")))

    @Operation fun getContent(): String? = file.content

    @Operation fun change(v: Int) = file.onRepositoryChange("hunt", "application", props("k", v.toString()))

    // The cache is filled before the parallel part; one reader against one change.
    // Sequentially the reader gets "k=1\n" or "k=2\n".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingPropertiesConfigFileNullContentTest::getContent) }
                parallel {
                    thread { actor(FindingPropertiesConfigFileNullContentTest::getContent) }
                    thread { actor(FindingPropertiesConfigFileNullContentTest::change, 2) }
                }
                post { actor(FindingPropertiesConfigFileNullContentTest::getContent) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
