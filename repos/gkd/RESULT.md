# gkd-kit/gkd — github:gkd-kit/gkd@301e7e0a2aeb6ede954dcb93dbf53e56ae45a57d (li.gkd.app.logging.FileLogWriter)

JDK 17. gkd publishes no JVM artifact, so the tested class comes from the upstream sources at the pinned commit
(committed 2026-11-13). `gkd-app/src/commonMain/kotlin/li/gkd/app/logging/FileLogWriter.kt` is copied unmodified
(checked with `cmp`) to `kotlin-src/li/gkd/app/logging/` and compiled with `hunt-javac` together with one stub
(see Notes).
`kotlinx-serialization-core-jvm:1.12.0` is the version in gkd's `gradle/libs.versions.toml`.
It is fetched only for the `@Serializable` annotation on `LogWriterStatus`.
gkd builds with Kotlin 2.4.21; the kit's kotlinc is 2.2.0, so everything is compiled with
`HUNT_KOTLINC_ARGS=-Xskip-metadata-version-check`.
14 `hunt-*` calls were made (`hunt-fetch`, `hunt-javac`, four `hunt-compile`, two `hunt-run-class`, six `hunt-run`).
They started 12 test JVMs, so the count is 18 when each `hunt-run-class` counts as its three JVMs.
No jcstress run, no herd.

## Scope
gkd is a Kotlin Multiplatform app: an Android accessibility service, plus a desktop/simulator target (`jvmMain`) and
the `gkd-selector` parser library. The pinned commit has 1028 files (`upstream-files.txt`).
The survey grep of `GUIDE-RUN3.md` §2, run over all production source sets, matched 75 files.
Every match is in `gkd-app`; `gkd-selector` only has the word "Condition" in parser code.
A second grep looked for `@Synchronized`, `atomic(`, threads and executors. It found `MatchEventQueue`, `RuleRuntime`
and `MatchNodeReader`.

Almost all coordination in the app is a single monitor around plain state (`synchronized(lock)` in the matching
coordinator, the diagnostics recorders, the rule state and the permission and activity-result hosts), or delegation
to kotlinx.coroutines (`Mutex`, `MutableStateFlow`, conflated `Channel`), to JDK executors and semaphores, or to Kotlin
`lazy`.
Most of these classes also need an Android runtime, a coroutine scope with a dispatcher, app storage, or static
singletons.
The classes that only take a kotlinx `Mutex` are not inventory rows: `SubscriptionRepository` (through `MutexState`),
`BackupManager`, `SnapshotStore`, `UpdateStatus` and `PrivilegeRecovery`.

One class implements its own blocking coordination and can be built on a plain JVM:
`li.gkd.app.logging.FileLogWriter` (336 lines). It is the app's log sink, behind `LogUtils` (LogUtils.kt:9).
- Callers `append` (lines 76-128) into a bounded queue (count and byte limits).
  When the queue is full, the lowest-level lower entries are evicted, or the new entry is dropped (lines 99-122).
- One daemon worker thread, `gkd-log-writer`, is started by the constructor (line 258).
  It drains the queue in batches of up to 64 into dated files under the second lock `filesLock`
  (`drain`, lines 190-247). Before a batch, it writes a loss summary `log_queue_dropped=N total=M` (line 218).
- All shared state is under one `Object` monitor, with `wait()`/`notifyAll()`.
- `flush()` (lines 148-163) promises "Wait for entries and loss summaries accepted before this call; later traffic
  cannot starve it". It waits with `TimeUnit.NANOSECONDS.timedWait(lock, remaining)`.
- `close()` (lines 174-182) sets `closed` and calls `worker.join(5000)`.

It was the only structure tested.
Three properties were checked: no entry is lost or written twice, the per-thread order is kept, and an ERROR entry
is never dropped. The flush barrier was checked too.
Since every access is inside one monitor, the relaxed model cannot add behaviours over `sc`.
The value of the test is in the interleavings of `append`, eviction and the worker's batching, plus the flush
barrier.

