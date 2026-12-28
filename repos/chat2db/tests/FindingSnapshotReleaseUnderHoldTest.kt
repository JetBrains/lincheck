// Chat2DB @96428d5a — FileResultSnapshotStore: a release that checked for leases just before a hold arrived deletes the
// snapshot although the new lease is open.
import ai.chat2db.community.storage.snapshot.FileResultSnapshotStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSnapshotReleaseUnderHoldTest {
    private val store: FileResultSnapshotStore = newStoreWithSnapshot()

    @Operation fun hold() = store.hold(SNAPSHOT_ID)
    @Operation fun unhold() = store.unhold(SNAPSHOT_ID)
    @Operation fun release() = store.release(SNAPSHOT_ID)
    @Operation fun exists(): Boolean = store.exists(SNAPSHOT_ID)

    // The client (or a sweeper) releases an idle snapshot while a download starts: the download takes its lease (hold)
    // and sees the snapshot. If the hold came first, the release must be deferred and the snapshot must survive;
    // if the release came first, the download cannot see the snapshot any more.
    private fun options() = LincheckSettings {
        modelChecking { addGuarantee(SNAPSHOT_FILE_WORK) }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSnapshotReleaseUnderHoldTest::release) }
                    thread { actor(FindingSnapshotReleaseUnderHoldTest::hold); actor(FindingSnapshotReleaseUnderHoldTest::exists) }
                }
                post { actor(FindingSnapshotReleaseUnderHoldTest::exists) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
