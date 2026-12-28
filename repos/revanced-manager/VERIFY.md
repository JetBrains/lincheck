# Verification — ReVanced/revanced-manager @2a88257b71d35c9f141907ffea67c87e51bbb0db (run 3)

Verifier's re-check of the testing agent's candidate and its tool gap.
`kotlin-src/app/revanced/manager/data/redux/Redux.kt` and `kotlin-src/app/revanced/manager/util/Constants.kt` are
byte-identical to the raw files of the pinned commit (GET, `diff` empty; SHA-256 of `Redux.kt` `82fc4251…`, the same on
`main`, `dev` and the latest release `v2.6.0`). The pinned commit is still the head of `main`
(`repos/ReVanced/revanced-manager/commits/main` returns `2a88257b`).
JDK 17. 5 `hunt-*` calls (1 compile, 4 `hunt-run`), no jcstress, no herd (no relaxed-memory candidate).
New logs are in `out/verify-logs/`; the agent's logs are untouched. One new test: `tests/VerifyStoreBlockedPoolTest.kt`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `Store.dispatch()` returns, but the action never runs: the 200 ms `withTimeoutOrNull` fires after `receive()` took the action (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source of `Redux.kt` and of the kotlinx.coroutines 1.10.2 paths (send hand-over, timeout, `DispatchedTask.run`); `classic` re-run (FAIL, same trace); the test's dispatcher against `Dispatchers.Default` + `DefaultExecutor`; new deterministic run on the real dispatchers, no Lincheck (10/10 lost, fixed copy 0/10); agent's timed real-dispatcher run re-run (6/40 lost, fixed copy 0/40); fixed copy under `classic` (PASS); kotlinx documentation and issues; the coroutines version the app resolves; upstream |
| TG1 replay divergence of `sc`/`jmm` on coroutines run through the test's dispatcher (TOOL-GAP) | **Genuine Lincheck defect, L19** (mechanism of L15); not distinct, no new reproducer | first replay error read in the logs: `CombinedContext.get` ← `DispatchedTask.run` ← `ManualDispatcher.runTasks` in the initial part, on the thread that launched the coroutine; that same-thread shape is magisk's G2 (`runBlocking` in the initial part), already reduced there |

## F1. `Store.dispatch()` returns, but the action never runs when the runner's 200 ms idle timeout fires after `receive()` has taken it

**Source** (`kotlin-src/app/revanced/manager/data/redux/Redux.kt`, identical to upstream).
`dispatch` (lines 27–36) sends the action under the `Mutex` (line 29) and returns at line 31 when a runner is running.
The runner (lines 39–64) waits with `withTimeoutOrNull(200L) { queueChannel.receive() }` (line 41); on `null` it takes
the mutex and stops when `queueChannel.isEmpty` (lines 44–47), the comment on line 45 saying
"New actions may be dispatched during the timeout."
kotlinx.coroutines 1.10.2 (`sources/kotlinx-coroutines-1.10.2/`):
- `send` meets the suspended receiver: `state is Waiter` → `cleanElement` → `tryResumeReceiver(element)` → `DONE_RCV`
  (`BufferedChannel.kt:472-482`); for `receive()` the resume carries `onUndeliveredElement?.bindCancellationFun()`,
  i.e. `null` for the Store's channel (line 666); `tryResume0` → `completeResume` dispatches the continuation
  (lines 2951–2960).
- The timer: `withTimeoutOrNull` registers `context.delay.invokeOnTimeout(...)` (`Timeout.kt:146`);
  `CoroutineContext.delay` is the interceptor if it is a `Delay`, else `DefaultDelay` (`Delay.kt:149`), which is
  `DefaultExecutor` unless `kotlinx.coroutines.main.delay` is set (`DefaultExecutor.kt:7,10-14`).
  `Dispatchers.Default` is `DefaultScheduler` (`Dispatchers.kt:16`), a `SchedulerCoroutineDispatcher :
  ExecutorCoroutineDispatcher()` (`scheduling/Dispatcher.kt:9,98-103`), not a `Delay`. At the deadline
  `TimeoutCoroutine.run` cancels the timeout job on the `DefaultExecutor` thread (`Timeout.kt:156-158`).