`MatchEventQueue` was left out: it is fully `@Synchronized` and never waits.
The diagnostics recorders have the same shape as `FileLogWriter` minus the worker thread, and are much larger.
The rest needs Android or a coroutine scope (reasons in the inventory).
There is no vendored copy of a structure from the earlier runs (JCTools, Agrona, Disruptor, CLHM).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `li.gkd.app.logging.FileLogWriter` | buffer (bounded log queue + writer thread) | `synchronized` on an `Object` + `wait()`/`notifyAll()` over a Kotlin `ArrayDeque`; eviction or drop when full; one worker thread; second lock `filesLock` for the files; timed `wait` in `flush`, timed `join` in `close` (FileLogWriter.kt:60-74, 76-128, 148-182, 190-247) | `tests/FileLogWriterDrainTest.kt`, `tests/FileLogWriterFlushTest.kt` |
| `li.gkd.app.logging.LogUtils` | lazy init | static object; Kotlin `lazy` writer and a plain `closed` flag, read and changed under `synchronized(lock)` (LogUtils.kt:7-10, 68-112) | no: static singleton over `appStorage()`; one monitor; delegates to `FileLogWriter` |
| `li.gkd.app.matching.input.MatchEventQueue` | queue | `@Synchronized` methods over a Kotlin `ArrayDeque`, drop-oldest at capacity (MatchEventQueue.kt:4-45) | no: every method synchronized on the instance, no waiting; linearizable by inspection |
| `li.gkd.app.matching.AndroidMatchHost` (event consumer) | scheduler | `synchronized(eventDeque)` offer + one consumer `Job` relaunched from `invokeOnCompletion`; `@Volatile` `latestStateEvent`/`rootNode`; static `AtomicLong` ids (AndroidMatchHost.kt:79-81, 197, 327-361, 445) | no: Android accessibility service; coroutines on a dispatcher |
| `li.gkd.app.matching.MatchCoordinator` | scheduler | `synchronized(lock)` around a `MatchScheduleMachine`, `WeakHashMap` identities, plain counters; work launched on a `SupervisorJob` scope (MatchCoordinator.kt:36-55, 129-617) | no: needs a coroutine scope and the matching runtime; coroutines launched from plain code diverge under `sc`/`jmm` (`GUIDE-RUN3.md` §6); all state under one monitor |
| `li.gkd.app.matching.diagnostics.MatchDiagnostics` | buffer (bounded trace rings) | `synchronized(lock)` over `ArrayDeque`s with drop counters; `@Volatile` `enabled`/`systemRecorder` as fast-path flags re-checked inside the lock (MatchDiagnostics.kt:165-180, 237-240, 424-425, 555-556) | no: 960-line recorder; same single-monitor shape as `FileLogWriter`, without a worker thread |
| `li.gkd.app.matching.diagnostics.MatchQueryEvidence` | buffer | `synchronized(lock)` over plain lists; `@Volatile incomplete` (MatchQueryEvidence.kt:4-12) | no: all mutation under one monitor; the volatile field is a published flag |
| `li.gkd.app.matching.diagnostics.MatchSystemRecorder` | buffer | `synchronized(lock)` over a bounded step list; `@Volatile sealed` (MatchSystemRecording.kt:45-62) | no: same shape |
| `li.gkd.app.matching.diagnostics.MatchDiagnosticFiles` | other (work queue) | static object; `synchronized(lock)` map of pending captures + kotlinx `Mutex` + conflated `Channel` drained by a coroutine on `Dispatchers.IO` (MatchDiagnosticFiles.kt:100-190) | no: static, `applicationScope()` coroutine, app storage |
| `li.gkd.app.development.matching.MatchDebugRuns` | registry | static object; `synchronized(lock)` over `runs`/`jobs` maps (MatchDebugRuns.kt:39-130) | no: static; needs `MatchingRuntime.coordinator` |
| `li.gkd.app.rule.ResolvedRule` | state machine | rule state read and changed under `synchronized(runtime)`, the shared `RuleRuntime` (ResolvedRule.kt:28-216) | no: needs parsed subscription rules; one monitor |
| `li.gkd.app.rule.RuleRuntime` | other | kotlinx.atomicfu `atomic` trigger and change time, `@Synchronized` writers (RuleRuntime.kt:29-55) | no: two atomic references, serialised writes, single atomic reads |
| `li.gkd.app.settings.PersistedValue` (private, SettingsRepository.kt) | cache (write-behind) | kotlinx `Mutex` + atomicfu `SynchronizedObject` + `MutableStateFlow` + conflated `Channel` + version counter (SettingsRepository.kt:38-170) | no: private class; suspend operations on a coroutine scope writing through `SettingsStorage` |
| `li.gkd.app.state.MutexState` | lock | kotlinx `Mutex` + `MutableStateFlow` busy flag (MutexState.kt) | no: delegates to kotlinx.coroutines |
| `li.gkd.app.ui.share.ActivityResultRequests` | future | kotlinx `Mutex` with an owner + `synchronized(stateLock)` over a pending-request flow (ActivityResultRequests.kt:130-180) | no: Android activity-result API |
| `li.gkd.app.permission.PermissionHostCommands` | registry | `synchronized(this)` over a command flow and a plain `nextCommandId` (PermissionHostCommands.kt:32, 66-150) | no: Android permission host; one monitor |
| `li.gkd.app.permission.PermissionRequestCoordinator` | state machine | `synchronized(lock)` over plain flags and the active prompt (PermissionRequestCoordinator.kt:26-34, 42-172) | no: Android; one monitor |
| `li.gkd.app.matching.input.AndroidForegroundState` | state machine | static object; `synchronized(lock)` + `@Volatile foregroundPending` (AndroidForegroundState.kt:62-66, 130-132) | no: Android, static state |
| `li.gkd.app.matching.query.MatchNodeReader` | pool | `ThreadPoolExecutor` over an `ArrayBlockingQueue`, `Semaphore` admission, `CopyOnWriteArrayList` of threads (MatchNodeReader.kt:40-62) | no: real threads and timed `Future.get`; delegates to the JDK |
| `li.gkd.app.priv.AutomationService` | lock | `synchronized(connectLock)` connect sequence (AutomationService.kt:155-182) | no: Android privileged service |
| `li.gkd.app.development.AndroidServerDiagnostics` | other | `@Volatile stopping` + `synchronized(sessionLock)` (AndroidServerDiagnostics.kt:15-71) | no: Android, app storage |
| `li.gkd.app.platform.screenshot.MediaProjectionScreenshotSession` | state machine | `@Volatile closed` (MediaProjectionScreenshotSession.kt:53) | no: Android `MediaProjection` |
| `li.gkd.app.external.ExternalCalls` | other | static object; `synchronized(lock)` around a token file (ExternalCalls.kt:9-39) | no: static, file I/O, one monitor |
| `li.gkd.app.DesktopRuntime` (companion) | lazy init | `@Volatile current` + `synchronized(Companion)` (DesktopRuntime.kt:63, 116, 246) | no: desktop application singleton |
| `li.gkd.app.window.WindowsWindowFrameController` | registry | static `ConcurrentHashMap liveControllers` + `@Volatile layout` (WindowsWindowFrameController.kt:34, 38, 308, 325) | no: Windows window handles; delegates to the JDK map |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FileLogWriterDrainTest` | `li.gkd.app.logging.FileLogWriter` | T1 and T2 `append` against the worker's `drain`. Programs "slots" (queue of 1: DEBUG d1, INFO i1 ‖ ERROR e1, DEBUG d2) and "bytes" (256-byte budget: large INFO i1, DEBUG d1 ‖ large ERROR e1), then a stop entry. Post: nothing lost or doubled, per-thread order, e1 written, loss totals grow. Control: some execution drops an entry | PASS (control caught; 150 + 100 invocations, 102 s) | FAIL ("Concurrent test has hung", no trace, in the control, 102 s) | FAIL ("Concurrent test has hung", no trace, in the control and in "slots", 91 s) | NO-FINDING (classic); `sc`/`jmm`: TOOL-GAP |
| `FileLogWriterFlushTest` | `li.gkd.app.logging.FileLogWriter` | T1 `append` a1 then `flush()`, a1 must be in the file; T2 `append` b1, b2; same post checks | FAIL (livelock in `flush`, tool gap G1) | not run | not run | TOOL-GAP |
| `ToolGapTimedWaitTest` | none (reproducer) | waiter `while (!ready) lock.wait(1000)` in `synchronized(lock)` ‖ main sets `ready` + `notifyAll` under the lock, then joins. Control: the same with `wait()` | FAIL (control PASS) | FAIL (control PASS: exhausted, 2 executions) | FAIL (control PASS: exhausted, 2 executions) | TOOL-GAP (G1) |

Logs: `out/logs/<class>.<method>.log`; the superseded first runs are in `out/logs/first-run/`.

What the classic pass covers: the control was caught within 100 invocations, with
`Run(written=[e1, i1, stop], dropped=2, queued=0, summaries=[1, 2], problems=[])`.
So the explored executions finish and reach the drop and eviction paths of `append`, and the loss summaries.
After that, 150 "slots" and 100 "bytes" invocations had no problem.
Each execution ends through the directory hook described in Notes, not through `close()`.

## Findings
None. By reading the code, `FileLogWriter` keeps every queue field under `lock`.
The worker publishes `firstInFlight` before it leaves the monitor and clears it, with `reportedDrops`, in `finally`.
So a `flush` that starts while a batch is in flight still waits for it: line 154 checks `firstInFlight <= target`.
An `append` either queues, evicts a strictly lower level, or counts a drop, and every drop eventually gets a summary.
The classic run found no execution that breaks this.

## Tool gaps and limitations met
- **G1 (new): a timed `Object.wait` returns at once and keeps the monitor; a timed `Thread.join` does not wait for
  the thread.**
  - How the build handles it: `MonitorTransformers.kt` (jvm-agent, lines 264-313) replaces `wait(J)V`/`wait(JI)V`
    with `Injections.waitWithTimeout`. `ManagedStrategy.wait` then begins with
    `if (withTimeout) return // timeouts occur instantly` (ManagedStrategy.kt:1224-1226), before the monitor is
    released. The classic and the experimental strategies share this code.
  - What it does to a guarded loop: `synchronized (m) { while (!cond) m.wait(t) }` spins with the monitor held.
    The thread that would set `cond` can never take the monitor, and every checker reports "All unfinished threads
    are in livelock". Since `System.nanoTime` is a constant, a deadline never expires either.
  - Reproducer: `tests/ToolGapTimedWaitTest.kt`. It fails under `classic`, `sc` and `jmm`, while its untimed control
    passes under all three.
  - In gkd: `FileLogWriter.flush()` loops 5001 times at FileLogWriter.kt:154 on
    `NANOSECONDS.timedWait(Object#4, 5000000000)` while the worker waits for the monitor
    (`out/logs/FileLogWriterFlushTest.classic.log`). The flush barrier cannot be checked.
  - Timed join: `Thread.join(millis)` gets an `Injections.onThreadJoin` hook that returns at once when timed
    (ManagedStrategy.kt:750-755). The original `join(millis)` call is left in place after the hook
    (ThreadTransformers.kt:126-185), so it blocks the JVM thread natively. Because of this, `FileLogWriter.close()`
    (`worker.join(5000)`, line 179) was kept out of the tests. Read in the code, not run.
  - Not in `data/lincheck-issues.json`: L34 is the timed `park`, a different path that waits forever instead of
    returning at once.
  - The `sc`/`jmm` timeouts that concurrency-limits reported for `Object.wait(timeout)` in a synchronized loop
    (`repos/concurrency-limits/RESULT.md`, put down there to L26) may be this gap. Not checked.
