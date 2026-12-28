// proxyee-down-org/proxyee-down @ a8f1709 — ExtensionContent's derived sets (PAC domains, sniff patterns) read by
// the proxy and the PAC endpoint while the API thread refreshes them.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.pdown.gui.extension.ExtensionContent

class ExtensionContentTest {
    /** ExtensionContent.java:136-165, reached from every extension install, update, uninstall and load. */
    @Operation fun refresh() = ExtensionContent.refresh()

    /** SniffIntercept.beforeRequest on the MITM proxy's worker thread (SniffIntercept.java:45-60). */
    @Operation fun sniff(): String = ExtensionFixture.sniff()

    /** The PAC endpoint's read of the proxy domains on an API worker thread (PacController.java:35-44). */
    @Operation fun pacDomains(): String = ExtensionFixture.pacDomains()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            sequentialSpecification = ExtensionContentSpec::class.java
            // The PAC file is served while the domain set is rebuilt.
            addCustomScenario {
                parallel {
                    thread { actor(ExtensionContentTest::refresh) }
                    thread { actor(ExtensionContentTest::pacDomains) }
                }
                post { actor(ExtensionContentTest::pacDomains) }
            }
        }
    }

    @Test fun classic() { ExtensionFixture.install(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { ExtensionFixture.install(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { ExtensionFixture.install(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
