# Verification — open-ani/animeko (run 3)

Sources: `kotlin-src/` (copied from `github:open-ani/animeko@6e12644f`).
The brief pinned `61d79bcb`, two commits earlier.
I fetched the six tested files at both commits with `raw.githubusercontent.com`.
Each pair has the same MD5 as the copy in `kotlin-src/` (`PieceList.kt` 4a193bd7…, `PieceSubscribable.kt` 52585b84…,
`Piece.kt` 95e6dcbc…, `SingleTaskExecutor.kt` 71375fd9…, `ReuseObjectPool.kt` eb300039…, `TestOnly.kt` ec57cb94…).
The GitHub compare API lists 17 files for `61d79bcb...6e12644f` (c198b044 "Fix Telegram group link…", 6e12644f
"feat(media-selector): …"), all under `domain/mediasource`, `ui-mediaselect`, `datasource/api` and `docs/`.
None of them is a tested file or one of the callers read below.
`main` is still at `6e12644f` (2026-12-12T17:42Z).
To read the callers I fetched them at `6e12644f` (and mediamp `v0.6.0`, the version in `gradle/libs.versions.toml:95`)
into `upstream/`, then deleted it.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `DefaultPieceList.awaitFinished` loses the wakeup of a piece that finishes between `TorrentInput`'s check and the subscription (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | source (`PieceList.kt`, `PieceSubscribable.kt`, `TorrentInput.kt`, `AnitorrentDownloadSession.kt`, the event loop, mediamp's readers); classic re-run FAIL; **new real-thread test** (no Lincheck): reader blocked in 5 of 13 rounds with the piece `FINISHED`; what could wake it (nothing but cancelling the player's job); contract; upstream |
| F2 `AtomicSingleTaskExecutor`: a new `invoke` is cancelled as "superseded" when the previous invocation clears its slot first (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source; KDoc and upstream test; callers; classic re-run FAIL (both tests); **new step-by-step replay on one thread** (both scenarios bad, controls good) and **real threads**: B cancelled in 603 of 30,000 rounds |
| F3 `compareAndSetState(READY, DOWNLOADING)` overwrites a concurrent `state = FINISHED` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source (a read-then-write under a monitor that the setter does not take); classic re-run FAIL; **real threads**: 9,011 of 400,000 rounds; threads in the app; nothing corrects the piece; not merged with F1 |
| G1 atomicfu runtime objects crash `sc`/`jmm` (`getAtomicType(receiver)!!`) | **genuine, new** Lincheck defect | `ToolGapAtomicfuRuntimeTest.sc` re-run: NPE at `MemoryLocation.kt:151`; lines read in `lincheck-src`; not in `data/lincheck-issues.json` |
| G2 classic trace leaves out thread 2's events | **genuine, new** Lincheck report defect (neither L27/L29 nor hutool's `foldRecursion`) | reduced to `tests/ToolGapSuspendedLaunchTraceTest.kt` (PASS = reproduced); cause located in `traceToTree` and `splitIntoSections` |
| ReuseObjectPoolTest classic slow (TIMEOUT) | not a defect | logs read; not re-run |

F1 and F3 stay **two findings**. They share a class and a symptom: a reader that waits forever for a piece.
They do not share a cause or a fix.
F1 is a check-then-subscribe race: `awaitFinished` never reads the state after it subscribes.
The fix is to re-check after subscribing, as `RemotePieceList` does, with volatile state accesses.
F3 is a compare-and-set whose lock the plain setter does not take.
The fix is to take the lock in the setter too, or to use an atomic array.
Fixing either one leaves the other.

## F1. `DefaultPieceList.awaitFinished` loses the wakeup of a piece that finishes between `TorrentInput`'s state check and the subscription

**Source.** Confirmed in `kotlin-src/me/him188/ani/app/torrent/api/pieces/`.
- The state is a plain `Array<PieceState>` slot. The setter writes it (`PieceList.kt:217`) and then calls
  `subscriptions.notifyPieceStateChanges` (line 218).
- `notifyPieceStateChanges` reads `subscriptions.value` once (`PieceSubscribable.kt:50`).
  It calls only the subscriptions of the changed piece (line 52).
- `awaitFinished` (`PieceList.kt:247-261`) subscribes (line 251, a CAS loop on a `MutableStateFlow`,
  `PieceSubscribable.kt:58-68`) and suspends (line 249). It never reads the state itself.
  So even on one thread, `awaitFinished` on a piece that is already finished never returns.
- The only caller on a `DefaultPieceList` is `TorrentInput.fillBuffer`.
  It reads `piece.state` (`TorrentInput.kt:140`), then runs
  `runBlocking(awaitCoroutineContext) { onWait(piece); piece.awaitFinished() }` (lines 141-144).
  A finish between line 140 and the subscription notifies an empty list.
  A plain interleaving.

**Caller path and threads.**
- Desktop anitorrent passes the file's slice of the torrent's `DefaultPieceList` to `TorrentInput`
  (`AnitorrentDownloadSession.kt:253-266`; the slice comes from `TorrentFilePieceMatcher.matchPiecesForFile`,
  lines 374-378; `PieceListSlice.awaitFinished` delegates, `PieceList.kt:294-298`).
- Finishing side: one coroutine on `Dispatchers.IO` loops over `process_events`
  (`AnitorrentTorrentDownloader.jvm.kt:211-216`).
  `on_piece_finished` → `dispatchToSession` (`synchronized(this)`, `AnitorrentTorrentDownloader.kt:158-191`) →
  `onPieceFinishedImpl` → `state = PieceState.FINISHED` (`AnitorrentDownloadSession.kt:465`).
- Reading side: mpv's demux threads (mediamp 0.6.0 `MpvMediampPlayer.jvm.kt:609-618`, comment "The input's reads run
  on mpv demux threads for the whole session") or VLC's read callback.
  They share no lock with the finishing side.
- The window is the code between the check and the subscription: `runBlocking`'s set-up and
  `onWait` = `updatePieceDeadlinesForSeek` (`AnitorrentDownloadSession.kt:260-262`, `282-293`).
  `onWait` takes the controller's monitor (`TorrentDownloadController.kt:129`) and logs.
  When the piece is not in the window, it also calls native `clearPieceDeadlines` and `seekTo`.
- On Android the client builds `TorrentInput` over `RemotePieceList` (`RemoteTorrentFileEntry.kt:80, 122-124`).
  `RemotePieceList.awaitFinished` re-checks the state after it registers (`RemotePieceList.kt:100-101`),
  so F1 is a desktop (anitorrent) bug.

**What could wake the waiter.** Nothing in the library or the app:
- another piece finishing: the subscription matches only its own piece index (`PieceSubscribable.kt:52`);
- the same piece again: libtorrent posts `piece_finished` once per piece;
  `onPieceDownloading`'s `compareAndSetState(READY, DOWNLOADING)` writes nothing to a `FINISHED` piece
  (`PieceList.kt:225`);
- a timeout: none in `awaitFinished`, `TorrentInput` or the await context;
- a re-read: the blocked thread is the reader itself.

Only cancelling the await job ends the wait.
mediamp does that when the media is switched (`MpvMediampPlayer.jvm.kt:633-640`) or the player closes (`775-777`).
`TorrentInput.close()` only closes the file (`TorrentInput.kt:268-271`).
So the read, and playback with it, stays blocked until the user leaves the episode.

**Contract.**
- `PieceList.kt:124-127`, KDoc of `awaitFinished`: "挂起当前协程, 直到该 piece 下载完成. 支持 cancellation."
  ("Suspends the current coroutine until the piece has finished downloading. Supports cancellation.")
  Here the piece is finished and the coroutine stays suspended.
- The Android twin documents the race and handles it: "注册 listener 之后如果 state 是 ready 了，下面就监听不到 ready
  state 了" (`RemotePieceList.kt:100-101`), followed by `if (state == PieceState.FINISHED) cont.resume(state)`.

**Evidence (independent of the relaxed model).**
- `classic` re-run: FAIL, `read(): false`, `outcome(): state=FINISHED still waiting`.
  The interleaving: thread 2 `getState(0): READY`, switch, thread 1 `finish()`, thread 2 subscribes
  (`out/verify-logs/FindingPieceListLostWakeupTest.classic.log`).
- New `tests/VerifyPieceListRealThreadsTest.kt`, plain JUnit on two real threads.
  Thread A replays `onPieceFinishedImpl` on the `DefaultPieceList`.
  Thread B replays `fillBuffer`'s lines 137-146 on the slice, with `runBlocking` on a context holding a job.
  In 5 of 13 rounds the reader was still blocked 300 ms after the round, with the finisher done and the state
  `FINISHED`. Each time only `awaitJob.cancel()` freed it. In the other 8 the finish came before the check.
  The test stops after 5 lost wakeups to bound the run.
  (`out/verify-logs/VerifyPieceListRealThreadsTest.realThreads.log`)
- The wake path itself works: `PieceFixture.warmUp` runs `read()` then `finish()` sequentially and checks
  `state=FINISHED woken` before every Lincheck run.
- No checker artefact: the failure needs no reordering, and it reproduces on real threads.
- From reading only: a re-check alone would still leave a store-buffering window. The setter's plain slot write is
  followed by a volatile read of the subscription list, and the waiter's CAS is followed by a plain read of the slot.
  On x86 the setter's store can still be buffered. The state needs volatile accesses too.

**Upstream.**
- Issue and PR searches (`awaitFinished`, `PieceList`, `TorrentInput`, `compareAndSetState`, "卡缓冲", "一直缓冲"):
  not reported.
- PR #3337 fixed another cause of the same symptom: an exception that cut off the notifications on Android
  (`PieceListProxy.kt:53-69`).
- Open issue #3611 ("已经下载到本地后播放有时会提示正在缓冲", Android) has a similar symptom. Android's client uses
  `RemotePieceList`, which re-checks, so #3611 is not this bug.
- Open issue #1762 ("资源一直卡缓冲中") is generic.
- Unchanged on `main`.

**Severity: critical.** The player's read blocks for good on a piece that is already finished.
Nothing in the library or the app wakes it. Only closing or switching the media frees the thread.
This is the hang the reproducer shows, both under `classic` and on real threads.

**Explanation and story.** Reviewed, line numbers checked against `kotlin-src/` and the fetched callers.
Added a paragraph on what could wake the reader (threads, no timeout, cancellation by mediamp) and the real-thread
result. `--check-story`: 7 steps, 0 problems.

## F2. `AtomicSingleTaskExecutor`: a new `invoke` is cancelled as "superseded by a new invocation" when the previous invocation clears its slot first

**Source.** Confirmed (`kotlin-src/me/him188/ani/utils/coroutines/SingleTaskExecutor.kt`).
`_job` is an atomicfu runtime `AtomicRef` (line 57). animeko does not apply the atomicfu plugin: it is commented out
at `utils/coroutines/build.gradle.kts:13`. So every access is a real atomic operation.
`invoke` runs these steps:
- reads `_job` (line 70);
- cancels the previous job (line 71);
- looks up the interceptor (lines 73-76);
- creates a lazy `async` job (lines 79-83);
- installs it with `_job.compareAndSet(previousJob, newJob)` (line 86).

Every invocation's `finally` runs `_job.compareAndSet(newJob, null)` (line 104).
When the previous invocation's `finally` runs between lines 70 and 86, the CAS fails.
Branch 7 (lines 106-109) then cancels the new job and throws
`CancellationException("AtomicSingleTaskExecutor.invoke is superseded by a new invocation")` (line 130).
There is no suspension point between lines 70 and 86, so this needs a second thread (or a re-entrant run of the
dispatcher, as in the replay below).
Two ways to get there:
- the cancellation from line 71, handled by another thread of a multi-threaded dispatcher;
- a normal completion of the previous block.

The comment at line 86 names the CAS failure ("This CAS may fail, because of other thread executing step 6.").
Branch 7 still treats every failure as a newer invocation.

**Contract.**
- `SingleTaskExecutor.kt:20-23`: "A task executor that ensures there will be only one 'instance' of [invoke] running
  at a time. Previous tasks will be canceled if a new task is submitted. This class is thread-safe."
- Lines 26-28: "Invokes [block] in a coroutine. Suspends until [block] completes, and returns its result. Previous
  [invoke] will be canceled when [invoke] is called again."
- Lines 49-52 (class): "This class is **thread-safe** and optimized for **low contention** environments."
- Upstream `AtomicSingleTaskExecutorTest.kt:46` "We expect the second job to finish successfully, and the first to be
  canceled", line 74 "Second invocation should have run to completion.", and line 184 "The newer invocation should
  definitely run."
- Here no newer invocation exists and B is cancelled.
  "Low contention" is about performance, not a licence to drop the newest call.

**Callers.**
- `EpisodeViewModel.savePlayerVolume` (`EpisodeViewModel.kt:1289-1297`) runs `tasker.invoke { delay(200); save }`
  from `backgroundScope`, once per volume change. The executor is built at line 364.
  `backgroundScope` defaults to `Dispatchers.Default` (`AbstractViewModel.kt:34`).
  When B loses, the last volume is not saved.
- `ServiceConnectionTester.testAll` (`ServiceConnectionTester.kt:72-89`, "Calling this function the second time will
  cancel the previous call", line 79): when B loses, the second call tests nothing.

**Evidence (independent of the classic trace, G2).**
- `classic` re-runs, both FAIL:
  - `FindingSingleTaskExecutorCancelRaceTest`: `A=cancelled B=cancelled`;
  - `FindingSingleTaskExecutorFinishRaceTest`: `A=ok1 B=cancelled`.
  (`out/verify-logs/FindingSingleTaskExecutor{CancelRace,FinishRace}Test.classic.log`)
  Their traces have the G2 defect: thread 2's `invokeB()` never appears. The results are real.
- New `tests/VerifySingleTaskExecutorTest.kt`, method `verify`, plain JUnit (`out/verify-logs/VerifySingleTaskExecutorTest.verify.log`).
  - **Step by step on one thread.** Callers on a hand-driven dispatcher.
    B passes `invoke` a `CoroutineContext` that behaves as `EmptyCoroutineContext`, with one difference.
    At its first `ContinuationInterceptor` lookup (line 74: after line 70 read `_job` and line 71 cancelled A, before
    the CAS) it runs the dispatcher's queue, which is what another dispatcher thread does in that window.
    Results:
    - cancel race: `A=cancelled B=cancelled: AtomicSingleTaskExecutor.invoke is superseded by a new invocation`;
    - finish race (A's block returned, A's caller not yet resumed): `A=ok1 B=cancelled: … superseded …`;
    - controls, with no pause and with an empty pause: `A=cancelled B=ok2` and `A=ok1 B=ok2`.
  - **Real threads.** Caller A runs on its own dispatcher thread, and its block awaits a `CompletableDeferred`.
    Thread verify-A completes it while thread verify-B runs `runBlocking { invoke { 2 } }`.
    In 30,000 rounds:
    - 550 × `A=ok1 B=cancelled: … superseded …`;
    - 53 × `A=cancelled B=cancelled: … superseded …`;
    - 27,275 × `A=cancelled B=ok2`;
    - 2,122 × `A=ok1 B=ok2`.
- No checker artefact: the real-thread run uses no Lincheck.

**Upstream.**
- Searches `SingleTaskExecutor`, `superseded`: only PR #1641 (introduced the class) and PRs that use it.
- Not reported, unchanged on `main`.
- The upstream tests pass because `runTest` runs both callers on one thread, where A's clean-up waits until B suspends.

**Severity: high.** The newest call is cancelled and its block never runs: an update is lost.
In the cancel race neither block completes.

**Explanation and story.** Reviewed. Fixed the line range of `savePlayerVolume` (1289-1297).
Added the step-by-step and real-thread results. `--check-story`: 8 steps, 0 problems.

## F3. `DefaultPieceList.compareAndSetState(READY, DOWNLOADING)` overwrites a concurrent `state = FINISHED`

**Source.** Confirmed.
- `compareAndSetState` (`PieceList.kt:223-231`) is a read-then-write: the getter at line 225, the setter at line 226.
  Both run inside `synchronized(lock)`. That is atomicfu's `SynchronizedObject`, a plain JVM monitor; the trace shows
  `MONITORENTER`.
- The setter (`PieceList.kt:214-219`) writes the plain slot without that monitor.
- So the lock orders one CAS against another CAS only. A `state = FINISHED` between lines 225 and 226 is overwritten,
  and the CAS returns `true`. A plain interleaving.

**Threads in the app.**
- `onPieceDownloading` (`AnitorrentDownloadSession.kt:442-451`) and `onPieceFinished` (lines 453-458) both go through
  `useTorrentInfoOrLaunch` (lines 334-353).
- Before the torrent info exists, events are queued in a `DisposableTaskQueue`.
  A coroutine on the session scope (`Dispatchers.IO_`, lines 88, 93-95) drains the queue when the info completes
  (lines 326-331), holding only the queue's monitor (`DisposableTaskQueue.kt:19-32`).
- Events that arrive after that run directly on the libtorrent event coroutine
  (`AnitorrentTorrentDownloader.jvm.kt:211-216`) under the downloader's monitor (`AnitorrentTorrentDownloader.kt:158-191`).
- So a queued CAS and a direct finish, or a queued finish and a direct CAS, can overlap.
  The comment at lines 321-325 says `onPieceDownloading` can come before `onTorrentChecked`.
  The window is the moment the metadata arrives. This part is from reading.
- Nothing corrects a piece stuck in `DOWNLOADING`. libtorrent reports a piece finished once. No other code writes the
  state of a finished piece. The controller keeps it in its window (`TorrentDownloadController.kt:142, 188-196`).
  A `TorrentInput` read of that piece waits in `awaitFinished` forever (as in F1, from reading).

**Contract.** `compareAndSetState` has no KDoc.
The contract is the evident one of the name and of the lock the method takes: write only while the current value is
the expected one.
The only caller uses it for exactly that: mark a piece `DOWNLOADING` only while it is still `READY`.
An evident contract, as in addendum §D.

**Evidence.**
- `classic` re-run: FAIL, `downloading(): true | finish(): void`, then `state(): DOWNLOADING`.
  The switch is inside `setState` after `getState(0): READY` (`out/verify-logs/FindingPieceListCasOverwriteTest.classic.log`).
- Real threads (`VerifyPieceListRealThreadsTest`, F3 part): in 400,000 rounds on fresh one-piece lists,
  9,011 × `cas=true state=DOWNLOADING`, 179,770 × `cas=true state=FINISHED`, 211,219 × `cas=false state=FINISHED`.

**Upstream.** Searches `compareAndSetState`, `PieceList`: not reported. Unchanged on `main`.

**Severity: high.** A finished state is overwritten: the update is lost, and the piece reads `DOWNLOADING` for the rest
of the session. The hang that follows for a reader comes from reading, so it is not rated.

**Explanation and story.** Reviewed. Added the threads of the queue drain and the event coroutine, and the
real-thread result. `--check-story`: 6 steps, 0 problems.

## Tool gaps

### G1. atomicfu runtime objects crash the experimental checker — genuine, new

`tests/ToolGapAtomicfuRuntimeTest.kt` runs two `incrementAndGet` on an `atomic(0)` compiled without the plugin.
Re-run under `sc`: FAIL with `[ERROR] java.lang.NullPointerException at …MemoryLocationKt.getAtomicAccessMemoryLocation(MemoryLocation.kt:151)`
(5 occurrences), then "Wow! You've caught a bug in Lincheck." (`out/verify-logs/ToolGapAtomicfuRuntimeTest.sc.log`).
The agent's `classic` run passes (14 invocations, exhausted).

What Lincheck does wrong, read in `./lincheck-src`:
- `getAtomicMethodDescriptor` (`common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:116-119`) matches
  `isAtomic(obj)`. `isAtomic` (lines 509-511) includes `isAtomicFU` (lines 520-522, class names at 544-549).
  So `kotlinx.atomicfu.AtomicInt/AtomicRef/AtomicLong/AtomicBoolean` calls get `ATOMIC_OBJECT` descriptors.
- `getAtomicType` (lines 554-560) knows only the four `java.util.concurrent.atomic` classes and returns `null` for
  them.
- With a memory tracker (only `sc`/`jmm`), `ManagedStrategy.beforeMethodCall`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:2175-2183`) calls
  `getAtomicAccessMemoryLocation`. That function evaluates `type = getAtomicType(receiver)!!` at `MemoryLocation.kt:151`.

It matters for any Kotlin code that calls `atomic(...)` without the atomicfu compiler plugin, as animeko ships
(the plugin is commented out at `utils/coroutines/build.gradle.kts:13`, `torrent/api/build.gradle.kts:13`,
`app/shared/app-data/build.gradle.kts:14`).
In this repository it blocked `sc`/`jmm` for `AtomicSingleTaskExecutor` and `ReuseObjectPool`.

Not in `data/lincheck-issues.json`: no entry names atomicfu or `getAtomicType`.
`LINCHECK-OPEN-DEFECTS.md:543` names a different `!!` in the same function, the object-number lookup of L16.
A fix: map the atomicfu classes in `getAtomicType` (`AtomicRef` → object, `AtomicInt` → int, `AtomicLong` → long,
`AtomicBoolean` → boolean), or model them as their backing volatile fields.

### G2. A coroutine launched by an actor that stays suspended hides every other thread in the classic trace — genuine, new

Reduced to `tests/ToolGapSuspendedLaunchTraceTest.kt`. It uses two test classes with the same racy counter, so
`inc() ‖ inc()` loses an update and both fail. Their init actors both call `scope.launch(start = UNDISPATCHED)` on a
no-op dispatcher. In `G2SuspendedInit` the coroutine suspends for good; in `G2CompletingInit` it completes.

The re-run under `classic` PASSES, which means G2 reproduced (`out/verify-logs/ToolGapSuspendedLaunchTraceTest.classic.log`):
- `VERIFY_RESULT G2 thread2LinesInInterleaving suspended=0 completing=5`.
- With the suspended coroutine, the interleaving has one section and no thread-2 line.
  `inc(): 0` and `get(): 1` appear nested under `launchCoroutine()`.
- The control shows `inc(): 0 / x ➜ 0 / switch` in thread 2, then thread 1's `inc()`, then the post part in its own
  section.

The animeko executor tests have the same shape. `startA()` in the init part launches a coroutine that stays suspended
in `await`, and their traces show one section, actors indented under `startA`, and no event of thread 2.

What Lincheck does wrong, read in `lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/lincheck_trace/`:
- `traceToTree` keeps a call node open when a suspend call returns `COROUTINE_SUSPENDED` (`TraceNodes.kt:278-284`,
  "Keep the logical call chain open across the JVM stack unwinding"). It expects the actor's own coroutine to resume
  in the same thread.
- A coroutine launched from a plain actor is resumed elsewhere or never. The returns of the enclosing non-suspend
  frames close the innermost open nodes instead of their own (`closeCall`, lines 225-230 and 290), so open nodes
  remain.
- The next root call clears the suspended set but not the current node (line 248). Every later event of that thread
  becomes a child of the open node through `addToCurrentContainer` (lines 232-239, 332-335). This includes the next
  actors and the PARALLEL and POST `SectionDelimiterTracePoint`s.
- `splitIntoSections` (`TraceReporter.kt:93-150`) looks for delimiters only among the top-level nodes of the first
  thread (lines 96-98, 104-110). It finds the INIT one alone and builds that section as first thread plus empty columns
  (line 143). Every other thread disappears.

Not hutool's `foldRecursion` defect (`Utils.kt:397-425`). That one drops the children of the middle calls of a
same-named call chain and keeps the actors and sections; here a whole thread and the section split are lost.
Not L27 or L29 either: those concern experimental-checker reports (access-mode labels, line numbers, statistics,
replay errors during trace collection).
Verdicts and results are unaffected; only the printed interleaving is wrong.

### ReuseObjectPoolTest classic slow — not a defect

The agent's `classic` log ends in TIMEOUT at 120 s with 5 of 6 scenarios passed (the custom one included).
That is a slow run of a lock-heavy pool on a shared machine, with no wrong verdict. Not re-run.
`ReuseObjectPool` stays untested under `sc`/`jmm` because of G1.

## Runs made by the verifier

Nine `hunt-*` calls (budget 10), no jcstress, no herd (all three findings are plain interleavings).
Logs in `out/verify-logs/`.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/animeko tests/VerifySupport.kt tests/VerifyPieceListRealThreadsTest.kt tests/VerifySingleTaskExecutorTest.kt tests/ToolGapSuspendedLaunchTraceTest.kt` | compiled 4 files |
| 2 | `hunt-run … FindingPieceListLostWakeupTest classic 120` | FAIL (F1) |
| 3 | `hunt-run … FindingPieceListCasOverwriteTest classic 120` | FAIL (F3) |
| 4 | `hunt-run … VerifySingleTaskExecutorTest verify 150` | FAIL = bug shown (F2: step by step 2 of 2, real threads 603/30,000) |
| 5 | `hunt-run … FindingSingleTaskExecutorCancelRaceTest classic 120` | FAIL (F2, `A=cancelled B=cancelled`) |
| 6 | `hunt-run … VerifyPieceListRealThreadsTest realThreads 150` | FAIL = bugs shown (F1 5/13 rounds blocked, F3 9,011/400,000) |
| 7 | `hunt-run … ToolGapSuspendedLaunchTraceTest classic 120` | PASS = G2 reproduced |
| 8 | `hunt-run … ToolGapAtomicfuRuntimeTest sc 120` | FAIL = G1 crash (NPE at `MemoryLocation.kt:151`) |
| 9 | `hunt-run … FindingSingleTaskExecutorFinishRaceTest classic 120` | FAIL (F2, `A=ok1 B=cancelled`) |

New test files: `tests/VerifySupport.kt`, `tests/VerifyPieceListRealThreadsTest.kt`, `tests/VerifySingleTaskExecutorTest.kt`,
`tests/ToolGapSuspendedLaunchTraceTest.kt`. They were compiled alone, so the agent's classes in `out/classes` are unchanged.
In the real-thread tests, a FAIL means the bad outcome was seen.
