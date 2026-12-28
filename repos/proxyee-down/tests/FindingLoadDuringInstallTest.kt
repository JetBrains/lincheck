// proxyee-down-org/proxyee-down @ a8f1709 — an installed extension is listed twice after a getExtensions request
// (ExtensionContent.load(), the one mutator without `synchronized`, ExtensionContent.java:31) runs at the same time
// as the end of an install or update of that extension (the synchronized refresh(path), lines 80-107): load()
// clears the list (line 36), refresh(path) finds no entry for the extension and appends it (lines 84-94), and load()
// appends the copy it read from disk (line 45).
//
// load() and refresh(path) read files; file operations are not supported inside a Lincheck execution, so the reads
// of java.io.File, ContentUtil and ExtensionContent.parseExtensionDir run as ignored sections (deterministic: nothing
// writes the files during the test; see ExtensionLoadTest.kt). The list accesses stay instrumented.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.pdown.gui.extension.ExtensionContent

class FindingLoadDuringInstallTest {
    /** The getExtensions request of the Extensions page (NativeController.java:239). */
    @Operation fun load() = ExtensionContent.load()

    /** The end of an installExtension/updateExtension request for the installed extension (NativeController.java:305). */
    @Operation fun install() { ExtensionContent.refresh("/sniffer") }

    /** The enabled extensions as the download hooks see them. */
    @Operation fun extensions(): String = ExtensionFixture.extensions()

    // Two front-end requests on the two API worker threads (EmbedHttpServer.java:87). Sequentially the list holds
    // the one installed extension once.
    private fun options() = LincheckSettings {
        modelChecking {
            addGuarantee(forClasses("java.io.File", "org.pdown.rest.util.ContentUtil").allMethods().ignore())
            addGuarantee(forClasses("org.pdown.gui.extension.ExtensionContent").methods("parseExtensionDir").ignore())
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            sequentialSpecification = ExtensionContentSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingLoadDuringInstallTest::load) }
                    thread { actor(FindingLoadDuringInstallTest::install) }
                }
                post { actor(FindingLoadDuringInstallTest::extensions) }
            }
        }
    }

    @Test fun classic() { ExtensionFixture.install(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { ExtensionFixture.install(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { ExtensionFixture.install(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
