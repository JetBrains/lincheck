# mihonapp/mihon — github:mihonapp/mihon@2cf5477dd03632af1ba30b5a1a5da0dfaedb8637 (Installer, DownloadStream, DeDupeConcurrentRequests)

JDK 17. mihon is an Android app with no published JVM artifact, so the tested classes come from the upstream sources at
the pinned commit (committed 2026-12-12, still main's HEAD when cloned). Four files are copied unmodified (checked
with `cmp`) to `kotlin-src/` and compiled with `hunt-javac` together with the stubs listed in Notes:
`app/src/main/java/eu/kanade/tachiyomi/extension/installer/Installer.kt`, `.../extension/model/InstallStep.kt`,
`.../ui/reader/model/DownloadStream.kt` and `.../data/coil/DeDupeConcurrentRequests.kt`.
No Maven artifact was fetched: kotlinx-coroutines-core 1.7.3 and kotlin-stdlib 2.2.0 come from the Lincheck classpath
(mihon builds with Kotlin 2.5.0 and kotlinx-coroutines 1.11.0; the four files compiled with the kit's kotlinc 2.2.0
without extra flags).
13 `hunt-*` calls: `hunt-javac`, three `hunt-compile`, seven `hunt-run-class`, two `hunt-run`. No jcstress, no herd
(both findings are plain interleavings).

## Scope
The pinned commit has 959 Kotlin/Java files (`upstream-files.txt`): `app` (634), `domain` (126), `core/common` (52),
`presentation-core` (40), `data` (27), `source-api` (19), plus small modules. The survey grep of `GUIDE-RUN3.md` §2 over
every production source set matched 57 files; a second grep looked for `@Synchronized`, executors, threads,
`ThreadLocal` and weak maps. Most hits are Android-bound (WorkManager workers, notifiers, the WebGPU viewer, the
download service), kotlinx-coroutines delegation (`Mutex`, `Semaphore`, `Channel`), a ConcurrentHashMap used as a
cache (`AndroidSourceManager`, `AssistContentManager` — not inventory rows), or textbook double-checked token refreshes
in the tracker interceptors.

Three classes implement their own coordination and can be built on a plain JVM:

- `eu.kanade.tachiyomi.extension.installer.Installer` (171 lines): the extension install queue behind
  `ExtensionInstallService`. One active entry in an `AtomicReference` (`waitingInstall`), a
  `Collections.synchronizedList` queue, a private cancel listener reached through the static `cancelInstallQueue`.
  `addToQueue` and `continueQueue` run on the main thread (service start, result broadcast); cancels "come from any
  thread, not only main" (line 26). It was made for off-main-thread cancels two months before the pinned commit
  (commits 07b9fb695 "Fix extension installer crash when cancelling off the main thread" and ae749bb4f "Only cancel the
  install of the extension being cancelled"). Tested with the base class's own `processEntry` and `cancelEntry`
  through a minimal subclass (`ready = true`, like `PackageInstallerInstaller`).
- `eu.kanade.tachiyomi.ui.reader.model.DownloadStream` (132 lines): "A download's bytes as they arrive, for one
  reader" — the download thread appends, the stream decoder reads and blocks; one monitor with `wait`/`notifyAll`. This
  is the "download queue" primitive of the brief. `Reader.await` (a timed `wait`) is left out (tool gap of gkd).
- `eu.kanade.tachiyomi.data.coil.DeDupeConcurrentRequests` (45 lines): de-duplicates concurrent image requests per key
  with a synchronized map of `CompletableDeferred`s.

The rest is in the inventory with the reason it was not tested. There is no vendored copy of a structure from the
earlier runs (JCTools, Agrona, Disruptor, ConcurrentLinkedHashMap).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `eu.kanade.tachiyomi.extension.installer.Installer` | queue | one active entry in `kotlin.concurrent.atomics.AtomicReference` (compiled to `java.util.concurrent.atomic.AtomicReference`) + `Collections.synchronizedList` queue + static `CopyOnWriteArraySet` of cancel listeners; cancel from any thread, queue steps on the main thread (Installer.kt:24-29, 78-143, 158-169) | `tests/InstallerQueueTest.kt`, `tests/FindingInstallerCancelClobberTest.kt`, `tests/FindingInstallerCancelMissTest.kt` |
| `eu.kanade.tachiyomi.ui.reader.model.DownloadStream` | buffer | `synchronized` on one `Object` + `wait()`/`notifyAll()` over a plain growable `ByteArray`, `size`, `done`, `error`; one writer, one reader; timed `wait` in `Reader.await` (DownloadStream.kt:13-132) | `tests/DownloadStreamTest.kt` |
| `eu.kanade.tachiyomi.data.coil.DeDupeConcurrentRequests` | future | `synchronized(mutableMapOf)` `getOrPut` of a `CompletableDeferred<Boolean>` per key; the leader completes it in `finally`, waiters await and retry (DeDupeConcurrentRequests.kt:142-172) | `tests/DeDupeConcurrentRequestsTest.kt` |
| `eu.kanade.tachiyomi.network.interceptor.RateLimitInterceptor` | rate limiter | fair `Semaphore(1)` + `synchronized(ArrayDeque<Long>)` + timed `Object.wait`/`notifyAll`; `android.os.SystemClock` (core/common, RateLimitInterceptor.kt:64-127) | no: the timed `wait` (line 102) returns at once and keeps the monitor under every checker (gkd `ToolGapTimedWaitTest`), so a scenario that fills the window livelocks; Android clock; below the limit it is one monitor around a deque |
| `mihon.core.common.cache.TtlDiskCache` | cache | kotlinx `Mutex` around a plain `LinkedHashMap` and counters + conflated `Channel` drained by a coroutine for index saves; `java.nio.file.Files.move` (TtlDiskCache.kt:47-67, 118-148, 303-305) | no: suspend API on a coroutine scope; `java.nio.file` is faked by Lincheck (gkd G3); all state under one `Mutex` |
| `eu.kanade.tachiyomi.data.download.DownloadCache` | cache | kotlinx `Mutex` for writers; `@Volatile` copy-on-write maps/sets (`RootDirectory`, `SourceDirectory`, `MangaDirectory`) read without the lock; renewal and disk-save jobs (DownloadCache.kt:109-132, 248-370, 498-526) | no: Android `Context`, `UniFile`, ProtoBuf, coroutines on `Dispatchers.IO`; writers replace immutable collections under one `Mutex` |
| `eu.kanade.tachiyomi.data.cache.CoverCache` | registry | `synchronized(customCoverNames)` + `@Volatile customCoversIndexed` fast path + an indexing coroutine reconciled through `deletedWhileIndexing` (CoverCache.kt:43-58, 84-88, 98-146) | no: Android `Context` and file I/O; by reading, only a set ‖ delete of the same cover can leave names and files out of step (not tested) |
| `eu.kanade.tachiyomi.data.download.DownloadPendingDeleter` | other | `@Synchronized` methods over `SharedPreferences` and a plain `lastAddedEntry` (DownloadPendingDeleter.kt:33, 41-98) | no: Android `SharedPreferences`; one monitor |
| `eu.kanade.tachiyomi.data.download.Downloader` | scheduler | kotlinx `Mutex` + kotlinx `Semaphore` of page slots + `@Volatile` flags (Downloader.kt:102-117, 287-413) | no: Android service, coroutines |
| `eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader` | scheduler | `synchronized(chunkProcessLock)` + `ConcurrentHashMap` of download `Job`s + `@Volatile selectedIndex` + `synchronized(page)` (HttpPageLoader.kt:37-44, 79-96, 227, 278) | no: coroutines on `Dispatchers.IO`, `HttpSource`, `ChapterCache` |
| `eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer` | scheduler | `synchronized(lock)` over page state + two single-thread executors + `@Volatile` fields (WebGpuViewer.kt:116-123, 1095-1340) | no: Android `View` and WebGPU |
| `eu.kanade.tachiyomi.extension.ExtensionManager` | registry | kotlinx `Mutex loadMutex` + `@Volatile` state (ExtensionManager.kt:69-71, 162, 354-366) | no: Android `PackageManager`, coroutines |
| `eu.kanade.tachiyomi.data.library.LibraryUpdateWorker` | scheduler | kotlinx `Semaphore(5)` + `AtomicInt`/`AtomicBoolean` + `CopyOnWriteArrayList`s + `synchronized` on a preference (LibraryUpdateWorker.kt:252-295) | no: Android WorkManager worker |
| `tachiyomi.domain.storage.service.StorageManager` | lazy init | `@Volatile Lazy<UniFile?>` replaced on a preference change + `ConcurrentHashMap` of child directories (StorageManager.kt:30-37, 43-58) | no: Android `UniFile`, `Context` |
| `eu.kanade.tachiyomi.data.track.kitsu.KitsuInterceptor` (and the Shikimori, Comick, MangaBaka, Bangumi, Hikka, MyAnimeList interceptors) | lazy init | `@Volatile oauth` + `synchronized(this)` double-checked token refresh (KitsuInterceptor.kt:18-40) | no: tracker objects, OkHttp chains, wall clock in `isExpired`; textbook double-checked refresh on a volatile field |
| `eu.kanade.tachiyomi.network.OkHttpExtensions` (`Call.asObservable` request arbiter) | other | `AtomicBoolean.compareAndSet` once per subscription (OkHttpExtensions.kt:33-35) | no: one CAS; RxJava, OkHttp |
| `mihon.core.archive.ArchiveInputStream` | other | `@Volatile isClosed` + `synchronized` close (ArchiveInputStream.kt:12-15, 52-59) | no: native libarchive |
| `eu.kanade.tachiyomi.extension.installer.PackageInstallerInstaller`, `ShizukuInstaller` | state machine | subclasses of `Installer`; `@Volatile activeSession`, session filter in the result receiver (PackageInstallerInstaller.kt:33-160) | no: Android `PackageInstaller`, Shizuku; their base class is tested |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `InstallerQueueTest` | `eu.kanade.tachiyomi.extension.installer.Installer` | init `add(2)`, `add(3)` (2 installing, 3 queued); custom scenarios `cancel(3)‖add(4)`, `cancel(2)‖add(4)`, `cancel(4)‖installed()`, `cancel(2)‖cancel(3)`; post `state()`; `add`/`installed` in non-parallel group "main"; 3000 invocations each | TIMEOUT (scenarios 1-2 passed, in scenario 3 at 120 s) | FAIL (scenario 4) | FAIL (scenario 4) | BUG-SC (F2, third path) |
| `FindingInstallerCancelClobberTest` | same | init `add(2)`, `add(3)`; `cancel(2)` ‖ `installed()`; post `checkClobber()` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| `FindingInstallerCancelMissTest` | same | init `add(2)`, `add(3)`; `cancel(3)` ‖ `installed()`; post `state()` | FAIL | FAIL | FAIL | BUG-SC (F2) |
| `DownloadStreamTest` | `eu.kanade.tachiyomi.ui.reader.model.DownloadStream` | litmus "stream": `append([1,2])`, `append([9,3],1,1)`, `finish()` ‖ read loop with a 2-byte buffer, expects `123 ended`; "close": `append([1])`, `append([2])`, `finish()` ‖ `read()`, `close()`, `available()`, `read()`, expects `1 0 IOException`, writer never throws | PASS (1000 invocations) | PASS (exhausted: 34 executions of which 15 consistent, all `123 ended`; 37, all `1 0 IOException`) | TIMEOUT (no output in 120 s) | NO-FINDING |
| `DeDupeConcurrentRequestsTest` | `eu.kanade.tachiyomi.data.coil.DeDupeConcurrentRequests` | litmus: two coroutines (`startCoroutine`, no dispatcher) on two threads call `apply("page")`; "fail": first block run throws, expects `E v2 runs=2 overlap=false`; "ok": expects `v1 v2 runs=2 overlap=false` | PASS (1000 invocations) | PASS (exhausted, 73 + 73 executions, only the expected outcomes) | TIMEOUT ("fail" exhausted, 73 executions, expected outcome only; "ok" unfinished at 120 s) | NO-FINDING |

Logs: `out/logs/<class>.<method>.log`. The two superseded versions of `FindingInstallerCancelClobberTest` are in
`out/logs/first-version/` and `out/logs/second-version/` with their sources (`*.kt.txt`); see F1.
No log has a `VerifyError` or "Failed to retransform".

## Findings
### F1. A cancel of the extension whose install is just finishing stops the installer service while the next extension installs — BUG-SC
- Test: `tests/FindingInstallerCancelClobberTest.kt`, logs: `out/logs/FindingInstallerCancelClobberTest.{classic,sc,jmm}.log`
  (all three FAIL; earlier versions in `out/logs/first-version/`, `out/logs/second-version/`).
- Scenario and observed results (classic report):
  ```
  | add(2): void                             |                   |
  | add(3): void                             |                   |
  | cancel(2): void                          | installed(): void |
  | checkClobber(): IllegalStateException #1 |                   |
  #1: java.lang.IllegalStateException: cancel(2) hit entry 3: 2=Idle 3=Installing active=3 stops=1
  ```
  sc and jmm: `cancel(2) hit entry 3: 2=Installed 3=Installing active=3 stops=1` (same path, the two step reports for
  entry 2 land in the other order). `checkClobber()` throws when entry 2's result was reported for entry 2, entry 3 is
  reported `Installing`, and entry 3 is not the active entry or `stopSelf()` was called. Sequentially it returns "ok":
  `installed()` first leaves 3 active with the service running (the cancel then finds nothing); `cancel(2)` first
  never reports 2 `Installed` (the result then goes to the active entry 3).
- Explanation: `cancelQueue` reads `waitingInstall` once (Installer.kt:129, `AtomicReference.get`) and acts on that
  copy later: it compares it with the cancelled entry (line 136), stores `null` (line 138, unconditional `set`) and
  calls `checkQueue` (line 139). In the printed execution, thread 2's `continueQueue` takes entry 2
  (line 79, `getAndSet(null)`), reports it `Installed` (line 81) and calls `checkQueue`, which waits for the queue lock
  that thread 1 holds while scanning (lines 96, 131). Thread 1 then falls back to its copy (line 132), stores `null`
  into the already empty slot, and its own `checkQueue` promotes entry 3 (lines 101-104: CAS, `removeAt(0)`,
  `processEntry` → `setInstalling(3)`) and reports 2 `Idle` (line 141). Thread 2 gets the lock, sees an empty queue
  and calls `service.stopSelf()` (lines 97-98). The execution graph of the sc/jmm reports shows the same order through
  its `rf` edges (T1:12 `getAndSet` reads entry 2, T0:294 store of null, T0:339-340 CAS null → entry 3). By reading, the
  same window also lets the store at line 138 erase entry 3 after thread 2's `checkQueue` promoted it. No access is
  plain: every shared access is a volatile/CAS on the `AtomicReference` or inside the queue's monitor, so `jmm` cannot
  differ from `sc`.
- Contract: Installer.kt:26 "Guarded by itself: cancellation comes from any thread, not only main"; Installer.kt:130
  "Every new install cancels its own previous attempt first, which mustn't hit another extension's install";
  Installer.kt:87 "The provided service will be stopped if the queue is empty"; Installer.kt:50-51 "Call
  [continueQueue] when the install process for this entry is finished to continue the queue".
  In the app, `ExtensionInstallService.onDestroy` calls `installer?.onDestroy()` (ExtensionInstallService.kt:62-63),
  which cancels `PackageInstallerInstaller`'s install coroutines and unregisters its result receiver
  (PackageInstallerInstaller.kt:157-160); `Installer.onDestroy` reports only queued entries as `Error` (lines 113-116),
  so entry 3 never gets a final step.
- How it is reached in the app: `PackageInstallerInstaller.cancelEntry` returns `true` for the active entry when
  `abandonSession` throws `SecurityException` — "Highly likely the session has succeeded" (lines 142-151) — which is
  exactly when the success broadcast calls `continueQueue(InstallStep.Installed)` on the main thread (line 80); it also
  returns `true` before the entry's session exists (line 101 sets `activeSession = null`). Cancels come from
  `ExtensionInstaller.cancelInstall`, which every new download of the same extension calls first
  (ExtensionInstaller.kt:67, 178-180).
- Test design: a first version compared the whole state (`state()`) for linearizability and failed under all three
  checkers, but with milder outcomes: classic `active=3 2=Idle 3=Installing stops=0` (the result of entry 2 is
  dropped because the cancel had already emptied the slot), sc/jmm `active=null 2=Idle 3=Installing stops=1` (the
  result goes to entry 3, then `processEntry`'s late `setInstalling(3)` lands). The second version kept a step
  history in a `ConcurrentLinkedQueue` to exclude those: classic failed as above, sc/jmm timed out. The final version
  records steps in an `AtomicReferenceArray` and a flag.
- Hardware: not needed — a plain interleaving (a thread switch inside `cancelQueue`), no reordering involved.
- Upstream: not found (GitHub issue search "installer cancel", "extension stuck installing"); the class was last
  changed in ae749bb4f (2026-10-12) and the pinned commit is main's HEAD.
- Confidence: high that the unmodified class has the race (all three checkers, explained line by line); medium for
  frequency in the app, since the cancel must coincide with the result broadcast and `cancelEntry` must return `true`
  for the active entry. A test of `PackageInstallerInstaller` with fakes for `PackageInstaller` would raise it.

### F2. A cancel of a queued extension that the main thread starts at the same moment is lost — BUG-SC
- Test: `tests/FindingInstallerCancelMissTest.kt`, logs: `out/logs/FindingInstallerCancelMissTest.{classic,sc,jmm}.log`
  (all three FAIL); third path in `out/logs/InstallerQueueTest.{sc,jmm}.log`.
- Scenario and observed results (classic report):
  ```
  | add(2): void                                           |                   |
  | add(3): void                                           |                   |
  | cancel(3): void                                        | installed(): void |
  | state(): active=3 2=Installed 3=Installing 4=- stops=0 |                   |
  ```
  sc and jmm: `state(): active=3 2=Installed 3=Idle 4=- stops=0`. Both sequential orders give
  `active=null 2=Installed 3=Idle 4=- stops=1`: entry 3 is removed from the queue (line 135) or, once active, cleared
  (line 138) and the service stops.
- Explanation: `cancelQueue` reads `waitingInstall` (Installer.kt:129), searches the queue under its lock (line 131)
  and removes what it found (line 135) in three separate steps; `checkQueue` on the main thread moves the next entry
  from the queue into `waitingInstall` (lines 101-102, CAS + `removeAt(0)` under the queue lock).
  Classic path: thread 2's `continueQueue` empties the slot (line 79) and its `checkQueue` holds the queue lock with
  entry 3 read (lines 96, 101); thread 1 reads the slot as empty (line 129) and waits for the lock; thread 2 promotes
  entry 3 and starts it (lines 101-104); thread 1 finds the queue empty, its copy is empty, and it returns at line 133.
  sc/jmm path: thread 1 finds entry 3 in the queue (line 131); thread 2 promotes it before thread 1's
  `queue.remove` (line 135), which then finds nothing; thread 1's copy (entry 2) does not match (line 136), so it only
  reports 3 `Idle` (line 141) while entry 3 installs.
  Third path (`InstallerQueueTest`, `cancel(2)‖cancel(3)`, sc and jmm,
  `active=null 2=Idle 3=Installing 4=- stops=1`): `cancel(2)`'s `checkQueue` promotes entry 3, and `processEntry`
  runs only after the lock is released (line 104); `cancel(3)` runs in between, clears the slot, stops the service and
  reports 3 `Idle`; then `processEntry` starts entry 3 and reports it `Installing` (line 58).
- Contract: Installer.kt:161-163 "Attempts to cancel the installation entry for the provided download ID. Runs on the
  calling thread, so the cancellation is done by the time this returns."; Installer.kt:26 "Guarded by itself:
  cancellation comes from any thread, not only main". The entry was in the queue or in the active slot the whole
  time, and both sequential orders cancel it.
- How it is reached in the app: a new download of an extension first cancels that extension's earlier attempt
  (ExtensionInstaller.kt:66-67, 178-180), and `ExtensionManager.cancelInstallUpdateExtension` cancels from the UI
  (ExtensionManager.kt:289-291); the queue moves on in the result broadcast on the main thread. `ShizukuInstaller` and
  `PackageInstallerInstaller` both return `true` from `cancelEntry` for an entry that is not active, so the sc/jmm path
  applies to both; the classic path returns before `cancelEntry`.
- Hardware: not needed — plain interleavings.
- Upstream: not found (same searches as F1).
- Confidence: high that the unmodified class has the race (all three checkers, three paths); medium for impact (needs
  a cancel at the moment the previous install finishes).

## Tool gaps and limitations met
- **jmm does not finish data-race-free lock or coroutine programs in 120 s.** `DownloadStreamTest.jmm` printed nothing
  in 120 s, while `sc` exhausted both programs in 31 s (34 and 37 executions). `DeDupeConcurrentRequestsTest.jmm`
  exhausted the "fail" program (73 executions, expected outcome only) and was still in the "ok" program at 120 s; `sc`
  needed 110 s for 73 + 73 executions. Every shared access of `DownloadStream` is inside one monitor, and
  `DeDupeConcurrentRequests` uses a monitor and `CompletableDeferred`'s atomics, so the relaxed model cannot add
  outcomes; recorded as TIMEOUT (L26, lock-heavy code slow under `sc`/`jmm`, partly fixed).
- **JDK concurrent collections in test fakes slow the experimental checker down.** The second version of
  `FindingInstallerCancelClobberTest` recorded steps in a `ConcurrentHashMap` and a `ConcurrentLinkedQueue`; `sc` and
  `jmm` timed out at 120 s although classic failed in 20 s. With an `AtomicReferenceArray` and an `AtomicBoolean`
  instead, `sc` and `jmm` fail in 19 s (`out/logs/second-version/`).
- **The interleaving table of sc/jmm reports is not in execution order.** In `FindingInstallerCancelClobberTest.sc.log`
  the table lists thread 1's whole `cancel(2)` (including the store of null and its `checkQueue`) before thread 2's
  `getAndSet(null): Entry#1`, which cannot have read entry 2 after that store; the execution graph's `rf` edges give
  the real order (see F1). Read the graph, not the table, for these checkers.
- Classic needs about 20 ms per invocation for the Installer scenarios: 3000 invocations per custom scenario did not
  fit the four scenarios of `InstallerQueueTest` into 120 s (TIMEOUT in scenario 3 after passing scenarios 1 and 2).
- `[WARN] Failed to get object field offset for field arg$1` appears in the logs; harmless here.

## Notes
- Stubs (not upstream, in `kotlin-src/`): `android/content/Context.kt` (empty abstract class), `android/app/Service.kt`
  (`stopSelf()`, overridden by the test to count calls), `android/net/Uri.kt` (empty abstract class; entries compare it
  by identity), `androidx/annotation/CallSuper.kt`, `logcat/LogPriority.kt` (the constants only),
  `tachiyomi/core/common/util/system/LogcatExtensions.kt` (same signature, logs nothing),
  `mihon/app/di/AppGraphUtils.kt` (`Context.appGraph` returns the test's graph instead of the Metro graph),
  `eu/kanade/tachiyomi/extension/ExtensionManager.kt` (`setInstalling`/`updateInstallStep`; upstream they forward the
  step to a `MutableStateFlow` kept in a `ConcurrentHashMap`, ExtensionManager.kt:298-304; the tests record steps in a
  `ConcurrentHashMap` or an `AtomicReferenceArray`). None of them takes part in the installer's coordination.
- Test fixture (`tests/InstallerSupport.kt`): each test instance builds its own `Installer`, fetches its private
  `cancelListener` by reflection (a read, outside the operations) and calls it directly; `onDestroy()` on the fresh,
  empty installer first unregisters it from the static `cancelListeners` set, so no installer of an earlier execution
  is reachable. The Kotlin `lazy` `extensionManager` is initialised in the constructor (warm-up `processEntry` of id 0,
  then cleared), because `kotlin.*` is not instrumented.
- The `state()` observer reads the active entry and then calls `onDestroy()`, which reports still-queued entries as
  `Error`, so the queue is visible in the steps; it is only used in post parts, never in parallel.
- The second version's source (`out/logs/second-version/FindingInstallerCancelClobberTest.kt.txt`) uses a
  `HistoryExtensionManager` that was removed from `tests/InstallerSupport.kt` afterwards; the first version's uses the
  fixture as it is now (only `RecordingExtensionManager` became `open` and the fixture got a constructor parameter).
- `upstream/` (blob-less clone at the pinned commit) was deleted after the work.
