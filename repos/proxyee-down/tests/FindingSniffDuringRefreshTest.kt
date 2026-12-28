// proxyee-down-org/proxyee-down @ a8f1709 — a request to a URL that an enabled extension sniffs is not sniffed
// while ExtensionContent.refresh() rebuilds the sniff patterns: refresh() clears the live set SNIFF_REGEXS and
// refills it (ExtensionContent.java:142-161) under the class lock, but SniffIntercept reads the same set on the
// proxy's thread without it (SniffIntercept.java:45-49, through ExtensionContent.getSniffRegexs(), line 207).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.pdown.gui.extension.ExtensionContent

class FindingSniffDuringRefreshTest {
    /** What every getExtensions request and every install, update and uninstall of an extension ends with. */
    @Operation fun refresh() = ExtensionContent.refresh()

    /** One browser request for dl.example.com/file.zip through the MITM proxy (proxy worker thread). */
    @Operation fun sniff(): String = ExtensionFixture.sniff()

    // The extension "sniffer" is installed and enabled; the API thread refreshes while the proxy thread handles a
    // request that the extension's pattern matches. Sequentially the request is always sniffed.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            sequentialSpecification = ExtensionContentSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingSniffDuringRefreshTest::refresh) }
                    thread { actor(FindingSniffDuringRefreshTest::sniff) }
                }
                post { actor(FindingSniffDuringRefreshTest::sniff) }
            }
        }
    }

    @Test fun classic() { ExtensionFixture.install(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { ExtensionFixture.install(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { ExtensionFixture.install(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
