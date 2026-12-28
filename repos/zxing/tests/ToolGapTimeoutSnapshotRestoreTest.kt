// Verifier's reduction of tool gap G1 (no ZXing code): a ConcurrentModificationException in
// SnapshotTracker.restoreValues when an invocation times out while a test thread is still recording the snapshot.
//
// Mechanism (kit commit experimental build): the first read of a static field whose value is a java.util.* object makes the
// reading thread track the whole object graph behind it at once (SnapshotTracker.trackFieldImpl ->
// shouldTrackEagerly -> trackReachableObjectSubgraph, SnapshotTracker.kt:76-89, 199-226). Every array cell becomes
// a node of the array's node list, and trackSingleArrayCell first scans that list for the same index
// (SnapshotTracker.kt:180-189), so an array of n cells costs n^2/2 comparisons: a 100 000-slot ArrayList takes
// seconds. With invocationTimeoutMs = 1000 the runner gives up on the invocation while the test thread is still in
// that loop (ExecutionScenarioRunner.kt:346-347) and ManagedStrategy.runInvocation restores the snapshot in its
// finally block (ManagedStrategy.kt:247-251) without stopping the thread: the restore iterates the node list that
// the test thread keeps appending to (SnapshotTracker.kt:237-238).
//
// Expected: every checker reports a timeout ("The execution has hung") or passes. Observed: see the logs.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A static java.util.ArrayList with 100 000 empty slots (its elementData array has 100 000 cells). */
object BigStaticList {
    @JvmField val LIST: java.util.ArrayList<Any?> = java.util.ArrayList(100_000)
}

class ToolGapTimeoutSnapshotRestoreTest {
    companion object {
        init {
            BigStaticList.LIST.size // initialise the holder before Lincheck starts
        }
    }

    /** One read of the static field: the snapshot tracker records the whole list here. */
    @Operation fun touch(): Int = BigStaticList.LIST.size

    @Operation fun idle(): Int = 0

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 1_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapTimeoutSnapshotRestoreTest::touch) }
                    thread { actor(ToolGapTimeoutSnapshotRestoreTest::idle) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
