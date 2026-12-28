# open-ani/animeko — github:open-ani/animeko@6e12644f142bd3c5dd134b41cc74d48702727275 (DefaultPieceList, AtomicSingleTaskExecutor, ReuseObjectPool; kotlinx-collections-immutable-jvm 0.4.0 as a dependency)

JDK 17. The brief pinned 61d79bcbbb8049e25f381094782e94f35887d097;
the sources come from main's HEAD 6e12644 two commits later, which change only media-source filtering files
(none of the files tested). See `coordinates.txt`.
Budget: 11 of 18 hunt-* calls (fetch 1, javac 1, compile 2, run-class 6, run 1), 3 structures, no jcstress, no herd.

## Scope
animeko is a Kotlin Multiplatform anime client (Compose desktop/Android/iOS) with a torrent engine (anitorrent,
native libtorrent), a PikPak cloud downloader, an HLS proxy and many view models.
The survey grep of GUIDE-RUN3 §2 over the 2336 production `.kt`/`.java` files matched 164 files;
49 use `kotlinx.atomicfu`. Most hits are coroutine code (`Mutex`, `MutableStateFlow`, flows) in view models and
repositories, or state under a single monitor.

Chosen, because they are self-contained, documented as thread-safe or used across threads, and loadable without a
running app:
- `DefaultPieceList` (torrent/api): the per-piece state store that the desktop player waits on.
  Its state setter writes a plain array slot without a lock, `compareAndSetState` takes a lock, and `awaitFinished`
  subscribes through a CAS-updated `MutableStateFlow`. The torrent callback thread writes, the player's reader thread
  waits (`TorrentInput.fillBuffer`), so both its CAS and its wakeup were tested.
- `AtomicSingleTaskExecutor` (utils/coroutines): "thread-safe and optimized for low contention", used by view models
  on `Dispatchers.Default`.
- `ReuseObjectPool` (app-data): the reference-counted pool behind `HttpClientProvider`.

