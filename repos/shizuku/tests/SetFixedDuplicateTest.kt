// Shizuku @b844bc49 — ApkChangedObservers, cause of F2 in isolation, two starts: the scenario of
// FindingApkObserversDuplicateTest on SetFixedApkObservers (ApkObserversFixedCopies.kt). With the listener set
// synchronized, the remaining way to lose a listener is getOrPut (upstream line 22): both calls find no observer,
// both create and start one, the second put() replaces the first, and the first listener stays on an orphan.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SetFixedDuplicateTest {
    private val registry = SetFixedApkObservers()
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    @Operation fun start(dir: Int, listener: Int) = registry.start(ApkRegistry.apk(dir), listeners[listener])
    @Operation fun state(): String = registry.state()

    // As in FindingApkObserversDuplicateTest: either order gives "p2:[2,3]" or "p2:[3,2]".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(SetFixedDuplicateTest::start, 2, 2) }
                    thread { actor(SetFixedDuplicateTest::start, 2, 3) }
                }
                post { actor(SetFixedDuplicateTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
