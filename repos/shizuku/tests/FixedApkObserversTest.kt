// Shizuku @b844bc49 — ApkChangedObservers: control for F1-F3. The four Finding scenarios on FixedApkObservers
// (ApkObserversFixedCopies.kt), the upstream code with start() and stop() each run under the map's lock. All four
// must pass: the failures of the Finding tests come from the missing atomicity, not from the test's harness
// (stubs, the static registry, identity hash codes under the checker).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FixedApkObserversTest {
    private val registry = FixedApkObservers()
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    @Operation fun start(dir: Int, listener: Int) = registry.start(ApkRegistry.apk(dir), listeners[listener])
    @Operation fun stop(listener: Int) = registry.stop(listeners[listener])
    @Operation fun state(): String = registry.state()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // FindingApkObserversStopCmeTest
            addCustomScenario {
                initial { actor(FixedApkObserversTest::start, 2, 2) }
                parallel {
                    thread { actor(FixedApkObserversTest::stop, 2) }
                    thread { actor(FixedApkObserversTest::start, 3, 3) }
                }
                post { actor(FixedApkObserversTest::state) }
            }
            // FindingApkObserversLostListenerTest
            addCustomScenario {
                initial { actor(FixedApkObserversTest::start, 2, 2) }
                parallel {
                    thread { actor(FixedApkObserversTest::stop, 2) }
                    thread { actor(FixedApkObserversTest::start, 2, 3) }
                }
                post { actor(FixedApkObserversTest::state) }
            }
            // FindingApkObserversDuplicateTest
            addCustomScenario {
                parallel {
                    thread { actor(FixedApkObserversTest::start, 2, 2) }
                    thread { actor(FixedApkObserversTest::start, 2, 3) }
                }
                post { actor(FixedApkObserversTest::state) }
            }
            // FindingApkObserversListenerSetTest
            addCustomScenario {
                initial {
                    actor(FixedApkObserversTest::start, 2, 2)
                    actor(FixedApkObserversTest::start, 2, 3)
                }
                parallel {
                    thread { actor(FixedApkObserversTest::stop, 2) }
                    thread { actor(FixedApkObserversTest::start, 2, 1) }
                }
                post {
                    actor(FixedApkObserversTest::stop, 3)
                    actor(FixedApkObserversTest::stop, 1)
                    actor(FixedApkObserversTest::state)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
