// Shizuku @b844bc49 — rikka.shizuku.server.ApkChangedObservers: stop() of the last listener of a directory
// removes and stops that directory's observer (lines 37-38, 42-43) although a start() for the same directory has
// joined the observer in between (lines 22, 27). The new listener is left on an observer that is neither in the
// registry nor watching: its user service record is no longer told when the app's APK changes.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.server.ApkChangedObservers

class FindingApkObserversLostListenerTest {
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    init { ApkRegistry.reset() }

    /** A user service record of package [dir] is created: `ApkChangedObservers.start(sourceDir, listener)`. */
    @Operation fun start(dir: Int, listener: Int) = ApkChangedObservers.start(ApkRegistry.apk(dir), listeners[listener])

    /** The record of [listener] is removed: `ApkChangedObservers.stop(listener)`. */
    @Operation fun stop(listener: Int) = ApkChangedObservers.stop(listeners[listener])

    /** The registry: `p<dir>:[listeners]` per observed directory, `!` = no longer watching. */
    @Operation fun state(): String = ApkRegistry.state()

    // Package 2 has one user service record (listener 2); it is removed while a second record (listener 3) of the
    // same package is created. Any order of the two calls leaves listener 3 registered: "p2:[3]".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingApkObserversLostListenerTest::start, 2, 2) }
                parallel {
                    thread { actor(FindingApkObserversLostListenerTest::stop, 2) }
                    thread { actor(FindingApkObserversLostListenerTest::start, 2, 3) }
                }
                post { actor(FindingApkObserversLostListenerTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
