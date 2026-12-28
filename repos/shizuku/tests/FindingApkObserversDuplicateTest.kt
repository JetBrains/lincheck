// Shizuku @b844bc49 — rikka.shizuku.server.ApkChangedObservers: two start() calls for the same directory lose one
// listener. The checkers reach it through the plain LinkedHashSet of listeners (line 50): both calls add to the same
// set at once (line 53) and one add is lost. getOrPut (line 22, a get() then a put(), not one atomic step) is a second
// way, isolated in SetFixedDuplicateTest: both calls create an observer, the second put() replaces the first, and
// the first listener stays on an orphan observer that keeps its watch and that stop() never reaches.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.server.ApkChangedObservers

class FindingApkObserversDuplicateTest {
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    init { ApkRegistry.reset() }

    /** A user service record of package [dir] is created: `ApkChangedObservers.start(sourceDir, listener)`. */
    @Operation fun start(dir: Int, listener: Int) = ApkChangedObservers.start(ApkRegistry.apk(dir), listeners[listener])

    /** The registry: `p<dir>:[listeners]` per observed directory, `!` = no longer watching. */
    @Operation fun state(): String = ApkRegistry.state()

    // Two records of package 2 are created at the same time. Either order gives "p2:[2,3]" or "p2:[3,2]".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingApkObserversDuplicateTest::start, 2, 2) }
                    thread { actor(FindingApkObserversDuplicateTest::start, 2, 3) }
                }
                post { actor(FindingApkObserversDuplicateTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