- **G2: `sc` and `jmm` report "Concurrent test has hung" with no trace on the `FileLogWriter` programs.**
  - The programs are only `synchronized`, untimed `wait`/`notifyAll`, `Thread.start`/`join`, and `java.io.File`
    writes. Classic needs 0.2-0.4 s per invocation.
  - Under `jmm`, some executions complete: the worker's `StopWorker` end is logged 4 times. Then an execution hangs,
    both in the control (after 55 s) and in "slots".
  - Under `sc`, the control hangs after 102 s, and no `StopWorker` end is logged.
  - Not reduced, because the budget was used up. Likely candidates: L26 (monitor-heavy code is slow under the
    experimental strategy, only partly fixed), or L33 (a class first used inside an execution), or a thread ended by
    an exception that nothing joins.
  - Reproducer: `tests/FileLogWriterDrainTest.kt` (`sc`, `jmm`).
- **G3 (limitation): `java.nio.file` calls in analysed code are faked and throw.**
  - The message is "File operations are not supported in Lincheck" (`DeterministicFileMethodDescriptor`).
  - The first version of the test read the log directory with `Files`/`Path`, and crashed
    (`out/logs/first-run/FileLogWriterDrainTest.classic.nio-crash.log`).
  - `java.io.File` and `kotlin.io` work, and `FileLogWriter` itself uses only those. Worked around in the test.
