// proxyee-down-org/proxyee-down @ a8f1709 — a download hook does not see an installed, enabled extension while a
// getExtensions request reloads the list: ExtensionContent.load() clears the live list and refills it without a lock
// (ExtensionContent.java:36-45), and HttpDownAppCallback.commonHook iterates the same list through
// ExtensionContent.get() (HttpDownAppCallback.java:64-66, ExtensionContent.java:199-201).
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

class FindingHookDuringLoadTest {
    /** The getExtensions request of the Extensions page (NativeController.java:239). */
    @Operation fun load() = ExtensionContent.load()

    /** The enabled extensions as the download hooks see them. */
    @Operation fun extensions(): String = ExtensionFixture.extensions()

    // A download event iterates the extensions while the Extensions page reloads them. Sequentially the hook
    // always sees the one installed extension.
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
                    thread { actor(FindingHookDuringLoadTest::load) }
                    thread { actor(FindingHookDuringLoadTest::extensions) }
                }
                post { actor(FindingHookDuringLoadTest::extensions) }
            }
        }
    }

    @Test fun classic() { ExtensionFixture.install(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { ExtensionFixture.install(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { ExtensionFixture.install(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