Left out (details in the inventory): everything that needs native libtorrent, the PikPak SDK, Ktor clients or
servers, Android services (`RemotePieceList` over AIDL), or a running coroutine pipeline (`MediaFetcher`, flows);
classes whose shared state sits under one monitor or one lock (`TorrentDownloadController`, `DisposableTaskQueue`,
`ExceptionCollector`, `SegmentCache`, `WebSourceCookieJar`, …); textbook volatile double-checked initialisation
(`SuspendLazyImpl`). `AbstractTorrentFileEntry`'s shared `priorityRequests` map looks racy by reading
(changed under different handles' locks or none) but needs the torrent session, mediamp and kotlinx-io; not tested.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| me.him188.ani.app.torrent.api.pieces.DefaultPieceList (with PieceListSlice and PieceListSubscriptions) | state machine | plain `Array<PieceState>` slots written by the state setter without a lock + compareAndSetState under synchronized(lock) (atomicfu SynchronizedObject) + subscriptions as a PersistentList in a MutableStateFlow updated by CAS + awaitFinished via suspendCancellableCoroutine (PieceList.kt:201-262, PieceSubscribable.kt:34-75) | `tests/FindingPieceListLostWakeupTest.kt`, `tests/FindingPieceListCasOverwriteTest.kt` |
| `me.him188.ani.utils.coroutines.AtomicSingleTaskExecutor` | scheduler | atomicfu `AtomicRef<Job?>` (runtime class, no compiler plugin) read, cancel, lazy async job, compareAndSet(previous, new); finally compareAndSet(own, null) (SingleTaskExecutor.kt:54-132) | `tests/FindingSingleTaskExecutorCancelRaceTest.kt`, `tests/FindingSingleTaskExecutorFinishRaceTest.kt` |
| `me.him188.ani.app.domain.foundation.ReuseObjectPool` | pool | atomicfu AtomicInt reference counter with CAS loops for borrow/release + @Volatile copy-on-write Map + ReentrantLock (atomicfu typealias) for creation and removal (ReuseObjectPool.kt:33-149) | `tests/ReuseObjectPoolTest.kt` |
| `me.him188.ani.app.torrent.io.TorrentInput` | buffer | check-then-await on a PieceList (piece.state, then runBlocking { onWait; awaitFinished }) before reading a RandomAccessFile (TorrentInput.kt:131-158) | no: needs a RandomAccessFile and runBlocking; its check-then-await (TorrentInput.kt:139-146) is replayed in tests/PieceListSupport.kt (F1) |
| `me.him188.ani.app.torrent.api.pieces.TorrentDownloadController` | scheduler | synchronized(this) (SynchronizedObject) over the download window lists and flags; reads piece states without a lock (TorrentDownloadController.kt:59-262) | no: all own state under one monitor |
| me.him188.ani.app.torrent.api.files.AbstractTorrentFileEntry (and AbstractTorrentFileHandle) | registry | plain LinkedHashMap priorityRequests shared by all handles of an entry; close() changes it under synchronized(handle), resume()/pause() without a lock; @Volatile closed (TorrentFileEntry.kt:161-293) | no: needs TorrentSession, mediamp SeekableInput, kotlinx-io paths and the logging module; by reading, two handles of one entry (playback and cache) can change the map at the same time under different locks or none (not tested) |
| `me.him188.ani.app.torrent.anitorrent.session.AnitorrentDownloadSession` | state machine | CompletableDeferred actualTorrentInfo + DisposableTaskQueue for events that come before it + synchronized(reloadFilesLock) + @Volatile closed with synchronized close (AnitorrentDownloadSession.kt:310-353, 420-470, 535-560) | no: native libtorrent handle; its piece-state calls are replayed in tests/PieceListSupport.kt, and the queue-drain path of F3 comes from reading |
| `me.him188.ani.app.torrent.anitorrent.AnitorrentTorrentDownloader` | registry | synchronized(this) dispatchToSession + @Volatile handleTaskBuffer + StateFlow of open sessions (AnitorrentTorrentDownloader.kt:150-191) | no: native libtorrent session |
| `me.him188.ani.app.torrent.anitorrent.DisposableTaskQueue` | queue | synchronized(this) over a list that is set to null when drained (DisposableTaskQueue.kt:6-32) | no: one monitor |
| `me.him188.ani.torrent.pikpak.PikPakSparseStore` | cache | synchronized(lock) over BooleanArray held + kotlinx Mutex around file I/O + MutableStateFlow heldBytes + @Volatile handle/closed + a persist loop coroutine (PikPakSparseStore.kt:69-282) | no: suspend API over files with a delay loop on a coroutine scope; the held set is under one monitor |
| `me.him188.ani.torrent.pikpak.PieceBitmap` | other | synchronized(lock) over the bit array and dirty flag; flush on Dispatchers.IO (PieceBitmap.kt:33-116) | no: one monitor; file I/O |
| me.him188.ani.torrent.pikpak.PikPakFileEntry (and its Stream) | state machine | kotlinx Mutex resolveMutex/keptWrites + @Volatile fields + synchronized(lock) input counting in Stream (PikPakFileEntry.kt:60-500) | no: PikPak SDK, network, coroutines |
| me.him188.ani.torrent.pikpak.CloudSeekableInput / StreamSeekableInput | buffer | synchronized(lock) + @Volatile closed/current/position + runBlockingInterruptible (CloudSeekableInput.kt:34-255) | no: PikPak SDK stream reader over the network |
| `me.him188.ani.torrent.pikpak.PikPakTorrentDownloader` | registry | kotlinx Mutex clientLock/sessionLock + synchronized(liveKeysLock) set (PikPakTorrentDownloader.kt:104-120) | no: PikPak cloud client |
| `me.him188.ani.app.torrent.api.files.RateAverager` | counter | @Volatile fields + atomicfu AtomicLongArray, driven by one coroutine's select loop (RateAverager.kt:25-136) | no: one coroutine by design (runPass in one loop) |
| `me.him188.ani.utils.coroutines.SuspendLazyImpl` | lazy init | @Volatile initialized/value + kotlinx Mutex double-checked initialisation (SuspendLazy.kt:33-61) | no: textbook double-checked initialisation on volatile fields |
| `me.him188.ani.utils.coroutines.ExceptionCollector` | other | synchronized(lock) over a hash set and a list + @Volatile last (ExceptionCollector.kt:28-131) | no: one monitor |
| `me.him188.ani.utils.coroutines.RestartableCoroutineScope` | scheduler | ReentrantLock around a @Volatile CoroutineScope (RestartableCoroutineScope.kt:27-84) | no: one lock |
| `me.him188.ani.app.domain.media.fetch.MediaFetcher.MediaSourceResultImpl` | state machine | MutableStateFlow state and restartCount with CAS + synchronized(this) restart + flatMapLatest/shareIn pipeline (MediaFetcher.kt:180-430) | no: a flow pipeline shared on a coroutine scope; needs the media-source fetch machinery |
| me.him188.ani.app.domain.media.hls.LocalHlsProxySession (PlatformHlsPlaybackPreparer.kt) | cache | four SynchronizedObject locks over HashMaps of Deferreds and prefetch state + @Volatile activePlaylist/prefetchStopRequested + atomicfu closed (PlatformHlsPlaybackPreparer.kt:243-320) | no: local HTTP proxy server and Ktor client |
| SegmentCache (private, PlatformHlsPlaybackPreparer.kt) | cache | synchronized(lock) LinkedHashMap of CompletableDeferred downloads with LRU eviction and pinning (PlatformHlsPlaybackPreparer.kt:1083-1170) | no: private class of a Ktor-dependent file; all state under one monitor; suspend API |
| `me.him188.ani.app.domain.foundation.HttpClientProvider` | registry | ReuseObjectPool of HttpClients + atomicfu proxyListeningStarted CAS (HttpClientProvider.kt:153-220) | no: Ktor clients; its pool is tested (tests/ReuseObjectPoolTest.kt) |
| me.him188.ani.app.domain.mediasource.web.captcha.WebSourceCookieJar (and its user-agent store) | cache | synchronized(lock) over cookie and user-agent maps (WebSourceCookieJar.kt:45-215) | no: one monitor per store |
| `me.him188.ani.app.domain.watchtogether.WatchTogetherManager` | state machine | atomicfu started/available flags + kotlinx Mutex operationMutex/reportMutex (WatchTogetherManager.kt:71-90) | no: network room sessions, coroutines |
| `me.him188.ani.app.domain.player.analytics.PlayFlowFetchObserver` | listeners | synchronized(lock) over a session set (PlayFlowFetchObserver.kt:54-92) | no: one monitor |
| KtorHttpDownloader (utils/http-downloader) and ParallelDownload (ui-settings) | scheduler | kotlinx Mutex stateMutex + kotlin.concurrent.atomics AtomicLong/AtomicInt chunk counters + coroutines (KtorHttpDownloader.kt:138-145, 908-940; ParallelDownload.kt:164-306) | no: HTTP downloads and ffmpeg |
| me.him188.ani.danmaku.api.TimeBasedDanmakuSession and the utils/coroutines flow operators (resetStale, debounceWithInitial, sampleWithInitial) | other | @Volatile fields written by one collector coroutine and read by another inside channelFlow (DanmakuCollection.kt:135-160, ResetOnEvery.kt:16-44) | no: flow operators; one volatile field each |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingPieceListLostWakeupTest` | `me.him188.ani.app.torrent.api.pieces.DefaultPieceList` | `finish()` ‖ `read()` (TorrentInput's check-then-await); post `outcome()` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| `FindingPieceListCasOverwriteTest` | `me.him188.ani.app.torrent.api.pieces.DefaultPieceList` | `downloading()` (CAS READY→DOWNLOADING) ‖ `finish()`; post `state()` | FAIL | FAIL | FAIL | BUG-SC (F3) |
| `FindingSingleTaskExecutorCancelRaceTest` | `me.him188.ani.utils.coroutines.AtomicSingleTaskExecutor` | init `startA()`; `drain()` ‖ `invokeB()`; post `outcome()` | FAIL | CRASH (G1: NPE, then hang) | CRASH (G1: 12 NPEs, then a bogus result `A=- B=-`) | BUG-SC (F2) |
| `FindingSingleTaskExecutorFinishRaceTest` | `me.him188.ani.utils.coroutines.AtomicSingleTaskExecutor` | init `startA()`; `finishA()` ‖ `invokeB()`; post `outcome()` | FAIL | CRASH (G1: NPE, then hang) | CRASH (G1: NPE, then hang) | BUG-SC (F2) |
| `ReuseObjectPoolTest` | `me.him188.ani.app.domain.foundation.ReuseObjectPool` | `borrowA`/`releaseA` ‖ `borrowB`/`releaseB` on one key, custom + random scenarios, `@Validate` | TIMEOUT (5 of 6 scenarios passed, custom included) | CRASH (G1, "bug in Lincheck") | CRASH (G1, "bug in Lincheck") | NO-FINDING |
| `ToolGapAtomicfuRuntimeTest` | `AtomicfuCounter` (test class over `kotlinx.atomicfu.AtomicInt`) | `inc()` ‖ `inc()`; post `get()` | PASS (14 invocations, exhausted) | CRASH | CRASH | TOOL-GAP (G1) |

The scripts print `status=FAIL` for the CRASH cells; the logs show the NPE at `MemoryLocation.kt:151` before the report,
so none of them is evidence about the library.

## Findings
### F1. `DefaultPieceList.awaitFinished` loses the wakeup of a piece that finishes between `TorrentInput`'s state check and the subscription; the player waits forever for a finished piece — BUG-SC
- Test: `tests/FindingPieceListLostWakeupTest.kt` (with `tests/PieceListSupport.kt`),
  logs: `out/logs/FindingPieceListLostWakeupTest.{classic,sc,jmm}.log` (all FAIL).
- Scenario and observed results (jmm; classic and sc report the same):

  | Thread 1 | Thread 2 |
  |---|---|
  | `finish(): void` | `read(): false` |
  | `outcome(): state=FINISHED still waiting` | |

  classic's interleaving: thread 2 reads `getState(0): READY`, switch, thread 1 runs `finish()`, thread 2 subscribes
  and suspends; nobody resumes it.
- Explanation: `TorrentInput.fillBuffer` reads `piece.state` (`TorrentInput.kt:140`; getter `PieceList.kt:215`, a
  plain array read) and only then calls `onWait(piece)` and `awaitFinished` (`TorrentInput.kt:142-143`).
  `awaitFinished` (`PieceList.kt:247-261`) adds a subscription (`PieceSubscribable.kt:58-68`, CAS on a
  `MutableStateFlow`) and suspends without re-reading the state.
  The libtorrent thread's `state = FINISHED` (`AnitorrentDownloadSession.kt:465`) writes the slot (`PieceList.kt:217`)
  and calls `notifyPieceStateChanges` (line 218), which reads the subscription list (`PieceSubscribable.kt:50`) while it
  is still empty. A finished piece never changes state again, so the reader stays blocked in `runBlocking`.
  A plain interleaving, so SC allows it. (Even with a re-check, the plain slot write against the volatile subscription
  read would be a store-buffering shape; from reading only.)
- Contract: `PieceList.kt:124-128`, KDoc of `awaitFinished`: "挂起当前协程, 直到该 piece 下载完成. 支持 cancellation."
  ("Suspends the current coroutine until the piece has finished downloading.")
  The Android sibling `RemotePieceList.awaitFinished` re-checks after registering, with the comment
  "注册 listener 之后如果 state 是 ready 了，下面就监听不到 ready state 了"
  (`app/shared/app-data/src/androidMain/kotlin/domain/torrent/client/RemotePieceList.kt:100-101`).
  `PieceListProxy.kt:62-66` describes the same symptom for another cause ("awaitFinished 永远等不到", UI stuck at DecodingData).
- Hardware: not run; the failure needs no reordering.
- Upstream: not found (issue and PR searches `awaitFinished`, `PieceList`, `lost wakeup`). PR #3337 fixed another cause of
  the same symptom on Android; open issue #3611 ("已经下载到本地后播放有时会提示正在缓冲", stuck until re-entering)
  has a matching symptom but is not linked. Unchanged on main at 6e12644.
- Confidence: high for the race (all three checkers, unmodified class, the production check of `TorrentInput` replayed
  line for line); medium-high for impact (desktop anitorrent playback slices `DefaultPieceList` for every file,
  `AnitorrentDownloadSession.kt:360-365`; `onWait` widens the window; nothing recovers the reader).
  A run of the real `TorrentInput` against a piece finished from another thread would raise it.

### F2. `AtomicSingleTaskExecutor`: a new `invoke` is cancelled as "superseded by a new invocation" when the previous invocation clears its slot first; in the cancellation race neither block completes — BUG-SC
- Test: `tests/FindingSingleTaskExecutorCancelRaceTest.kt` and `tests/FindingSingleTaskExecutorFinishRaceTest.kt`
  (with `tests/SingleTaskExecutorSupport.kt`: a manual dispatcher stands for the callers' multi-threaded dispatcher),
  logs: `out/logs/FindingSingleTaskExecutorCancelRaceTest.classic.log`, `out/logs/FindingSingleTaskExecutorFinishRaceTest.classic.log`.
- Scenario and observed results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | `startA(): void` | |
  | `drain(): void` | `invokeB(): void` |
  | `outcome(): A=cancelled B=cancelled` | |

  | Thread 1 | Thread 2 |
  |---|---|
  | `startA(): void` | |
  | `finishA(): void` | `invokeB(): void` |
  | `outcome(): A=ok1 B=cancelled` | |

  Every sequential order gives `B=ok2`.
- Explanation: `invoke` reads `_job` (`SingleTaskExecutor.kt:70`), cancels the previous job (line 71), creates its lazy
  job (lines 79-83) and installs it with `_job.compareAndSet(previousJob, newJob)` (line 86); every invocation's
  `finally` runs `_job.compareAndSet(ownJob, null)` (line 104).
  When the previous invocation's `finally` runs between lines 70 and 86 (after the cancellation from line 71 is
  processed on another thread, or after a normal completion), the CAS at line 86 fails and branch 7 (lines 106-109)
  cancels the new job and throws "AtomicSingleTaskExecutor.invoke is superseded by a new invocation" (line 130),
  though no newer invocation exists. The comment at line 86 expects this CAS failure, but branch 7 treats it as a newer
  invocation. `_job` is an atomicfu `AtomicRef` (all accesses atomic); a plain interleaving.
- Contract: `SingleTaskExecutor.kt:19-23` "A task executor that ensures there will be only one 'instance' of [invoke]
  running at a time. Previous tasks will be canceled if a new task is submitted. This class is thread-safe.";
  lines 26-28 "Invokes [block] in a coroutine. Suspends until [block] completes, and returns its result. Previous
  [invoke] will be canceled when [invoke] is called again."; upstream test
  `utils/coroutines/src/commonTest/kotlin/AtomicSingleTaskExecutorTest.kt:44-46` "We expect the second job to finish
  successfully, and the first to be canceled." and line 74 "Second invocation should have run to completion."
- Hardware: not run; no reordering involved.
- Upstream: not found (searches `SingleTaskExecutor`; PR #1641 introduced the class). Unchanged on main at 6e12644.
- Confidence: high for the race (two paths, unmodified class; nothing but the failed CAS at line 86 cancels B in these
  tests); medium for impact: it needs callers on a multi-threaded dispatcher, which the view models' `backgroundScope`
  is (`Dispatchers.Default`); `EpisodeViewModel.savePlayerVolume` (`EpisodeViewModel.kt:1289-1296`) then drops the last
  volume change, and `ServiceConnectionTester` (line 82) the latest test. sc/jmm cannot check it (G1), and classic's
  trace omits thread 2's events (G2).

### F3. `DefaultPieceList.compareAndSetState(READY, DOWNLOADING)` overwrites a concurrent `state = FINISHED`; a finished piece goes back to DOWNLOADING — BUG-SC
- Test: `tests/FindingPieceListCasOverwriteTest.kt`, logs: `out/logs/FindingPieceListCasOverwriteTest.{classic,sc,jmm}.log` (all FAIL).
- Scenario and observed results (jmm; classic and sc the same):

  | Thread 1 | Thread 2 |
  |---|---|
  | `downloading(): true` | `finish(): void` |
  | `state(): DOWNLOADING` | |

  classic's interleaving: inside `compareAndSetState`, after `MONITORENTER` and `getState(0): READY`, the switch comes in
  `setState(0, DOWNLOADING)`; thread 2's `finish()` runs; thread 1 writes `Array<PieceState>#1[0] = DOWNLOADING`.
- Explanation: `compareAndSetState` holds `synchronized(lock)` while it compares (`PieceList.kt:225`) and writes
  (line 226), but the `state` setter writes the plain array slot without that lock (lines 214-219), so a
  `state = FINISHED` (`AnitorrentDownloadSession.kt:465`) between lines 225 and 226 is overwritten and the CAS returns
  `true`. In the app, `onPieceDownloading`'s CAS (`AnitorrentDownloadSession.kt:445-448`) can run in the session's
  task-queue drain (lines 326-331, holding only the queue's lock) while `onPieceFinished` runs directly under the
  downloader's lock (`AnitorrentTorrentDownloader.kt:158-191`); that part is from reading.
- Contract: none documented; `compareAndSetState` has no KDoc, and the contract is the evident one of a compare-and-set.
  A piece reverted to DOWNLOADING is never reported FINISHED again, so a reader that checks `state != FINISHED` waits in
  `awaitFinished` forever (as in F1).
- Hardware: not run; no reordering involved.
- Upstream: not found (searches `compareAndSetState`, `PieceList`). Unchanged on main at 6e12644.
- Confidence: medium: high that the race exists in the unmodified class, medium that it breaks a contract (evident
  from the name only), low-medium for impact (the production window is the moment the torrent metadata arrives, when
  queued events drain while new ones run directly).

## Tool gaps and limitations met
- **G1 (new): atomicfu runtime objects crash `sc`/`jmm`.** Without the atomicfu compiler plugin (animeko's own
  configuration), `atomic(...)` creates `kotlinx.atomicfu.AtomicRef`/`AtomicInt` objects.
  `isAtomicFU` classifies their calls as atomic-object accesses
  (`lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:509-549`), but `getAtomicType` knows only
  `java.util.concurrent.atomic` classes (lines 554-560), so `getAtomicType(receiver)!!` throws a
  `NullPointerException` at `strategy/managed/MemoryLocation.kt:151`.
  `sc` and `jmm` then report "You've caught a bug in Lincheck", a hang, or impossible results (`A=- B=-`);
  `classic` passes. Reproducer: `tests/ToolGapAtomicfuRuntimeTest.kt` (two `incrementAndGet` on an `atomic(0)`).
  Not in `LINCHECK-OPEN-DEFECTS.md`, which lists only the objID `!!` at `MemoryLocation.kt:88`.
  It blocked `sc`/`jmm` for `AtomicSingleTaskExecutor` and `ReuseObjectPool`.
- **G2: classic trace without thread 2.** In both executor reports, the interleaving and the detailed trace show no
  event of thread 2 (`invokeB`), although the result (B cancelled) and thread 1's events require them.
  The results are evidence (classic runs the real code); the trace is not. Not reduced.
- **ReuseObjectPoolTest classic is slow**: about 15-20 s per 1000-invocation scenario on the shared machine; TIMEOUT
  at 120 s twice (7 of 9, then 5 of 6 scenarios passed, the custom scenario both times; no failure).
- `[WARN] Failed to get object field offset for field arg$1` (hidden-class lambdas) appears in several logs; harmless.

## Notes
- Library code is unmodified (copied from the clone, checked with `cmp`); no stubs. kotlinx-coroutines 1.7.3 and
  atomicfu 0.27.0 come from the Lincheck classpath, older than animeko's 1.11.0 and 0.33.0; the code paths used
  (`async(start = LAZY)`, `Job.cancel`, `suspendCancellableCoroutine`, `AtomicRef`/`AtomicInt`) exist in both.
- The atomicfu compiler plugin is commented out in the three modules' `build.gradle.kts`, so production too runs the
  runtime `AtomicRef`/`AtomicInt` classes; G1 is not an artefact of this setup.
- Tests compiled with `HUNT_KOTLINC_ARGS=-Xfriend-paths=lib/local-src.jar` because `ReuseObjectPool` is `internal`.
- Test comments were corrected after the runs (wrong line numbers); line counts are unchanged, so the line numbers in
  the logs still match the test files.
- `ReuseObjectPoolTest` was rewritten once (fewer random scenarios); the first version and its logs are in
  `out/logs/first-version/`. `out/logs/ReuseObjectPoolTest.{sc,jmm}.log` are from that first version (both G1 crashes);
  the classic log is from the second.
- The executor tests run their coroutines on a test-owned manual dispatcher drained by an operation, so coroutine
  handoff is deterministic; under `sc`/`jmm` the coroutine-handoff pitfall of GUIDE-RUN3 §6 might also apply, but G1
  crashes first.
- No herd or jcstress: all three findings are plain interleavings.
- `upstream/` (sparse clone) and the downloaded upstream test were deleted after the work.