- The first `FileLogWriterDrainTest` run timed out under all three checkers (120 s, `out/logs/first-run/`), because
  the JDK date formatting inside `writeBatch` (`SimpleDateFormat`, line 263) was explored too.
  `ignoringJdkIo()` (`tests/Support.kt`) runs `java.text.*`, `sun.util.*`, `Calendar`, `GregorianCalendar`,
  `TimeZone` and `Date` as ignored sections. `warmUp` fills their caches on real threads first.
- `[WARN] Failed to get object field offset for field arg$1/arg$2` appears in every log; harmless here.

## Notes
- Stub: `kotlin-src/li/gkd/app/logging/LogPlatformStub.kt`, not an upstream file.
  - `enum LogLevel` is copied verbatim from `LogPlatform.kt:5-10`.
  - `writePlatformLog` is the JVM `actual` body from `LogPlatform.jvm.kt:16-18`, without `expect`/`actual`.
  - Neither affects the tested behaviour: `writePlatformLog` is called only after a failed write.
- How executions end: `close()` uses a timed join (G1), so the test ends the worker through the directory object
  instead.
  - `LogDirectory` (`tests/Support.kt`) is a `java.io.File` subclass. It overrides `listFiles()`, which `writeBatch`
    calls after writing and closing a batch (line 324).
  - After the main thread calls `requestStop()` and appends a last `<stop>` entry, the first such listing that finds
    the queue empty throws `StopWorker`. `StopWorker` is an `Error`, so it passes `catch (error: Exception)` at
    line 224 and ends the worker thread.
  - Every earlier entry is then written or counted as dropped. The post-checks allow only `<stop>` to stay queued.
- Control fix: the drain control first accepted any `LincheckAssertionError`.
  - The `jmm` log was produced before the fix, so its "control … caught" line is in fact a hang.
  - The control now counts only its own `control: Run(` failure. The `sc` run used the fixed control.
  - The classic control failure (the `Run(...)` above) is genuine.
- Paths: the logs show `./...`, which is the real path of `.`.
- `upstream/` (sparse clone at the pinned commit) was deleted after the work, together with the scratch directories
  `out/logdir-*`.
