// Chat2DB @96428d5a — FileResultSnapshotStore: a release that arrives while the last lease is being dropped is lost;
// the snapshot stays registered although nobody holds it and its release was requested.
import ai.chat2db.community.storage.snapshot.FileResultSnapshotStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSnapshotLostReleaseTest {
    private val store: FileResultSnapshotStore = newStoreWithSnapshot()

    @Operation fun hold() = store.hold(SNAPSHOT_ID)
    @Operation fun unhold() = store.unhold(SNAPSHOT_ID)
    @Operation fun release() = store.release(SNAPSHOT_ID)
    @Operation fun exists(): Boolean = store.exists(SNAPSHOT_ID)

    // A download holds the snapshot; it finishes (unhold) while the client releases the snapshot.
    // In either order the snapshot is gone afterwards: release() deletes it at once, or defers the delete to unhold().
    private fun options() = LincheckSettings {
        modelChecking { addGuarantee(SNAPSHOT_FILE_WORK) }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingSnapshotLostReleaseTest::hold) }
                parallel {
                    thread { actor(FindingSnapshotLostReleaseTest::unhold) }
                    thread { actor(FindingSnapshotLostReleaseTest::release) }
                }
                post { actor(FindingSnapshotLostReleaseTest::exists) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
