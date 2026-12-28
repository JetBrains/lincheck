# google/ExoPlayer — com.google.android.exoplayer:exoplayer-{common,core,datasource,decoder,database,extractor,container}:2.19.1 (AAR)

## Scope
ExoPlayer 2.19.1 is the last release of `com.google.android.exoplayer`.
The project is deprecated and the code lives on in androidx/media (media3).
Tested: the classes of the AARs (`lib/`), read from their sources jars (`sources/`), on JDK 17.
The five tested source files are byte-identical at the pinned commit `dd430f7` (`upstream/release-v2-dd430f7/`).

Chosen, in order of value:
- `util.RunnableFutureTask`: ExoPlayer's own `RunnableFuture`, a public class that every downloader runs its steps
  through (`ProgressiveDownloader.java:109`, `SegmentDownloader.java:341, 486`).
  It is built from two `ConditionVariable`s, a cancel lock and plain fields.
- `offline.ProgressiveDownloader` (with `upstream.cache.CacheWriter`): the cancel protocol that `DownloadManager`
  relies on to stop and remove downloads. It is two volatile fields on top of `RunnableFutureTask`.
- `source.SampleQueue` (with `SampleDataQueue` and `upstream.DefaultAllocator`): the hand-off of media samples
  from the loading thread to the playback thread, the main cross-thread structure of playback.
  The sample bytes travel through allocations written and linked with plain stores, outside the queue's monitor.

Left out (details in the inventory): everything driven by Android `Handler`/`Looper`/`HandlerThread`
(`ExoPlayerImplInternal`, `Loader`, `DownloadManager`, `ListenerSet`, the asynchronous `MediaCodec` adapter),
file-system and static state (`SimpleCache`), and classes whose every access is under one monitor
(`TimedValueQueue`, `CopyOnWriteMultiset`, `PriorityTaskManager`, `ConditionVariable` on its own, `DefaultAllocator`
on its own). The brief's hints were checked: `ConditionVariable` and `DefaultAllocator` are exercised inside the
tests above; `SimpleDecoder` was tested by smarttube on an r2.10.6 copy whose lock protocol is unchanged in 2.19.1;
`TimestampAdjuster` was rewritten since that copy and now waits with a timed `wait` (line 138), a known checker gap.
The DASH/HLS/SmoothStreaming modules (the `SegmentDownloader` subclasses) were not fetched.

