# Verification — google/ExoPlayer (`com.google.android.exoplayer:exoplayer-*:2.19.1`, AARs)

Checked on 2026-12-12 against the agent's `RESULT.md`, `findings.json`, the tests, `out/logs/`, `herd/`, `explanations/`,
`stories/`, the sources jars in `sources/` and the local stubs in `java-src/`.
2.19.1 is the last release of `com.google.android.exoplayer`; development continues in androidx/media (Media3).
Newest Media3 releases (GitHub releases API, GET): 1.11.1 (stable, 2026-09-11) and 1.12.0-rc01 (2026-11-25);
`main` is at 576ef19 (2026-12-12).
Budget: 7 `hunt-*` calls (1 compile of the new `tests/VerifyRealThreadsTest.kt`, 6 runs), no jcstress; herd7 re-runs are
free. My logs are in `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `RunnableFutureTask`: a successful `cancel()` of a running task leaves it cancelled but not done | **REAL-BUG** (BUG-SC, medium) | Source of `cancel`/`run`/`isDone`/`get` and `ConditionVariable`; Future Javadoc of JDK 8, 11, 17; Media3 copies; re-ran `classic` FAIL; new real-thread test FAIL (JDK `FutureTask` side by side) |
| F2 `ProgressiveDownloader`: a `cancel()` during the start of `download()` is lost | **REAL-BUG** (BUG-SC, critical) | Source of `download`/`cancel`, `CacheWriter`, `RunnableFutureTask`, `PriorityTaskManager`, `DownloadManager.Task` and its callers; re-ran `classic` FAIL; new real-thread test in four setups FAIL (whole resource downloaded; with a `PriorityTaskManager` a permanent hang) |
| F3 `isCancelled()` read twice returns `true` then `false` | **SPEC-ONLY** | `jmm` graph (re-run FAIL), `classic` re-run PASS (exhausted), herd7 re-run (JAM21 Sometimes, AArch64 Never) |
| Other structures (`SampleQueue` hand-off) | not re-checked | NO-FINDING, no candidate. |
| Tool gaps | none | The agent reported none; none of my runs showed a crash, a `VerifyError` or a failed batch retransformation. |

**Stubs.** The six classes in `java-src/` (`android.net.Uri`, `android.text.TextUtils`, `android.util.Log`,
`android.media.MediaCodec.CryptoInfo`, and the AOSP copies `android.util.SparseArray` and
`com.android.internal.util.ArrayUtils`) cannot create F1 or F2.
The two AOSP files are byte-identical to `android-4.1.1_r1` (`cmp` after a GET of the URLs in `coordinates.txt`).
None of the racing classes (`RunnableFutureTask`, `ConditionVariable`, `ProgressiveDownloader`, `CacheWriter`) refers
to a stub, and no stub synchronizes or holds shared state: `Uri` is an immutable string holder, `Log` discards,
`TextUtils` is two pure functions, `CryptoInfo` and `SparseArray` are used only by `SampleQueue` (NO-FINDING).
F1 touches no Android class at all: `get(0, ms)` is `ConditionVariable.block(0)`, which returns `isOpen` without reading
the clock (`ConditionVariable.java:103-105`). A `Stub!` exception on F2's path would end the task with an exception;
every real-thread run ended in one of the expected outcomes (`returned`, `CancellationException`,
`NullPointerException`, `InterruptedException`, `InterruptedIOException`, or a hang).

## F1. RunnableFutureTask: a successful cancel() of a running task leaves it cancelled but not done

**Source (confirmed).** `cancel()` runs under `cancelLock` (`RunnableFutureTask.java:89`): it returns `false` if
`canceled` or `finished.isOpen()` (`:90-92`), sets `canceled = true` (`:93`), calls `cancelWork()` (`:94`, empty by
default, `:163-165`), and opens `started` and `finished` only when no `workThread` is recorded (`:95-103`); with a
running task it at most interrupts the worker (`:97-99`) and returns `true` (`:104`).
`run()` records `workThread` under the lock (`:122-127`), opens `started` (`:128`), runs `doWork()` (`:130`) and opens
`finished` only in its `finally` block (`:135-136`).
`isDone()` is `finished.isOpen()` (`:110`); `get()` waits on `finished` (`:72`) and `get(t, unit)` throws
`TimeoutException` while it is closed (`:81-82`).
So from a successful `cancel()` until `doWork()` returns, the task is cancelled, not done, and `get()` blocks; then
`getResult()` throws `CancellationException` (`:172-173`).
The Lincheck trace matches: the cancel lands while the worker is inside `started.open()` (after `workThread` was set).

**Contract.** `RunnableFutureTask implements RunnableFuture<R>` (`:39`).
JDK 17 `Future.isDone()` (`Future.java:127-129`): "Completion may be due to normal termination, an exception, or
cancellation -- in all of these cases, this method will return true."
JDK 8 and 11 `Future.cancel()` (`Future.java:108-110` in jdk8u, `:100-102` in jdk11u): "After this method returns,
subsequent calls to isDone will always return true. Subsequent calls to isCancelled will always return true if this
method returned true."
The class Javadoc ("A RunnableFuture that supports additional uninterruptible operations to query whether execution
has started and finished", `:27-29`) adds `blockUntilStarted`/`blockUntilFinished` ("Blocks until the task has finished,
or has been canceled without having been started", `:62`) but does not qualify `isDone()` or `get()`.
Upstream's `RunnableFutureTaskTest` (google/ExoPlayer `release-v2`, GET) has no test of a cancel during `doWork()`.
In Media3 the class is public `androidx.media3.common.util.RunnableFutureTask` with `@UnstableApi`, whose Javadoc
only waives compatibility guarantees ("subject to incompatible changes, or even removal, in a future release").

**Evidence without the relaxed model.**
- `classic` re-run: FAIL (`out/verify-logs/FindingRunnableFutureTaskCancelTest.classic.log`), the same results as the
  agent's: `cancel(): true`, `isCancelled(): true`, `isDone(): false`, `getNow(): timeout`; post `getNow(): cancelled`.
- Real threads (`tests/VerifyRealThreadsTest.kt`, `f1RealThreads`, FAIL as intended,
  `out/verify-logs/VerifyRealThreadsTest.f1RealThreads.log`): with `doWork()` held in a latch,
  `cancel=true isCancelled=true isDone=false get(0,ms)=TimeoutException`, a blocking `get()` on another thread was still
  blocked 1 s later, and after `doWork()` returned it threw `CancellationException`.
  The JDK's `FutureTask` doing the same steps: `cancel=true isCancelled=true isDone=true get(0,ms)=CancellationException`.

**Effect and severity: medium.** `isDone()`, a status method, is wrong for as long as the work runs, and `get()` blocks
for that time instead of throwing at once. Inside ExoPlayer nothing observes it: `ProgressiveDownloader` and
`SegmentDownloader` (`:386-399`, "We don't want to return for as long as the runnable might still be doing work") wait
for the work anyway. External code that uses the public class as a `Future` sees it. The maintainers may consider a
`get()` that waits for the work intentional, but nothing documents it.

**Upstream.** Not found: issue and PR searches for `RunnableFutureTask` and `isDone cancel` in androidx/media and
google/ExoPlayer (GitHub search API, GET) return only unrelated reports (#2931 and google/ExoPlayer#10570 are about a
cached `PriorityTooLowException`). The method bodies are identical in Media3 `main` (576ef19), 1.11.1 and 1.12.0-rc01
(only nullness annotations differ).

## F2. ProgressiveDownloader: a cancel() during the start of download() is lost

**Source (confirmed).** `download()` reads the volatile `isCanceled` at the loop check
(`ProgressiveDownloader.java:106`), allocates the task (`:109-120`) and only then stores it in the volatile
`downloadRunnable` (`:108`); with a `PriorityTaskManager` it then waits in `proceed()` (`:121-123`), runs the task
through the executor (`:124`) and waits with `get()` (`:126`); its `finally` block calls
`checkNotNull(downloadRunnable).blockUntilFinished()` (`:143`) before `priorityTaskManager.remove` (`:144-146`).
`cancel()` sets `isCanceled` (`:152`), reads `downloadRunnable` (`:153`) and cancels it if non-null (`:154-156`).
A `cancel()` whose store comes after the read at `:106` and whose read comes before the store at `:108` cancels nothing,
and nobody ever cancels the task published afterwards. Only its `cancelWork()` (`:117-118`) would set the
`CacheWriter` flag, the only thing `CacheWriter.cache()` checks (`CacheWriter.java:118, 132, 176, 194, 237-241`).
`DownloadManager.Task.cancel()` calls `downloader.cancel()` once and then interrupts the task thread
(`DownloadManager.java:1326-1330`); it is called from the internal handler thread when a download is stopped, re-queued
or removed (`:990-1046`), and the task thread runs `download()` (`:1336-1361`).
The interrupt flag stays set during `doWork()`: `RunnableFutureTask.run()` clears it only after `doWork()` returns
(`RunnableFutureTask.java:135-141`). ExoPlayer's code on this path does not look at it.
`SegmentDownloader` has no such window: `cancel()` and `addActiveRunnable` both hold `activeRunnables`
(`SegmentDownloader.java:298-305, 425-433`).

**Contract.** `Downloader.java:59-60`: "If downloading is canceled whilst this method is executing, then it is expected
that it will return reasonably quickly." `Downloader.java:75`: `cancel()` "Permanently cancels the downloading by this
downloader. The caller should also interrupt the downloading thread immediately after calling this method." (the
caller in the tests does both).

**Evidence without the relaxed model.**
- `classic` re-run: FAIL (`out/verify-logs/FindingProgressiveDownloaderLostCancelTest.classic.log`):
  `lost cancel: returned|4`; the trace switches to the canceler right after `isCanceled ➜ false` and the allocation of
  `ProgressiveDownloader$1`, before `downloadRunnable = ProgressiveDownloader$1`.
- Real threads (`tests/VerifyRealThreadsTest.kt`, `f2RealThreads`, FAIL as intended,
  `out/verify-logs/VerifyRealThreadsTest.f2RealThreads.log`), 22-call resource (open, 20 one-byte reads, end of input),
  canceler shifted by a random spin; a run counts as a lost cancel when `downloadRunnable` was still `null` right after
  `cancel()` returned and a task was published later (exact: `download()` must have read `isCanceled == false` before
  `cancel()`'s store and published after `cancel()`'s read):

  | Setup | Runs | Lost cancels | Then |
  |---|---|---|---|
  | A default executor, source ignores interrupts | 10000 | 6783 | all 6783: `download()` returned, 22 calls after `cancel()` |
  | B default executor, source throws `InterruptedIOException` when interrupted (as Okio's `Timeout.throwIfReached()` does) | 10000 | 7660 | all 7660: stopped by the interrupt, `InterruptedIOException`, 0 calls after `cancel()` |
  | C executor running the task on its own thread (as `DownloadManager(..., Executor)`; the demo app passes `Executors.newFixedThreadPool(6)`), interrupt-aware source | 10000 | 6878 | 6875 `InterruptedException` and 3 `returned`, all with 22 calls after `cancel()` |
  | D default executor, `PriorityTaskManager` with `C.PRIORITY_PLAYBACK` registered | 2868 | 3 | all 3 hung in `ConditionVariable.blockUninterruptible` ← `RunnableFutureTask.blockUntilFinished` ← `ProgressiveDownloader.download:143`, still there 3 s later (then the run stopped by design) |

  The share of lost cancels reflects this harness's timing (each run starts fresh threads, as `DownloadManager` does
  for every task), not a frequency in apps; in D the window is much narrower.

**Effect and severity: critical.** The reproducer shows a permanent hang (setup D): `proceed()` throws
`InterruptedException` (`PriorityTaskManager.java:77-83`), and the `finally` block waits forever for a task that never
ran and was never cancelled; `blockUninterruptible()` swallows further interrupts (`ConditionVariable.java:125-138`).
The configuration is documented: `CacheDataSource.Factory.setUpstreamPriorityTaskManager` (`CacheDataSource.java:181-200`)
and `ExoPlayer.Builder.setPriorityTaskManager` ("The priority C#PRIORITY_PLAYBACK will be set while the player is
loading", `ExoPlayer.java:813`). From reading `DownloadManager` (not run): a hung task never posts `MSG_TASK_STOPPED`
(`:1367-1370`), so it stays in `activeTasks`, a removal never starts (`syncRemovingDownload` returns while the task
exists, `:1042-1049`), a resumed download is not restarted (`:1001-1006`) and the task keeps a parallel-download slot.
Without a `PriorityTaskManager` the effect is "high": with a source that ignores interrupts (A) or with any executor
thread (C, the demo app's setup) the whole resource is downloaded after the cancel; the data stays in the cache when the
download was stopped, and is downloaded in full and then deleted when it was removed (`DownloadManager.java:1047-1048`:
the remove task waits for the canceled task). With the default executor and an interrupt-aware source (B), the
interrupt stops the download.

**Secondary observation (not a candidate, as the agent says).** A `cancel()` before the check at `:106` skips the loop,
and `checkNotNull(downloadRunnable)` at `:143` throws `NullPointerException` (2646 runs in A); with a
`PriorityTaskManager` this also skips `remove(C.PRIORITY_DOWNLOAD)` (`:144-146`), leaving a stale registration of the
lowest priority. `DownloadManager` ignores the error of a canceled task (`:1103-1106`).

**Upstream.** Not found: searches for `ProgressiveDownloader`, `ProgressiveDownloader cancel`, `download not canceled`,
`cancel race downloader` in androidx/media and google/ExoPlayer issues and PRs (GET) return nothing related.
`download()`, `cancel()` and `remove()` are identical in Media3 `main` (576ef19), 1.11.1 and 1.12.0-rc01 (apart from a
static import of `checkNotNull`), and so is `RunnableFutureTask`.

## F3. RunnableFutureTask.isCancelled() read twice returns true, then false

**Source.** `cancel()` writes the plain `canceled` under `cancelLock` (`RunnableFutureTask.java:89-93`);
`isCancelled()` reads it plainly without the lock (`:115`).
**Evidence.** `jmm` re-run FAIL (`out/verify-logs/FindingRunnableFutureTaskIsCancelledTest.jmm.log`): the first read
takes `true` from the write at `:93` (`rf: T1:18`), the second takes the initial `false` (`rf: T0:3`), with `T0:3`
before `T1:18` in coherence order: read-read incoherence on one plain location.
`classic` re-run PASS (1122 invocations, exploration exhausted); the agent's `sc` PASS covers all 3 executions.
herd7 re-run: `herd/IsCancelledCorr.java.litmus` JAM21 Sometimes; `herd/IsCancelledCorr.litmus` (AArch64 `STR`, `STLR` ‖
`LDR`, `LDR`) Never. Both files model the accesses correctly; the lock acquire of the writer only adds ordering, and the
reader takes no lock.
Addendum B1.2: two plain reads of one location going backwards are allowed by JAM21 and by no hardware model →
**SPEC-ONLY**, not a bug.

## Runs made

| Run | Result | Log |
|---|---|---|
| `bin/hunt-compile repos/exoplayer repos/exoplayer/tests/VerifyRealThreadsTest.kt` | compiled | — |
| `VerifyRealThreadsTest f1RealThreads` | FAIL (1.7 s) | `out/verify-logs/VerifyRealThreadsTest.f1RealThreads.log` |
| `VerifyRealThreadsTest f2RealThreads` | FAIL (41.7 s) | `out/verify-logs/VerifyRealThreadsTest.f2RealThreads.log` |
| `FindingRunnableFutureTaskCancelTest classic` | FAIL (3.9 s) | `out/verify-logs/FindingRunnableFutureTaskCancelTest.classic.log` |
| `FindingProgressiveDownloaderLostCancelTest classic` | FAIL (14.0 s) | `out/verify-logs/FindingProgressiveDownloaderLostCancelTest.classic.log` |
| `FindingRunnableFutureTaskIsCancelledTest jmm` | FAIL (5.8 s) | `out/verify-logs/FindingRunnableFutureTaskIsCancelledTest.jmm.log` |
| `FindingRunnableFutureTaskIsCancelledTest classic` | PASS (6.9 s, exhausted) | `out/verify-logs/FindingRunnableFutureTaskIsCancelledTest.classic.log` |
| `bin/hunt-herd` on `herd/IsCancelledCorr.java.litmus`, `herd/IsCancelledCorr.litmus` | Sometimes / Never | — |

Edited: `explanations/F1.md` (the `cancel(false)` sentence: `cancelWork()` is still called; contract quotes with
lines; Media3 status), `explanations/F2.md` (the interrupt section: the flag stays set during the work, the four
setups, the hang; real-thread results), `stories/F2.json` (two step texts and the outcome). `stories/F1.json` checked,
unchanged; both pass `--check-story`.
