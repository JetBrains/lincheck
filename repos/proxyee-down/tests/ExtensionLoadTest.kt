// proxyee-down-org/proxyee-down @ a8f1709 — ExtensionContent.load(), the only mutator without `synchronized`
// (ExtensionContent.java:31-70), against the synchronized refresh(path) (lines 80-107) and the unlocked readers of the
// extension list. load() runs on every getExtensions request (NativeController.java:239); refresh(path) after every
// install and update (line 305); the readers on download, proxy and API threads (HttpDownAppCallback.java:64-66).
//
// load() and refresh(path) read files (the extension directory, manifest.json, the extension and config data).
// File operations are not supported inside a Lincheck execution, so the classic checker runs them as ignored
// sections: the reads of java.io.File, ContentUtil and parseExtensionDir are deterministic (nothing writes the
// files during the test: the extension is not local, so neither method saves the config), and they touch no state
// that another operation shares. The list accesses of load() and refresh(path) stay instrumented.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.pdown.gui.extension.ExtensionContent

class ExtensionLoadTest {
    /** The getExtensions request of the Extensions page (NativeController.java:239). */
    @Operation fun load() = ExtensionContent.load()

    /** The end of an installExtension/updateExtension request for the installed extension (NativeController.java:305). */
    @Operation fun install() { ExtensionContent.refresh("/sniffer") }

    /** The enabled extensions as the download hooks see them. */
    @Operation fun extensions(): String = ExtensionFixture.extensions()

    // One installed extension. Sequentially every operation keeps exactly that one extension in the list.
    private fun options() = LincheckSettings {
        modelChecking {
            addGuarantee(forClasses("java.io.File", "org.pdown.rest.util.ContentUtil").allMethods().ignore())
            addGuarantee(forClasses("org.pdown.gui.extension.ExtensionContent").methods("parseExtensionDir").ignore())
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            sequentialSpecification = ExtensionContentSpec::class.java
            // Two requests of the front end at the same time on the two API worker threads (EmbedHttpServer.java:87).
            addCustomScenario {
                parallel {
                    thread { actor(ExtensionLoadTest::load) }
                    thread { actor(ExtensionLoadTest::install) }
                }
                post { actor(ExtensionLoadTest::extensions) }
            }
            // A download hook iterates the list while the Extensions page reloads it.
            addCustomScenario {
                parallel {
                    thread { actor(ExtensionLoadTest::load) }
                    thread { actor(ExtensionLoadTest::extensions) }
                }
                post { actor(ExtensionLoadTest::extensions) }
            }
        }
    }

    @Test fun classic() { ExtensionFixture.install(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { ExtensionFixture.install(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { ExtensionFixture.install(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