- The worker: `DispatchedTask.run` takes the state, finds `context[Job]` inactive, calls
  `cancelCompletedResult(state, cause)` and resumes with the exception (`DispatchedTask.kt:84,91-95`); no callback, so
  the element is dropped. `withTimeoutOrNull` returns `null` for its own `TimeoutCancellationException`
  (`Timeout.kt:107-111`); the runner finds the channel empty and returns (`Redux.kt:43-47`).

The agent's explanation is correct; the only line correction is the runner snippet of `explanations/F1.md`
(lines 40–50, not 39–49) and `DefaultExecutor.kt` lines 10–14 (not 10–21). The same `DispatchedTask.run` code is in the
newest kotlinx.coroutines, 1.11.0 (`DispatchedTask.kt:92-95`, GET).

**The test's dispatcher.** `ManualDispatcher` (`tests/StoreSupport.kt:34-76`) queues dispatched tasks (`runTasks` = a
`Dispatchers.Default` worker) and implements `Delay.invokeOnTimeout` (`fireTimers` = `DefaultExecutor` reaching the
deadline; a disposed timer is skipped). It is no more permissive than the real pair: (1) `isDispatchNeeded` is the
default `true`, as for `Dispatchers.Default`, so the resumed `receive()` takes the same `dispatcher.dispatch` path;
(2) the real timer runs on its own thread and is not blocked by busy workers, so it can fire between the hand-over and
the worker's `job.isActive` check; (3) the only freedom the test adds is the time: the failing order needs the
hand-over before the 200 ms deadline and the pickup after it, which is possible whenever a worker is late by more than
the remaining time. To settle it without Lincheck I wrote `tests/VerifyStoreBlockedPoolTest.kt`: the real
`Store` on `CoroutineScope(Dispatchers.Default)`, every one of the 8 Default CPU workers blocked on a latch,
`dispatch("b")` about 20–40 ms into the runner's wait, the latch released at 300 ms, then `dispatch("c")`.
Result (`out/verify-logs/VerifyStoreBlockedPoolTest.realThreads.log`): `Store` ends `after b=a after c=ac` in
**10 of 10** rounds ("b" lost for good, the store works again); `FixedStore` ends `ab` / `abc` in 10 of 10.

**Contract.** The Store is the app's own code without KDoc, so the contract is evident, not stated:
`Redux.kt:16` "This file implements React Redux-like state management." (a dispatched action is reduced into the
state), and `Redux.kt:45-46` "// New actions may be dispatched during the timeout." followed by
`isRunningActions = !queueChannel.isEmpty`: the runner is written to keep running for an action that arrives during
the timeout. `dispatch` returns normally and the callers (`SourceManager.kt:94-104, 133-286`) never check whether an
action ran. What drops the action is documented kotlinx.coroutines behaviour, so the defect is the app's misuse:
- `Channel.kt:436-438` (`receive`): "There is a **prompt cancellation guarantee**: even if [receive] managed to
  retrieve the element from the channel, but was cancelled while suspended, [CancellationException] will be thrown,
  and, if the channel has an `onUndeliveredElement` callback installed, the retrieved element will be passed to it."
- `Channel.kt:1178-1181` ("Undelivered elements"): "As a result of the prompt cancellation guarantee, when a closeable
  resource … is transferred via a channel, it can be successfully extracted from the channel, but still be lost if the
  receiving operation is cancelled in parallel."
- `Timeout.kt:86-88` (`withTimeoutOrNull`): "The timeout event is asynchronous with respect to the code running in the
  block and may happen at any time, even right before the return from inside the timeout [block]."; the guide section
  it links to, "Asynchronous timeout and resources" (`docs/topics/cancellation-and-timeouts.md:378-386` at tag 1.10.2),
  repeats it; today's guide (`docs/topics/coroutines-cancellation.md:377-378` on `master`, kotlinlang.org
  `coroutines-cancellation.html`): "prompt cancellation … can also stop your code while an important value is still in
  use, which might lead to losing that value. This can happen when a coroutine receives a value … but is canceled
  before it can reach the part of the code that closes it."
