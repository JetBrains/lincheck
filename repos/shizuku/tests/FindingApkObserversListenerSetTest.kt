// Shizuku @b844bc49 — rikka.shizuku.server.ApkChangedObserver: the listeners of one directory live in a plain
// LinkedHashSet (`mutableSetOf()`, ApkChangedObservers.kt:50), changed by addListener() (line 53) and
// removeListener() (line 57) without any lock. A stop() of one listener and a start() of another listener of the
// same directory update the set at the same time; when the set's size counter loses one of the two updates, the
// directory keeps an observer, still watching, after the last listener was stopped.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.server.ApkChangedObservers

class FindingApkObserversListenerSetTest {
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    init { ApkRegistry.reset() }

    /** A user service record of package [dir] is created: `ApkChangedObservers.start(sourceDir, listener)`. */
    @Operation fun start(dir: Int, listener: Int) = ApkChangedObservers.start(ApkRegistry.apk(dir), listeners[listener])

    /** The record of [listener] is removed: `ApkChangedObservers.stop(listener)`. */
    @Operation fun stop(listener: Int) = ApkChangedObservers.stop(listeners[listener])

    /** The registry: `p<dir>:[listeners]` per observed directory, `!` = no longer watching. */
    @Operation fun state(): String = ApkRegistry.state()

    // Package 2 has two records (listeners 2, 3); record 2 is removed while record 1 is created. Afterwards the
    // remaining records 3 and 1 are removed: in any order the registry ends empty, "".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingApkObserversListenerSetTest::start, 2, 2)
                    actor(FindingApkObserversListenerSetTest::start, 2, 3)
                }
                parallel {
                    thread { actor(FindingApkObserversListenerSetTest::stop, 2) }
                    thread { actor(FindingApkObserversListenerSetTest::start, 2, 1) }
                }
                post {
                    actor(FindingApkObserversListenerSetTest::stop, 3)
                    actor(FindingApkObserversListenerSetTest::stop, 1)
                    actor(FindingApkObserversListenerSetTest::state)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
