// Chat2DB @96428d5a — shared set-up of the FileResultSnapshotStore tests.
import ai.chat2db.community.domain.api.model.result.snapshot.ResultSnapshot
import ai.chat2db.community.storage.snapshot.FileResultSnapshotStore
import org.jetbrains.lincheck.datastructures.forClasses
import java.nio.file.Path
import java.time.Instant

/** Id of the one snapshot every test works on. */
const val SNAPSHOT_ID = "snapshot-2"

/**
 * A snapshot directory that does not exist. The store's file work in `release()` (`deleteDirectory`, `writeIndex`)
 * then finds nothing to delete and its index write fails with an `IOException`, which the store catches and logs
 * (FileResultSnapshotStore.java:315-332). The lease logic under test does not depend on the files.
 */
private val MISSING_ROOT: Path = Path.of("/nonexistent-chat2db-hunt", "result-snapshot")

private val SNAPSHOTS_FIELD = FileResultSnapshotStore::class.java.getDeclaredField("snapshots").apply { isAccessible = true }

/**
 * Builds a store that holds one registered snapshot, as `register()` (FileResultSnapshotStore.java:366-373) leaves it:
 * a fresh `ResultSnapshot` in the private `snapshots` map. `register()` itself is not called because it names the
 * snapshot with `UUID.randomUUID()`: a different string in every execution lands in a different hash bucket of the
 * map, and the experimental checker replays executions event by event.
 */
fun newStoreWithSnapshot(): FileResultSnapshotStore {
    val store = FileResultSnapshotStore(MISSING_ROOT)
    @Suppress("UNCHECKED_CAST")
    val snapshots = SNAPSHOTS_FIELD.get(store) as MutableMap<String, ResultSnapshot>
    snapshots[SNAPSHOT_ID] = ResultSnapshot(SNAPSHOT_ID, Instant.EPOCH, Instant.EPOCH.plus(FileResultSnapshotStore.SNAPSHOT_TTL))
    return store
}

/**
 * Runs the store's file work as ignored sections: `snapshotDirectory` (`Path.resolve`), `deleteDirectory` and
 * `writeIndex` (FileResultSnapshotStore.java:1017-1040, 315-332). This Lincheck build fakes every `java.nio.file` call
 * made in analysed code and throws "File operations are not supported in Lincheck" (first run:
 * `out/logs/first-run/FindingSnapshotLostReleaseTest.classic.log`). The three methods touch only the snapshot
 * directory and the index file; `writeIndex` also iterates the `snapshots` key set to list the ids, without changing it.
 */
val SNAPSHOT_FILE_WORK = forClasses(FileResultSnapshotStore::class.java.name)
    .methods("snapshotDirectory", "deleteDirectory", "writeIndex").ignore()
