# OtterMind/Chat2DB — github:OtterMind/Chat2DB@96428d5a6598fc3a78f7fb47553f47ce4e71b02a (chat2db-community-server)

Not published as a library: the upstream sources at the pinned commit, which was also the head of `main` on
2026-12-12 (`git rev-parse HEAD` of the sparse clone). JDK 17. The tested files are compiled from `java-src/`
(`hunt-javac`) against the versions the BOM selects (`chat2db-community-bom/pom.xml`: Spring Boot 3.5.13, hence
Spring Framework 6.2.17, jakarta.annotation-api 2.1.1, SLF4J 2.0.17; Lombok 1.18.44); see `coordinates.txt`.

Budget: 15 of the 18 `hunt-*` calls (2 fetches, 2 `hunt-javac`, 3 compiles, 7 `hunt-run-class` including the
first run of the finding test that crashed (G1), 1 `hunt-run` for the separate `classic` run of `RunningTaskTest`).
No jcstress run, no herd test (both candidates are plain interleavings).

Changes to the upstream files, and the stub (`hunt-javac` compiles with `-proc:none`, so Lombok does not run):
- **Delombok by hand**, always appended to one existing line so that every other line number is unchanged:
  `@Slf4j` → the `log` field at the end of the class declaration line of `FileResultSnapshotStore.java` (line 51),
  `CursorTextReader.java` (line 19) and `RunningTask.java` (line 19). `@Data` of `ResultSnapshot.java` → its getters
  and the setters of the two non-final fields, before the closing brace (line 133); the generated `equals`, `hashCode`
  and `toString` are left out (no tested code calls them). `@Data @Builder` of `ResultSnapshotCell.java` (line 43)
  and `SnapshotReadChunk.java` (line 27) → accessors, the package-private all-arguments constructor and the builder;
  the tested methods never create a cell or a chunk.
- **Stub**: `ai.chat2db.community.tools.util.ConfigUtils` keeps only `getEnvBasePath()`, which throws; it is called
  only by the no-argument constructor of `FileResultSnapshotStore`, which the tests do not use.
- Byte-identical copies: `LeasedCellReader`, `SnapshotCellStorage`, `ResultCursorHold`, `IResultSnapshotStore`,
  `BusinessException` (its `@Data` accessors are not used), `TaskEventThrottle`, `CancellationToken`, `TaskCancelable`.