- Kotlin/kotlinx.coroutines#1813 (the 1.4.0 change from atomic to prompt cancellation): "The `receive` call for a
  resource what was previously successfully sent … might get `CancellationException` without atomic cancellation
  guarantee on `channel.receive`. Thus, the reference is lost". Kotlin/kotlinx.coroutines#1355 (2019, before 1.4.0):
  "`withTimeoutOrNull(42){ val value = channel.receive() … }` — We suspect that a single `value` was extracted but not
  consumed"; the reporter concluded "Using a selector is the way to go". No kotlinx issue calls the current behaviour a
  bug; it is the documented contract, and `select { onReceive; onTimeout }` is the documented alternative
  (`Timeout.kt:84`: "Note that the timeout action can be specified for a [select] invocation with
  [onTimeout][SelectBuilder.onTimeout] clause.").

**Evidence that does not depend on Lincheck's memory model.**
- `classic` re-run: FAIL, `state=a sent=true waiting=0`, interleaving Thread 1 `dispatch("b")` → Thread 2
  `fireTimers()` → Thread 3 `runTasks()`; the detailed trace shows `tryResumeReceiver(…, Append#2): true`
  (`BufferedChannel.kt:478`), `isRunningActions ➜ true` (`Redux.kt:31`), `cancelCoroutine(TimeoutCancellationException#1)`
  (`Timeout.kt:157`), `job.isActive(): false` and `cancelCompletedResult(Append#2, …)` (`DispatchedTask.kt:92,94`),
  `queueChannel.isEmpty(): true`, `isRunningActions = false` (`Redux.kt:46`)
  (`out/verify-logs/FindingStoreLostActionTest.classic.log`; the agent's log shows the same).
- The warm-up line of every Finding log runs the same order on one thread without any checker:
  `fixed order dispatch, timer, worker on one thread: state=a` (Store) and `state=ab` (FixedStore).
- Real `Dispatchers.Default` + `DefaultExecutor`, no Lincheck: deterministic 10/10 lost, fixed copy 0/10 (above);
  the agent's timed demo re-run: `Store: 6 of 40` lost (offsets 1400, 1800, 0, 200, 600, 1400 µs after 198 ms),
  `FixedStore: 0 of 40` (`out/verify-logs/StoreRealDispatcherDemoTest.realThreads.log`; agent: 3/40 and 0/40).
- Control: `FixedStoreLostActionTest.classic` PASS (200 interleavings, `out/verify-logs/FixedStoreLostActionTest.classic.log`).

**Checker artefacts.** None: the evidence is `classic` plus runs without Lincheck. The objects are created inside the
block; no `VerifyError` or "Failed to retransform" in any log (the `Irreducible CFG` and `Failed to get object field
offset for field arg$1` warnings are harmless). `sc`/`jmm` are not evidence here (TG1).

**Coroutines version.** The app declares no direct kotlinx-coroutines dependency
(`gradle/libs.versions.toml`, `app/build.gradle.kts` at the pinned commit). Requests found in the Gradle module files of
its dependencies (GET): ktor-client-core/io/utils-jvm 3.4.3 → 1.10.2, ackpine-ktx 0.22.7 → 1.10.2, revanced-library
4.0.0 → 1.10.2 (its `libs.versions.toml`), androidx compose runtime 1.10.4, paging 3.4.2, work 2.11.1, datastore
1.2.0, activity 1.12.4, core 1.18.0 → 1.9.0, room 2.8.4 and coil 2.7.0 → 1.8.1, navigation 2.9.7 → 1.7.3; koin 4.2.1,
markdown-renderer 0.40.2, aboutlibraries 14.0.1, reorderable 3.1.0, kotlin-process 1.5.1 declare none. 1.11.0 exists
but nothing requests it, so Gradle resolves 1.10.2. `lib-first/kotlinx-coroutines-core-jvm-1.10.2.jar` has the SHA-1
of Maven Central's `.sha1` (`4a9f78ef…`), and every log's first line shows `kotlinx.coroutines.Job` loaded from it.

**Severity: high** — an update is lost. An action is one change of the patch-bundle or downloader list
(`SourceManager.kt:133-286`): full reload, reset, remove, add local/remote bundle, reload API sources, set
auto-update, update check, redownload. When one is dropped, `dispatch` has returned normally, no error is logged
(the log shows "Dispatching …" and then "Stopping action runner", `Redux.kt:28,43`), and the change never happens:
an added bundle does not appear, a removed one stays, the auto-update flag is not saved, an update check or download does not run; at start-up
(`ManagerApplication.kt:77-86`) a lost "Full reload" leaves that repository's list in its initial state until another
reload. Nothing stored is corrupted and the next dispatch works, so not critical. The window is the time between the
hand-over and a worker picking up the runner, right at the end of a 200 ms idle period; it grows when
`Dispatchers.Default` is busy.

**Upstream.** Not found: GitHub issue/PR search in ReVanced/revanced-manager (`withTimeoutOrNull`, `redux`,
`Store dispatch`, `action lost`, bundle/downloader not loading or disappearing; #3041 and #3087 have other causes).
`Redux.kt` was added in af8e2b44 (PR #1951, committed 2025-10-01) and is unchanged on `main` (= the pinned commit),
`dev` (head `329e14f0`, 2026-07-29), `v2.6.0` (latest release) and `v2.7.0-dev.11`.

**Other observation (not a candidate, not tested).** The agent's note stands as a possibility: `dispatch` holds the
mutex while `send` may suspend on the full channel (capacity 10, `Redux.kt:24,27-29`), and the runner's timeout branch
needs that mutex (line 44); 11 dispatches between a runner's timeout and its lock request would deadlock the store.

## TG1. `sc`/`jmm` replay divergence on coroutines run through the test's dispatcher

The first error in `out/logs/FindingStoreLostActionTest.sc.log` (line 13; the `jmm` log is the same):
`Expected to replay event with label [0, 449] Read^req(CombinedContext@61::element) but got
Read^req(CombinedContext@210::element)` at `kotlin.coroutines.CombinedContext.get` ← `DispatchedTask.run
(DispatchedTask.kt:91)` ← `ManualDispatcher.runTasks (StoreSupport.kt:59)` ← `lostAction (FindingStoreLostActionTest.kt:27)`,
i.e. the initial part on thread 0, which launched the coroutine one line earlier; then `Check failed`, `… but got
ThreadFinish`, "Wow! You've caught a bug in Lincheck", `exhausted=false completed=1`. The initial part is deterministic
and single-threaded, so a replay divergence there is the checker's fault: **genuine**.
**Not distinct**: a `CombinedContext` (allocated in uninstrumented `kotlin.coroutines` code) gets a new object number on
replay at `CombinedContext.get` ← `DispatchedTask.run`, the L15 mechanism of **L19**. The same-thread detail is already
covered by magisk's verified G2 (`repos/magisk/tests/ToolGapRunBlockingMinTest.kt`, `RbInit`: `runBlocking` in the
initial part creates and runs its coroutine on one thread, same first error), and v2rayng's
`ToolGapCoroutineLaunchReplayTest.kt` has the cross-thread variant. Following the lead's instruction, no new
reproducer was written. Effect: false failures and an impossible outcome (`launched=1 state= sent=true waiting=0`,
`out/logs/StoreTest.sc.run1.log:108`), hangs; `sc`/`jmm` results of this repository are not evidence either way.

## Runs made by the verifier

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile` (adds `VerifyStoreBlockedPoolTest.kt`) | compiled 8 files | — |
| 2 | `hunt-run FindingStoreLostActionTest classic 120` | FAIL, `state=a sent=true waiting=0`, same interleaving (31 s) | `out/verify-logs/FindingStoreLostActionTest.classic.log` |
| 3 | `hunt-run VerifyStoreBlockedPoolTest realThreads 120` | FAIL by design: Store 10/10 lost (`a`, then `ac`), FixedStore 0/10 | `out/verify-logs/VerifyStoreBlockedPoolTest.realThreads.log` |
| 4 | `hunt-run StoreRealDispatcherDemoTest realThreads 120` | FAIL by design: Store 6/40 lost, FixedStore 0/40 | `out/verify-logs/StoreRealDispatcherDemoTest.realThreads.log` |
| 5 | `hunt-run FixedStoreLostActionTest classic 120` | PASS (200 interleavings, 87 s) | `out/verify-logs/FixedStoreLostActionTest.classic.log` |

All with `HUNT_LOG_DIR=repos/revanced-manager/out/verify-logs`. The upstream files (`Redux.kt`, `Constants.kt`,
`SourceManager.kt`, `ManagerApplication.kt`, `PatchBundleRepository.kt`, `DownloaderRepository.kt`,
`gradle/libs.versions.toml`, `app/build.gradle.kts`), the dependency metadata and the kotlinx.coroutines docs were
fetched with GET requests into a scratch directory under `/tmp` and deleted afterwards; no `upstream/` was created.
