// Shizuku @b844bc49 — ApkChangedObservers, cause of F2 in isolation, other-directory form: the scenario of
// FindingApkObserversStopCmeTest on SetFixedApkObservers (ApkObserversFixedCopies.kt). start() puts the new
// directory's observer into the map before it adds its listener (upstream lines 22-27); a stop() of an unrelated
// listener that walks the map in between finds that observer empty and removes it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SetFixedOtherDirTest {
    private val registry = SetFixedApkObservers()
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    @Operation fun start(dir: Int, listener: Int) = registry.start(ApkRegistry.apk(dir), listeners[listener])
    @Operation fun stop(listener: Int) = registry.stop(listeners[listener])
    @Operation fun state(): String = registry.state()

    // As in FindingApkObserversStopCmeTest: any order of the two calls ends with "p3:[3]".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(SetFixedOtherDirTest::start, 2, 2) }
                parallel {
                    thread { actor(SetFixedOtherDirTest::stop, 2) }
                    thread { actor(SetFixedOtherDirTest::start, 3, 3) }
                }
                post { actor(SetFixedOtherDirTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
