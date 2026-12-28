// floci-io/floci @ 03a5a48 — io.floci.aws.core.common.docker.PerKeyContainerPool.stopAll() against a concurrent
// ensureReady() of another key: the start reads the generation after stopAll() bumped it (line 170), registers its
// container after stopAll()'s sweep (line 184), and stopAll()'s containers.clear() (line 284) then drops it from the
// map. The generation check (line 185) sees no change, so the container keeps running and nothing tracks it any more.
// ContainerLifecycleManager and SidecarHealthHelper are hunt stubs (Docker and HTTP); see RESULT.md.
import io.floci.aws.core.common.docker.ContainerLifecycleManager
import io.floci.aws.core.common.docker.PerKeyContainerPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/** Records the containers the pool stops, in place of Docker. */
class RecordingLifecycle(private val stopped: MutableSet<String>) : ContainerLifecycleManager() {
    override fun stopAndRemove(containerId: String, logStream: Closeable?) {
        stopped.add(containerId)
    }

    override fun stopAndRemoveStrict(containerId: String, logStream: Closeable?) {
        stopped.add(containerId)
    }
}

class FindingStopAllLeakTest {
    private val started: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pool = PerKeyContainerPool(RecordingLifecycle(stopped), "/health")

    /**
     * First use of the sidecar for [key] (one container per CodeArtifact repository). A start that notices a reset
     * stops its container and throws (lines 185-194); that outcome is allowed and not reported.
     */
    @Operation
    fun ensureReady(key: String) {
        try {
            pool.ensureReady(key) {
                val id = "c-" + key
                started.add(id)
                PerKeyContainerPool.StartedContainer(id, "http://" + key)
            }
        } catch (reset: IllegalStateException) {
            // "Sidecar pool was reset while starting a container": the start stopped its own container.
        }
    }

    /** "Stops and removes every container this pool has started, then forgets them all." (line 260) */
    @Operation
    fun stopAll() = pool.stopAll()

    /** How many started containers are neither stopped nor tracked: nothing can ever stop those. */
    @Operation
    fun leaked(): Int {
        var leaked = 0
        for (key in arrayOf("a", "b")) {
            val id = "c-" + key
            if (started.contains(id) && !stopped.contains(id) && !pool.isTracked(key)) leaked++
        }
        return leaked
    }

    // Container "a" is running; stopAll() races the first use of "b". Sequentially: if stopAll() runs first, "b" is
    // started afterwards and tracked; if ensureReady("b") runs first, stopAll() stops it. Either way leaked() is 0.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingStopAllLeakTest::ensureReady, "a") }
                parallel {
                    thread { actor(FindingStopAllLeakTest::stopAll) }
                    thread { actor(FindingStopAllLeakTest::ensureReady, "b") }
                }
                post { actor(FindingStopAllLeakTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisation (the logger, the stubs) outside the executions.
            val pool = PerKeyContainerPool(RecordingLifecycle(ConcurrentHashMap.newKeySet()), "/health")
            pool.ensureReady("warm-up") { PerKeyContainerPool.StartedContainer("c", "http://c") }
            pool.stopAll()
        }
    }
}
