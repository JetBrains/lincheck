// floci-io/floci @ 03a5a48 — io.floci.aws.core.common.docker.PerKeyContainerPool: the reset and stop paths that floci
// calls in production (SidecarRepositoryLease.stopManagedContainers -> stopAllStrictExcept, line 167, and
// SidecarRepositoryLease.stop -> stopContainerStrict, line 124), racing a first use of a key. The control for
// FindingStopAllLeakTest: same fake Docker (RecordingLifecycle, defined there), same leak check.
import io.floci.aws.core.common.docker.PerKeyContainerPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class PerKeyContainerPoolResetTest {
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
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(PerKeyContainerPoolResetTest::ensureReady, "a") }
                parallel {
                    thread { actor(PerKeyContainerPoolResetTest::resetAll) }
                    thread { actor(PerKeyContainerPoolResetTest::ensureReady, "b") }
                }
                post { actor(PerKeyContainerPoolResetTest::leaked) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(PerKeyContainerPoolResetTest::stopContainer, "b") }
                    thread { actor(PerKeyContainerPoolResetTest::ensureReady, "b") }
                }
                post { actor(PerKeyContainerPoolResetTest::leaked) }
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