## Inventory
Package prefix `com.google.android.exoplayer2.` omitted.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `util.RunnableFutureTask` | future | two `ConditionVariable`s (`started`, `finished`) + `synchronized (cancelLock)` + plain `canceled`/`workThread`/`result`/`exception` (lines 41-49, 87-143) | `tests/RunnableFutureTaskTest.kt`, `tests/FindingRunnableFutureTaskCancelTest.kt`, `tests/FindingRunnableFutureTaskIsCancelledTest.kt` |
| `offline.ProgressiveDownloader` | state machine | `volatile isCanceled` + `volatile downloadRunnable` + `RunnableFutureTask` (lines 54, 106-157) | `tests/FindingProgressiveDownloaderLostCancelTest.kt` |
| `upstream.cache.CacheWriter` | other (cancellable copy) | `volatile isCanceled` checked before every network call (lines 98, 118, 132, 176, 194, 237-238) | inside `tests/FindingProgressiveDownloaderLostCancelTest.kt` |
| `source.SampleQueue` + `SampleDataQueue` | queue | `synchronized` metadata (lines 693, 800); sample bytes in allocations written and linked with plain stores, read after the monitor | `tests/SampleQueueHandoffTest.kt` |
| `upstream.DefaultAllocator` | pool | `synchronized` methods + `notifyAll` (lines 88-141) | inside `tests/SampleQueueHandoffTest.kt` (allocations of 4 bytes, reused); no own test: one monitor |
| `util.ConditionVariable` | other (latch) | `synchronized` + `wait`/`notifyAll`, timed `block(t)` on a `Clock` (lines 63-141) | inside the `RunnableFutureTask` tests (`open`, `isOpen`, `block(0)`); no own test: one monitor, and the timed `block` is the timed `Object.wait` gap (gkd) |
| `offline.SegmentDownloader` | state machine | `synchronized (activeRunnables)` + `volatile isCanceled` + `RunnableFutureTask` (lines 102, 288-305, 359-433) | no: abstract, its subclasses are in the unfetched DASH/HLS/SS modules; the cancel check and the add run under the lock `cancel()` takes, the shape F2 lacks |
| `offline.DownloadManager` (+ `Task`) | scheduler | internal `HandlerThread` + `Handler` messages; task threads with `volatile isCanceled`/`internalHandler` (lines 1295-1296) | no: Android `Handler`/`Looper` |
| `offline.DownloadProgress` | counter | `volatile bytesDownloaded`/`percentDownloaded` (lines 32-35) | no: single-writer progress values |
| `upstream.cache.SimpleCache` | cache | `synchronized` methods + `wait()` in `startReadWrite` (line 344); static `synchronized` set of locked folders (lines 68-88, 818-823) | no: file system and static state |
| `upstream.CachedRegionTracker` | other (region index) | `synchronized` methods + cache listener (lines 60-111) | no: one monitor |
| `upstream.Loader` | scheduler | `ExecutorService` + `Handler` messages, `volatile released` (line 344) | no: Android `Handler`/`Looper` |
| `upstream.ParsingLoadable`, `source.chunk.ContainerMediaChunk`, `DataChunk`, `InitializationChunk`, `source.ProgressiveMediaPeriod.ExtractingLoadable` | other | `volatile loadCanceled` / `volatile result` | no: cancellation flags and single-value publication |
| `util.PriorityTaskManager` | lock (priority gate) | `synchronized (lock)` + `PriorityQueue` + `wait`/`notifyAll` (lines 65-120) | no: one monitor |
| `util.TimedValueQueue` | queue | every method `synchronized` ("This class is thread safe", lines 23, 55-102) | no: one monitor, no internal state escapes |
| `util.CopyOnWriteMultiset` | other (multiset) | `synchronized (lock)` writers build unmodifiable copies; readers take the copy under the same lock (lines 77-142) | no: one monitor; snapshots are immutable |
| `util.ListenerSet` | listeners | `CopyOnWriteArraySet` of holders + `ArrayDeque`s of events, confined to one `Looper` (line 39) | no: Android `Looper`/`Handler` |
| `util.NetworkTypeObserver` | listeners | static `synchronized` singleton, `synchronized (networkTypeLock)`, `CopyOnWriteArrayList<WeakReference>` (lines 71-136) | no: Android `BroadcastReceiver`/`Context` |
| `decoder.SimpleDecoder` | buffer | own decode thread, one lock + `wait`/`notify`, buffers filled outside the lock | no: tested by smarttube (`repos/smarttube/tests/SimpleDecoderTest.kt`) on an r2.10.6 copy; the lock protocol is unchanged in 2.19.1 (diff) |
| `util.TimestampAdjuster` | lazy init | all fields `@GuardedBy("this")`, `synchronized` methods, `ThreadLocal`, timed `wait` in `sharedInitializeOrWait` (lines 134-138) | no: one monitor; the timed `wait` is the gkd gap (rewritten since the copy smarttube tested) |
| `PlayerMessage` | future | `synchronized` + `wait`/`notifyAll`, timed `blockUntilDelivered` (lines 290-356) | no: one monitor; timed wait (gkd gap) |
| `ExoPlayerImplInternal` | state machine | playback `HandlerThread` + `Handler` messages, `synchronized` waits for blocking calls | no: Android `Handler`/`HandlerThread` |
| `PlaybackInfo` | other | `volatile` positions (lines 90-105) | no: single-value publication |
| `upstream.DefaultBandwidthMeter` | other (estimator) | `synchronized` methods, static `synchronized` singleton (lines 272-409) | no: one monitor; an estimate |
| `decoder.DecoderCounters` | counter | plain counters; `synchronized ensureUpdated()` as a barrier (line 123) | no: statistics (addendum B4) |
| `analytics.DefaultPlaybackSessionManager` | registry | `synchronized` methods (lines 96-234) | no: one monitor |
| `source.ConcatenatingMediaSource` | other (playlist) | `synchronized` methods + `Handler` messages to the playback thread ("Access to this class is thread-safe", line 51) | no: Android `Handler` |
| `trackselection.DefaultTrackSelector` | other | `synchronized (lock)` around immutable `Parameters` (lines 2310-2362) | no: one monitor, single-value publication |
| `mediacodec.AsynchronousMediaCodecCallback` | queue | `synchronized (lock)` around `ArrayDeque`s fed by `MediaCodec` callbacks (lines 56-155) | no: Android `MediaCodec`/`HandlerThread` |
| `mediacodec.AsynchronousMediaCodecBufferEnqueuer` | pool | static `ArrayDeque` pool under `synchronized`, `AtomicReference<RuntimeException>`, `ConditionVariable` (lines 60-87, 245-264) | no: Android `MediaCodec`/`Handler` |
| `extractor.DefaultExtractorsFactory` | lazy init | `synchronized` setters; static extension loader with `AtomicBoolean` + `synchronized` reflection (lines 55, 158-226) | no: reflective class loading, static state |
| `util.SntpClient` | lazy init | static state under `valueLock`/`loaderLock` (lines 99-305) | no: network and static state |
| `drm.DefaultDrmSession`, `DefaultDrmSessionManager` | state machine | `Handler` threads, `volatile mediaDrmHandler` (line 326) | no: Android `MediaDrm`/`Handler` |
| `video.PlaceholderSurface`, `video.spherical.SceneRenderer`, `TouchTracker` | other | `synchronized` + `wait` on a `HandlerThread`; `volatile` render settings | no: EGL/OpenGL threads |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails. Checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingRunnableFutureTaskCancelTest | com.google.android.exoplayer2.util.RunnableFutureTask | custom: `runTask` ‖ `cancel(false)`, `isCancelled`, `isDone`, `getNow` (= `get(0, ms)`); post `getNow` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| RunnableFutureTaskTest | com.google.android.exoplayer2.util.RunnableFutureTask | random, 2 threads × 3: `runTask` (one worker), `cancel(false)`, `isCancelled`; 1 after | not run | PASS (8 scenarios, 96 invocations, all exhausted) | FAIL (CoRR, = F3) | JMM-SPEC-ONLY (F3) |
| FindingRunnableFutureTaskIsCancelledTest | com.google.android.exoplayer2.util.RunnableFutureTask | custom: `isCancelled`, `isCancelled` ‖ `cancel(false)` | PASS (1122 invocations, exhausted) | PASS (3 invocations, exhausted) | FAIL | JMM-SPEC-ONLY (F3) |
| FindingProgressiveDownloaderLostCancelTest | com.google.android.exoplayer2.offline.ProgressiveDownloader (+ upstream.cache.CacheWriter) | litmus: `download(null)` ‖ `cancel()`, `interrupt()`, read the network-call count | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F2) |
| SampleQueueHandoffTest | com.google.android.exoplayer2.source.SampleQueue (+ SampleDataQueue, upstream.DefaultAllocator) | litmus: loading thread (format, 1 or 2 samples of 6 bytes in 4-byte allocations) ‖ consuming thread (3 or 4 reads, `discardToRead` after each) | not run | not run | PASS (exhausted: 10 and 60 executions) | NO-FINDING |
| ProbeTest | diagnostics of F2's `sc`/`jmm` timeouts (not a structure) | `sc` with budgets 1, 3, 10, timed | — | — | — | — |

