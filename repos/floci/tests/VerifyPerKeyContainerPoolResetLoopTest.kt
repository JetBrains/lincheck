// Verifier's re-run of PerKeyContainerPoolResetTest (unchanged operations and scenarios) with the classic checker's
// forced thread switch moved from every 10th to every 100th loop iteration (GUIDE-RUN3 §6, open part of L24 (b)):
// stopAllStrictExcept() copies containers.keySet() (PerKeyContainerPool.java:292), a walk over the 16 bins of the
// ConcurrentHashMap's table, in the parallel part.
import io.floci.aws.core.common.docker.PerKeyContainerPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class VerifyPerKeyContainerPoolResetLoopTest {
    private val started: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pool = PerKeyContainerPool(RecordingLifecycle(stopped), "/health")

    @Operation
    fun ensureReady(key: String) {
        try {
            pool.ensureReady(key) {
                val id = "c-" + key
                started.add(id)
                PerKeyContainerPool.StartedContainer(id, "http://" + key)
            }
        } catch (reset: IllegalStateException) {
            // The start noticed a reset and stopped its own container (lines 185-194).
        }
    }

    /** The emulator reset with no repository in use (SidecarRepositoryLease.java:167). */
    @Operation
    fun resetAll() = pool.stopAllStrictExcept(Collections.emptySet())

    /** The release of one repository's sidecar (SidecarRepositoryLease.java:124). */
    @Operation
    fun stopContainer(key: String) = pool.stopContainerStrict(key)

    /** How many started containers are neither stopped nor tracked. */
    @Operation
    fun leaked(): Int {
        var leaked = 0
        for (key in arrayOf("a", "b")) {
            val id = "c-" + key
            if (started.contains(id) && !stopped.contains(id) && !pool.isTracked(key)) leaked++
        }
        return leaked
    }

    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(VerifyPerKeyContainerPoolResetLoopTest::ensureReady, "a") }
                parallel {
                    thread { actor(VerifyPerKeyContainerPoolResetLoopTest::resetAll) }
                    thread { actor(VerifyPerKeyContainerPoolResetLoopTest::ensureReady, "b") }
                }
                post { actor(VerifyPerKeyContainerPoolResetLoopTest::leaked) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(VerifyPerKeyContainerPoolResetLoopTest::stopContainer, "b") }
                    thread { actor(VerifyPerKeyContainerPoolResetLoopTest::ensureReady, "b") }
                }
                post { actor(VerifyPerKeyContainerPoolResetLoopTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val pool = PerKeyContainerPool(RecordingLifecycle(ConcurrentHashMap.newKeySet()), "/health")
            pool.ensureReady("warm-up") { PerKeyContainerPool.StartedContainer("c", "http://c") }
            pool.stopAllStrictExcept(Collections.emptySet())
        }
    }
}
