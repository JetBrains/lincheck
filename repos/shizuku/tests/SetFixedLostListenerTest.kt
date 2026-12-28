// Shizuku @b844bc49 — ApkChangedObservers, cause of F2 in isolation: the scenario of FindingApkObserversLostListenerTest
// on SetFixedApkObservers (ApkObserversFixedCopies.kt), where the live-map walk and the plain listener set are fixed
// and only the non-atomic compound steps of start()/stop() remain. stop() can see the directory's observer empty
// and remove it after start() looked it up but before start() added its listener.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SetFixedLostListenerTest {
    private val registry = SetFixedApkObservers()
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    @Operation fun start(dir: Int, listener: Int) = registry.start(ApkRegistry.apk(dir), listeners[listener])
    @Operation fun stop(listener: Int) = registry.stop(listeners[listener])
    @Operation fun state(): String = registry.state()

    // As in FindingApkObserversLostListenerTest: any order of the two calls ends with "p2:[3]".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(SetFixedLostListenerTest::start, 2, 2) }
                parallel {
                    thread { actor(SetFixedLostListenerTest::stop, 2) }
                    thread { actor(SetFixedLostListenerTest::start, 2, 3) }
                }
                post { actor(SetFixedLostListenerTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