Details:
- The `sc` pass of `FindingRunnableFutureTaskIsCancelledTest` has 3 executions, which is every execution there is:
  `cancel()`'s single write to `canceled` lands before, between or after the two plain reads.
  The `classic` run (1122 invocations, exhausted) confirms that no interleaving gives `true, false`.
- `SampleQueueHandoffTest.jmm` (`out/logs/SampleQueueHandoffTest.jmm.log`, 71 s): one sample, 10 executions, all
  correct (`FAN` ×2, `FNA`, `FNN`, `NFA` ×2, `NFN`, `NNF` ×2, `NNN`); two samples, 60 executions, all correct
  (15 distinct outcomes, every one a prefix of `FAB` with `N`s in between). No wrong format, no wrong time or byte,
  The two-sample program is sized so that an allocation the consumer frees can be handed to the loader again.
  The run passed `jmm`, so `hunt-run-class` did not run `sc` or `classic`.
- `ProbeTest.downloaderSc` (`out/logs/ProbeTest.downloaderSc.log`): `sc` budget 1: 19.0 s, 0 completed;
  budget 3: 9.2 s, 2 completed; budget 10: 48.6 s, 8 completed. About 5 s per execution (graphs of about 1070 events),
  so the `sc`/`jmm` budget of 30 executions in `FindingProgressiveDownloaderLostCancelTest` cannot finish in 120 s.
