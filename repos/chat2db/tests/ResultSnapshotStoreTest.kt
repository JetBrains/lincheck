// Chat2DB @96428d5a — FileResultSnapshotStore: the lease protocol of one snapshot (hold / unhold / release),
// random scenarios, checked for linearizability under the three checkers.
import ai.chat2db.community.storage.snapshot.FileResultSnapshotStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * `hold`/`unhold` are the leases of a running capture or download, `release` is the client's or the sweeper's request
 * to drop the snapshot (deferred while a lease is open), `exists`/`idle` observe the result.
 */
class ResultSnapshotStoreTest {
    private val store: FileResultSnapshotStore = newStoreWithSnapshot()

    @Operation fun hold() = store.hold(SNAPSHOT_ID)
    @Operation fun unhold() = store.unhold(SNAPSHOT_ID)
    @Operation fun release() = store.release(SNAPSHOT_ID)
    @Operation fun exists(): Boolean = store.exists(SNAPSHOT_ID)
    @Operation fun idle(): Boolean = store.isIdle(SNAPSHOT_ID)

    private fun options() = LincheckSettings {
        modelChecking { addGuarantee(SNAPSHOT_FILE_WORK) }
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
