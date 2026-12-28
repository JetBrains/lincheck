// apollo-client 2.5.0 — PropertiesConfigFile keeps serving the content of the previous release after a change.
// The first getContent() on a fresh file finds the cache empty and computes the content from m_configProperties
// (PropertiesConfigFile.java:53-54, 59-65); its cache store at line 54 is a plain set. A change that the repository
// thread completes between the computation and the store (update() replaces the properties and clears the cache,
// lines 46-49; onRepositoryChange refills it with the new content, AbstractConfigFile.java:117) is overwritten by
// the old content, and every later getContent() returns it until the next release.
// The reader's own return value is not checked here (read() is void): only the content seen afterwards.
import com.ctrip.framework.apollo.internals.PropertiesConfigFile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPropertiesConfigFileStaleContentTest {
    init { Warmup.ensure() }

    private val file = PropertiesConfigFile("hunt", "application", FixedConfigRepository(props("k", "1")))

    /** The application's first read of the file; the value it returns is irrelevant to this test. */
    @Operation fun read() { file.content }

    @Operation fun change(v: Int) = file.onRepositoryChange("hunt", "application", props("k", v.toString()))

    @Operation fun getContent(): String? = file.content

    // Sequentially the final read returns "k=2\n" whatever the order of read() and change(2).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPropertiesConfigFileStaleContentTest::read) }
                    thread { actor(FindingPropertiesConfigFileStaleContentTest::change, 2) }
                }
                post { actor(FindingPropertiesConfigFileStaleContentTest::getContent) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