## Scope
Chat2DB is a Spring Boot database client (server modules, JCEF desktop shell, 36 database plugin modules); 2462 Java files.
The survey grep of `GUIDE-RUN3.md` §2 over all non-test sources matches 141 files
(111 without the generic words `Condition`, `CompletableFuture` and `Mutex`; the top 40 and the files of the
storage, SPI, task, execution and JCEF packages were read). Most hits are `synchronized`
file-backed stores (`SmallDataStorage`, `LargeDataStorage`, `FileTaskStorage`, `FileImportStagingStore`,
`AiModelConfigServiceImpl`, the updater's stores), `volatile` registries written once at start-up, and code that
starts its own threads (`ImportRowBatcher`, `SqlExecutionManager`, `ConnectionPool`, `LocalCookie`). There is no
relaxed-memory code (no `lazySet`/`VarHandle`/`Unsafe`; every shared field is final, volatile, atomic or guarded),
and no copy of JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap. The classes with their own coordination are
listed below. Three of them were tested, chosen as `GUIDE-RUN3.md` §2.3 (c), (b), (a):

- `ai.chat2db.community.storage.snapshot.FileResultSnapshotStore` (+ `ResultSnapshot`): the store of large cell
  values behind the result grid. Leases (`hold`/`unhold`) keep a snapshot alive during a capture or download, and a
  `release` during a lease is deferred to the last `unhold`. That is check-then-act across an `AtomicInteger` and
  a `volatile` flag. It is a Spring singleton (`@Component`) called from request threads, query-execution threads
  and two `@Scheduled` sweeps. Tested at the class level with a snapshot directory that does not exist (the lease
  logic does not depend on the files) and its file work run as ignored sections (G1).
- `ai.chat2db.community.domain.core.impl.task.RunningTask`: registration and cancellation of a task's running JDBC
  statements; one monitor, the cancellation calls run outside it through an injected executor (a direct one here).
- `ai.chat2db.community.domain.core.impl.task.TaskEventThrottle`: a lock-free per-code rate limiter (CAS loop on a
  `ConcurrentHashMap`), documented as "safe to share between the threads", with an injected clock.

Left out (details in the inventory): everything that needs JCEF, pty4j, sockets or file locks (the `jcef` module:
`TerminalSessionManager`, `ApplicationExitCoordinator`, `OSOperateUtil`, `SingleInstanceUtil`), classes with static
state and a daemon thread started by their static initializer (`ConnectionPool`, `ResultCursorLeaseRegistry`,
`LocalCookie`), and classes that start thread pools or need a JDBC connection (`ImportRowBatcher`,
`SqlExecutionManager`, `SqlExecutionJob`, `LocalTaskManager`).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `ai.chat2db.community.storage.snapshot.FileResultSnapshotStore` | cache (result snapshots) | `ConcurrentHashMap` of snapshots; lease count (`AtomicInteger`) and deferred-release flag (`volatile`) checked and set in separate steps; two `@Scheduled` sweeps | `tests/ResultSnapshotStoreTest.kt`, `tests/FindingSnapshotLostReleaseTest.kt`, `tests/FindingSnapshotReleaseUnderHoldTest.kt` |
| `ai.chat2db.community.domain.api.model.result.snapshot.ResultSnapshot` | counter (leases) | `AtomicInteger` leases (`updateAndGet` clamped at 0), `volatile` flag, `CopyOnWriteArrayList` of cursor holds | through the store tests |
| `ai.chat2db.community.storage.snapshot.LeasedCellReader` | cache (cursor readers) | `ConcurrentHashMap` of maps, `computeIfAbsent` / `remove` | no: needs `Clob` handles of a live cursor; its `discard` runs in every `release` of the store tests |
| `ai.chat2db.community.storage.snapshot.CursorTextReader` | buffer | `synchronized` methods over a byte window | no: one reader per cell under its own monitor; needs a `Clob` |
| `ai.chat2db.spi.sql.ResultCursorLeaseRegistry` | registry (cursor leases) | static `ConcurrentHashMap`, `ThreadLocal` scopes, `AtomicInteger` holds, `AtomicBoolean` per hold; daemon sweeper thread started by the static initializer | no: static state and a sweeper thread; closing a lease calls `ConnectionPool.close`, whose class needs `ConnectInfo`/`Chat2DBContext` (the plugin context) |
| `ai.chat2db.spi.sql.ConnectionPool` (+ `ConnectInfo.trySetInUse`) | pool (JDBC connections) | static `ConcurrentHashMap` of `LinkedBlockingQueue`s and generation counters, `compute`/`computeIfPresent`; `AtomicBoolean` in-use flag; daemon cleanup thread started by the static initializer | no: static state shared by all executions and a cleanup thread started on class load; needs drivers and the plugin context |
| `ai.chat2db.spi.sql.JdbcDriverManager` | cache (driver class loaders) | static `ConcurrentHashMap`s, `synchronized (driver)` and `synchronized (jarPath)` double checks | no: static, loads classes from jar files; the monitor of a non-interned `String` path does not exclude a second loader, and the duplicate is overwritten (benign) |
| `ai.chat2db.spi.sql.Chat2DBContext` (`getDbVersion`) | lazy init | double-checked locking on `ConnectInfo.dbVersion` (a `String`) | no: needs a connection; the value is an immutable `String` |
| `ai.chat2db.community.domain.core.impl.task.RunningTask` | registry (cancelables) | one monitor over a `HashSet`, `volatile` `closed`/`future`, cancellation run outside the monitor through an `Executor` | `tests/RunningTaskTest.kt` |
| `ai.chat2db.community.domain.core.impl.task.CancellationToken` | state machine | `AtomicBoolean` CAS | through `tests/RunningTaskTest.kt` |
| `ai.chat2db.community.domain.core.impl.task.TaskEventThrottle` | rate limiter | CAS loop on `ConcurrentHashMap.putIfAbsent`/`replace`, injected `LongSupplier` clock | `tests/TaskEventThrottleTest.kt` |
| `ai.chat2db.community.domain.core.impl.task.LocalTaskManager` | state machine (tasks) | `ReentrantLock` lifecycle, per-task completion `ReentrantLock`, status CAS in the task storage, `ThreadPoolExecutor` | no: needs the file-backed `FileTaskStorage` and starts a thread pool; its cancellation logic is `RunningTask` |
| `ai.chat2db.community.storage.large.FileTaskStorage` | other (task store) | `synchronized` methods + `ReentrantReadWriteLock` for event files, status compare-and-set under the monitor | no: file storage |
| `ai.chat2db.community.domain.core.impl.task.TaskExecutionContextImpl` | other | `synchronized` artifact writer and statement map, `AtomicReference` stage | no: plain monitor around file writes |
| `ai.chat2db.community.domain.core.impl.task.AdaptiveConcurrencyGate` | rate limiter (fan-out) | `Semaphore` subclass; AIMD tuning under `synchronized`, `AtomicInteger` total permits | no: the tuning is serialized by one monitor, the permits are the JDK `Semaphore` (budget) |
| `ai.chat2db.community.domain.core.impl.task.AdaptiveBatchSizer` | other | `synchronized record` + `AtomicInteger` size | no: one synchronized method |
| `ai.chat2db.community.domain.core.impl.task.imports.ImportRowBatcher` | buffer / work queue | `ArrayBlockingQueue` per worker, cached thread pool, `AtomicInteger` in-flight count + monitor `wait(50)`/`notifyAll` quiesce | no: starts its own worker threads, each with a JDBC connection |
| `ai.chat2db.community.domain.core.impl.task.imports.ImportCheckpointWatermark` | other (watermark) | not thread-safe; only called from `ImportRowBatcher`'s `synchronized` report methods | no: confined to one monitor |
| `ai.chat2db.community.web.api.adapter.db.execution.SqlExecutionManager` | registry (executions) | `ConcurrentHashMap` jobs, lane lock by `putIfAbsent`, thread pools created in the constructor | no: thread pools |
| `ai.chat2db.community.web.api.adapter.db.execution.SqlExecutionJob` | state machine | `AtomicBoolean` cancelled, `volatile` future/statement/worker thread | no: needs the execution service, sinks and request context |
| `ai.chat2db.community.web.api.adapter.db.execution.SqlExecutionConsumer` / `SqlExecutionEventContext` | other | `synchronized (eventContext)`, `ConcurrentHashMap` snapshots per result | no: one monitor; its snapshot leases are the store's (tested) |
| `ai.chat2db.community.jcef.terminal.TerminalSessionManager.TerminalSession` | buffer (terminal output) | `synchronized` + `wait()`/`notifyAll()` back-pressure, flush on a static scheduled executor | no: needs a pty4j process, JCEF and the static dispatcher thread |
| `ai.chat2db.community.jcef.utils.ApplicationExitCoordinator` | state machine (exit) | static `AtomicReference` pending exit, `AtomicBoolean` acknowledged, scheduled fallback | no: static, needs a JCEF browser |
| `ai.chat2db.community.jcef.utils.OSOperateUtil` (`withLocalFileOperationLock`) | lock (per file) | static `ConcurrentHashMap` of reference-counted monitors, counted inside `compute`/`computeIfPresent` | no: JCEF module (class loading needs JCEF); the count changes only inside the per-key atomic `compute` calls |
| `ai.chat2db.community.jcef.utils.SingleInstanceUtil` | other (single instance) | static lock object, `ConcurrentLinkedQueue`, file lock, IPC socket | no: sockets and file locks |
| `ai.chat2db.community.tools.http.LocalCookie` | cache | static `ConcurrentHashMap`s, `AtomicBoolean` dirty flags flushed by a daemon thread from the static initializer | no: static state, file flush thread |
| `ai.chat2db.community.domain.core.impl.imports.ImportTemplateServiceImpl` | lazy init | `AtomicBoolean` once-flag set before the migration runs, `ReentrantLock` | no: file storage |
| `ai.chat2db.community.domain.core.impl.task.ArtifactServiceImpl` | registry (target names) | `ConcurrentHashMap.newKeySet` reservation after a file-existence check | no: files |

## Results
Random tests: 2 threads; `ResultSnapshotStoreTest` 2 operations per thread, 2 before, 1 after, 12 scenarios ×
1000 invocations; `TaskEventThrottleTest` see below. Custom scenarios: 3000–5000 invocations. Checker timeout 120 s.
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ResultSnapshotStoreTest | ai.chat2db.community.storage.snapshot.FileResultSnapshotStore | hold, unhold, release, exists, idle (random) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingSnapshotLostReleaseTest | ai.chat2db.community.storage.snapshot.FileResultSnapshotStore | hold; unhold ‖ release; exists | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSnapshotReleaseUnderHoldTest | ai.chat2db.community.storage.snapshot.FileResultSnapshotStore | release ‖ hold, exists; exists | FAIL | FAIL | FAIL | BUG-SC (F2) |
| TaskEventThrottleTest | ai.chat2db.community.domain.core.impl.task.TaskEventThrottle | tryAcquire(code), advance (random) | PASS (first version) | TIMEOUT (first version) | PASS | NO-FINDING |
| RunningTaskTest | ai.chat2db.community.domain.core.impl.task.RunningTask | register, clear, requestCancellation, cancelResources, close, cancelled (4 custom scenarios) | PASS | not run | PASS | NO-FINDING |

Execution counts of the passes:
- `RunningTaskTest.jmm`: 4 scenarios, 15 executions, "exploration exhausted in 4 of 4 scenarios" (fewest: 2, the
  `close ‖ requestCancellation` scenario, whose only choice is the order of the two monitor acquisitions).
  The count is small because all shared state is behind one monitor. `classic` was run on its own for that reason:
  PASS, 4 × 3000 invocations.
- `TaskEventThrottleTest`, first version (3 operations per thread, 1 before, 1 after, 12 scenarios × 2000):
  `jmm` and `sc` TIMEOUT at 120 s without a failure, `classic` PASS (24000 invocations); logs in
  `out/logs/first-run/`. The current version (2 operations per thread, 6 scenarios × 400): `jmm` PASS, 1220
  executions, exhausted in 3 of 6 scenarios.

## Findings

### F1. A release that arrives while the last lease is dropped is lost; the snapshot is never deleted — BUG-SC
- Test: `tests/FindingSnapshotLostReleaseTest.kt`; logs: `out/logs/FindingSnapshotLostReleaseTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* hold(): void | |
  | unhold(): void | release(): void |
  | *after:* exists(): true | |

  In both orders the snapshot is gone afterwards: `unhold` first, then `release` finds no lease and deletes it;
  `release` first sets the deferred-release flag, and `unhold` deletes it.
- Explanation: `release()` reads the lease count (`FileResultSnapshotStore.java:499` → `ResultSnapshot.java:123`,
  `AtomicInteger.get`) and, when it is positive, sets the flag (line 501 → `ResultSnapshot.java:131`, volatile write).
  `unhold()` drops its lease (line 483 → `ResultSnapshot.java:119`, `updateAndGet`) and then reads the flag (line 484 →
  `ResultSnapshot.java:127`, volatile read). The classic trace runs the whole `unhold()` between line 499 and line
  501: `release` saw count 1, `unhold` saw the flag `false`, and each leaves the delete to the other. An ordinary
  interleaving; no reordering is needed.
- Contract: "Set when a release arrives while a lease is still open: the content is deleted as soon as the last
  lease is dropped, so a running stream is never cut short." (`ResultSnapshot.java:54-57`). The upstream test
  `aReleaseDuringAnOpenReadIsDeferredInsteadOfTruncatingIt` asserts "the deferred release happens as soon as the
  last lease is gone" (`chat2db-community-storage/src/test/java/.../FileResultSnapshotStoreTest.java:783-785`). The
  PR that added the store: "a release is deferred rather than truncating a transfer"
  (https://github.com/OtterMind/Chat2DB/pull/2975). The store is a Spring singleton used from several threads.
  Download streams `hold` in their constructor and `unhold` in `close()` (`DbCellValueServiceImpl.java:346, 357`).
  The execution releases the previous snapshot of a re-sent result (`SqlExecutionConsumer.java:219-220`), and the
  token service releases idle snapshots (`DbLargeValueTokenServiceImpl.java:308`).
- Effect: the snapshot keeps its in-memory cells (budget 32 MiB, line 68), spilled files and cursor holds until the
  periodic sweep (lines 171-177) finds it expired, 30 minutes after creation (`SNAPSHOT_TTL`, line 85).
- Hardware: not needed, a plain interleaving.
- Upstream: not found. The issue/PR search for "snapshot release" and "snapshot lease" finds only the PRs that added
  the store and its cursor reads (#2975, #2980) and a later review-fix PR (#3013), none about this. The code is unchanged at the head of `main`.
- Confidence: high. The behaviour is shown by all three checkers and explained from the source, and the contract is
  written in the class's Javadoc and asserted by the upstream test. The consequence is bounded: a leak until the TTL sweep.

### F2. `release()` deletes a snapshot under a lease taken between its check and its delete — BUG-SC
- Tests: `tests/FindingSnapshotReleaseUnderHoldTest.kt` (minimized), found first by the random
  `tests/ResultSnapshotStoreTest.kt` (scenario 2 of 12, minimized by Lincheck to the same one). Logs:
  `out/logs/FindingSnapshotReleaseUnderHoldTest.{classic,sc,jmm}.log`, `out/logs/ResultSnapshotStoreTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | release(): void | hold(): void |
  | | exists(): true |
  | *after:* exists(): false | |

  If `hold` linearizes first, `release` must defer and the snapshot survives (final `true`). If `release` comes first,
  thread 2's `exists` is `false`. No order gives `true` then `false`.
- Explanation: `release()` reads the lease count (line 499, 0), then removes the snapshot from the map (line 504) and
  deletes its cells, cursor readers, cursor holds and files (lines 508-514) without reading the count again.
  `hold()` (lines 470-475) reads the map, still holding the snapshot, and increments the count (line 473) in between.
  In the classic trace the switch falls inside `ConcurrentHashMap.replaceNode` of line 504, before the bin is
  emptied, and `hold`'s lock-free `get` still finds the node. The download then holds a lease on a deleted snapshot,
  and its next read fails in `requireSnapshot` with `largeCellValue.snapshotExpired` (lines 562-567).
- Contract: "Number of open writers or readers that need the content to stay on disk, so a streaming execution or a
  long download is never cut short by a release." (`ResultSnapshot.java:48-51`); `IResultSnapshotStore.hold`: "Keeps
  the content alive while a writer or a long download still needs it." (`IResultSnapshotStore.java:87-92`); PR #2975:
  "leases keep content alive while an execution streams or a download runs; a release is deferred rather than
  truncating a transfer". In the product, a download's `hold` (`DbCellValueServiceImpl.java:346`) can meet a release
  of an idle snapshot on another thread: `POST /api/rdb/cell/release` and the token sweep (every 60 s) call `isIdle`
  and then `release` (`DbLargeValueTokenServiceImpl.java:308`), and so does the store's expiry sweep (lines 518-533).
  The `isIdle` check does not close the window, which is inside `release()`.
- Hardware: not needed, a plain interleaving.
- Upstream: not found (same search as F1).
- Confidence: high that it happens and breaks the stated contract. The window is short (between a hold and a
  release of the same idle snapshot), so in practice it is rare.

## Tool gaps and limitations met
- **G1 (known limitation, see `repos/gkd` G3): `java.nio.file` calls in analysed code are faked and throw.** The
  first run of `FindingSnapshotLostReleaseTest` failed under all three checkers with `IllegalStateException: File
  operations are not supported in Lincheck` (`DeterministicFileMethodDescriptor`), thrown for `Path.resolve` in
  `FileResultSnapshotStore.snapshotDirectory` (line 1018) on the `release` path
  (`out/logs/first-run/FindingSnapshotLostReleaseTest.*.log`). Worked around with an ignore guarantee for the store's
  file methods `snapshotDirectory`, `deleteDirectory` and `writeIndex` (`tests/SnapshotSupport.kt`). They touch only
  the snapshot directory and the index file. `writeIndex` also iterates the `snapshots` key set without changing it.
- **G2 (slowness, L26-like): the experimental checker is slow on the `ConcurrentHashMap` CAS loop of
  `TaskEventThrottle`.** The first `TaskEventThrottleTest` (3 operations per thread, 12 × 2000) timed out under `sc`
  and `jmm` at 120 s without a failure, while `classic` passed in 85 s (`out/logs/first-run/`). The test was
  reduced to 2 operations per thread and 6 × 400 invocations.

## Notes
- The snapshot tests do not call `register()`: it names the snapshot with `UUID.randomUUID()`, and a different
  string in every execution lands in a different hash bucket of the store's map. The test constructor instead puts
  one `ResultSnapshot` with a fixed id into the private `snapshots` map by reflection: the state `register()` leaves
  (lines 366-373), without the index write. The snapshot directory does not exist, so `release()`'s file work finds
  nothing to delete and its index write fails with an `IOException`, which the store catches and logs (lines
  315-332; SLF4J has no provider, so the log is a no-op).
- `RunningTaskTest` reads the per-resource cancel counts only in the post part. The cancellation runs outside the
  monitor by design (`cancelRegisteredResourceAsync`, `RunningTask.java:149-160`), so a count read during the
  parallel part would fail falsely. Custom scenarios only, for that reason.
- Seen in the source and not tested (not candidates, no evidence beyond reading):
  `TerminalSession.detach` (`TerminalSessionManager.java:546-548`) removes a consumer without `notifyAll()`. A pump
  thread that waits in `publishOutput` (lines 559-563) for a full buffer to drain is then not woken when the last
  consumer leaves. That is when it should switch to trimming the detached output; it is woken again by a re-attach
  and acknowledgement or by `close()`. In `ApplicationExitCoordinator`, `acknowledge` sets the flag and then
  compares the pending exit (lines 89-96), and `fallbackIfUnacknowledged` reads the flag and then clears the pending
  exit (lines 122-125). Both can succeed, so an acknowledged exit can still run the fallback.
- `upstream/` (the sparse clone) was deleted after the work; `upstream-files.txt` lists the repository's JVM files.