- Earlier versions: `out/logs/first-run/` holds the first downloader runs (classic FAIL, sc/jmm TIMEOUT with a
  budget of 300) and the first F1 runs (the same failure, before `isCancelled()` was added to the scenario).

## Findings
### F1. RunnableFutureTask: a successful cancel() of a running task leaves it cancelled but not done; isDone() returns false and get(0, ms) times out — BUG-SC
- Test: `tests/FindingRunnableFutureTaskCancelTest.kt`, logs: `out/logs/FindingRunnableFutureTaskCancelTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and observed results (identical under all three checkers):
  ```
  | runTask(): void     | cancel(): true      |
  |                     | isCancelled(): true |
  |                     | isDone(): false     |
  |                     | getNow(): timeout   |
  | getNow(): cancelled |                     |
  ```
- Explanation: `cancel()` sets `canceled = true` under `cancelLock` (`RunnableFutureTask.java:89-93`).
  When a work thread is recorded (`run()`, lines 122-127), it opens nothing and returns `true` (lines 95-104).
  `finished` is opened only in `run()`'s `finally` block after `doWork()` returns (lines 135-136).
  `isDone()` is `finished.isOpen()` (line 110) and `get(timeout)` waits on `finished` (lines 81-82).
  So between the cancel and the end of the work, the task is cancelled and not done.
  This is a plain interleaving; every access involved is under a monitor.
- Contract: `RunnableFutureTask implements RunnableFuture<R>` (line 39) and does not change the `Future` contract.
  `Future.isDone()` (JDK 17, Android): "Completion may be due to normal termination, an exception, or cancellation --
  in all of these cases, this method will return true." `Future.cancel()` (Java 8/11): "After this method returns,
  subsequent calls to isDone will always return true. Subsequent calls to isCancelled will always return true if
  this method returned true." The JDK's `FutureTask` is done the moment it is cancelled.
- Impact: ExoPlayer's own callers wait with `get()` and then `blockUntilFinished()` (`SegmentDownloader.java:386-399`),
  so inside ExoPlayer the gap only delays the `CancellationException`. External code that uses the public class as a
  `Future` (cancel, then `isDone()` or `get()`) sees a cancelled task that is not done, and `get()` blocks for as long
  as the work runs; with `cancel(false)` the work is not asked to stop.
- Hardware: not applicable (interleaving).
- Upstream: not found (issue-title search for `RunnableFutureTask` in google/ExoPlayer and androidx/media).
  The logic is unchanged in androidx/media main (`androidx.media3.common.util.RunnableFutureTask`, `@UnstableApi`;
  `upstream/media3-main/`, head 576ef19).
- Confidence: medium. The behaviour is certain; whether the maintainers treat `Future` conformance of an internal
  helper as a contract is the open question (the class is public and `@UnstableApi` in media3).

### F2. ProgressiveDownloader: a cancel() that lands while download() starts is lost, and the whole resource is downloaded — BUG-SC
- Test: `tests/FindingProgressiveDownloaderLostCancelTest.kt`, logs:
  `out/logs/FindingProgressiveDownloaderLostCancelTest.classic.log` (FAIL), `.sc.log`/`.jmm.log` (TIMEOUT).
  Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and observed result (`classic`, `Lincheck.runConcurrentTest(3000)`): the download thread calls
  `download(null)`; the canceling thread calls `cancel()`, interrupts the download thread and reads the network-call
  counter (0). Result `lost cancel: returned|4`: `download()` returned normally and all 4 network calls (open, read,
  read, end of input) started after `cancel()` had returned. The trace shows the switch right after
  `isCanceled ➜ false` and the creation of the task at `ProgressiveDownloader.java:106-109`.
- Explanation: `download()` reads the volatile `isCanceled` (line 106), then creates the task and publishes it in the
  volatile `downloadRunnable` (lines 108-109). `cancel()` sets `isCanceled` (line 152) and cancels the task it reads from
  `downloadRunnable` (lines 153-156). Between lines 106 and 108 it reads `null` and cancels nothing. The task's
  `cancelWork()` (lines 117-118) is the only way to stop the `CacheWriter`, which checks only its own flag
  (`CacheWriter.java:118, 132, 176, 194`). The interrupt `DownloadManager` sends next (`DownloadManager.java:1327-1329`)
  is cleared by `RunnableFutureTask.run()` (line 140), and nothing on the path checks it.
  A check-then-act race on two volatile fields, not a memory-model issue. `SegmentDownloader` avoids it by checking
  `isCanceled` and registering the task under the lock `cancel()` takes (`SegmentDownloader.java:298-305, 425-433`).
- Contract: `Downloader.java:59-60`: "If downloading is canceled whilst this method is executing, then it is expected
  that it will return reasonably quickly." `Downloader.java:75`: `cancel()` "Permanently cancels the downloading by
  this downloader."
- Impact: `DownloadManager` cancels a running download when it is stopped, re-queued, paused, loses its requirements
  (for example an unmetered network) or is removed (`DownloadManager.java:990-995, 1000-1006, 1032-1038, 1041-1045`),
  and waits for the canceled task to end before it starts the remove task (lines 1047-1048). A lost cancel keeps downloading the whole file over the network the user left,
  and delays the removal until it is done.
- Secondary observation (not a candidate): when `cancel()` runs before `download()`'s first loop check, the loop never
  runs and `download()` throws `NullPointerException` from `checkNotNull(downloadRunnable)` in its `finally` block
  (`ProgressiveDownloader.java:143`). `DownloadManager` ignores the error of a canceled task (line 1103), and the
  `Downloader` Javadoc says `download()` "cannot be called again after the download has been canceled" (line 57).
- Hardware: not applicable (interleaving).
- `sc`/`jmm`: TIMEOUT at about 5 s per execution (`ProbeTest`); per GUIDE-RUN3 §6, `Thread.interrupt()` in the
  operations also makes `classic` the only usable checker for this test.
- Upstream: not found (issue-title search for `ProgressiveDownloader cancel` in google/ExoPlayer and androidx/media).
  The logic is unchanged in androidx/media main (`androidx.media3.exoplayer.offline.ProgressiveDownloader`,
  `upstream/media3-main/`, head 576ef19).
- Confidence: high. A second `classic` run or a run with a larger resource would only repeat it; the race window is
  visible in the source.

### F3. RunnableFutureTask.isCancelled(): two reads in one thread return true, then false — JMM-SPEC-ONLY
- Tests: `tests/FindingRunnableFutureTaskIsCancelledTest.kt` (minimized from `tests/RunnableFutureTaskTest.kt`),
  logs: `out/logs/FindingRunnableFutureTaskIsCancelledTest.{classic,sc,jmm}.log`, `out/logs/RunnableFutureTaskTest.jmm.log`.
- Scenario and observed results (`jmm` only; `classic` and `sc` pass exhaustively):
  ```
  | isCancelled(): true  | cancel(): true |
  | isCancelled(): false |                |
  ```
- Explanation: `cancel()` writes the plain field `canceled` under `cancelLock` (`RunnableFutureTask.java:89-93`);
  `isCancelled()` reads it plainly without the lock (line 115). The relaxed model lets the second read take the
  initial value after the first took the new one: read-read incoherence (CoRR) on one plain field.
- Model check: `herd/IsCancelledCorr.java.litmus` under JAM21: Sometimes (plain accesses are not coherent in JAM21).
  `herd/IsCancelledCorr.litmus` (AArch64: `STR` + `STLR` ‖ `LDR`; `LDR`): Never. x86-TSO forbids it too.
  The pattern is allowed by the letter of the model and by no hardware HotSpot runs on.
- Contract: `Future.isCancelled()`: "Returns true if this task was cancelled before it completed normally"; a task
  does not become uncancelled. Violated only in the model.
- Upstream: not reported (not a practical bug).
- Confidence: high that it is spec-only.

## Tool gaps and limitations met
No tool gap: no run crashed, produced a false failure, a `VerifyError` or a failed retransformation.
Every pass reported above completed executions (counts given). Limitations:
- **Cost of `ProgressiveDownloader` under `sc`/`jmm`.** About 5 s per execution with about 1070 events per graph
  (`ProbeTest`). Both runs timed out, so F2 rests on `classic`. Each execution builds the `MediaItem`, a
  `CacheDataSource` and a `CacheWriter` with a 128 KiB buffer (`CacheWriter.java:55, 86`).
- **`java.nio` is not instrumented.** `SampleDataQueue` copies sample bytes out of the allocations with
  `ByteBuffer.put(byte[], …)` (`SampleDataQueue.java:416`, a `HeapByteBuffer`), so that copy is not modelled as a
  shared-memory read. The test checks the bytes the consumer receives, but a stale-byte race inside that copy would
  be invisible. The metadata hand-off under the monitor and the reuse of freed allocations are modelled.
- **Timed waits.** `ConditionVariable.block(t)`, `PlayerMessage.blockUntilDelivered(t)` and
  `TimestampAdjuster.sharedInitializeOrWait` use timed `Object.wait`, the gap reported by gkd. The tests only use
  `block(0)`, which returns `isOpen` without waiting (`ConditionVariable.java:102-105`).
- Every run prints `[WARN] Failed to get object field offset for field arg$N` for lambda captures, as in termux and
  smarttube. No visible effect.

## Notes
- Android classes: the AARs are compiled against the Android SDK. The base is the API stub jar
  `com.google.android:android:4.1.1.4`, whose method bodies throw `RuntimeException("Stub!")`.
  It was renamed `lib/zz-android-4.1.1.4.jar` so that `lib/local-src.jar` (built from `java-src/`) comes first on the
  sorted class path. Stubs in `java-src/`, each reached only as described:
  - `android.net.Uri`: a string holder (`parse`, `EMPTY`, `getScheme`, `equals`, `hashCode`, `toString`) for
    `MediaItem.fromUri` and `DataSpec`.
  - `android.text.TextUtils`: `isEmpty`, `equals`.
  - `android.util.Log`: no-op logging and `getStackTraceString`.
  - `android.media.MediaCodec.CryptoInfo`: fields and `set()`, built by every `DecoderInputBuffer` (DRM data, unused
    here); the stub jar's constructor throws.
  - `android.util.SparseArray` and `com.android.internal.util.ArrayUtils`: verbatim AOSP `android-4.1.1_r1` copies
    (URLs in `coordinates.txt`), needed by `SampleQueue`'s `SpannedData`; the 4.1.1.4 sources jar only has stubs.
  - Test doubles in `tests/ExoSupport.kt`: `AnswerTask` (a `RunnableFutureTask` returning 42), `EmptyCache` (a `Cache`
    that holds nothing and gives every read a hole span), `CountingUpstream` (a 2-byte `DataSource` counting `open`
    and `read` calls with an `AtomicInteger`), `UnusedCacheReadSource`.
- No library code was modified. The AARs were fetched with `curl` from Google Maven (`coordinates.txt` has the URLs
  and SHA-256 sums); the Java dependencies with `hunt-fetch` (`fetch-commands.txt`).
- Budget: 16 of 18 `hunt-*` calls (1 fetch, 2 `hunt-javac` for `java-src/`, 4 compiles, 9 runs); no jcstress run
  (no store-buffering candidate); JDK 17.
- smarttube's run tested vendored r2.10.6 copies of `SimpleDecoder` and `TimestampAdjuster` (NO-FINDING).
  The `SimpleDecoder` lock protocol is the same in 2.19.1; `TimestampAdjuster` was rewritten (see the inventory).
- None of the first runs' findings applies: ExoPlayer carries no copy of JCTools, Agrona, Disruptor or
  ConcurrentLinkedHashMap.
- `RunnableFutureTaskTest` leaves out `isDone()` and `get()`, because every random scenario with them would end on
  F1; it checks what remains (`cancel()` succeeds at most once, `isCancelled()` agrees) and found only F3.
