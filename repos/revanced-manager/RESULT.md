# ReVanced/revanced-manager — github:ReVanced/revanced-manager@2a88257b71d35c9f141907ffea67c87e51bbb0db (`app.revanced.manager.data.redux.Store`)

JDK 17. ReVanced Manager is an Android app and publishes no JVM artifact, so the tested file is copied unmodified
from the pinned commit, which is still the head of `main` on 2026-12-12:
`app/src/main/java/app/revanced/manager/data/redux/Redux.kt` (plus `util/Constants.kt` for the log tag), under
`kotlin-src/`. `Redux.kt` is identical on `main`, `dev` and the release tags `v2.6.0` (the latest release) and
`v2.7.0-dev.11`. It was added in af8e2b44 (2025-10-01, "feat: allow bundles to use classes from other bundles (#1951)")
and has not changed since. One stub: `java-src/android/util/Log.java` (no-op `d`/`e`; the Store only logs through it).
kotlinx-coroutines-core-jvm 1.10.2 is in `lib-first/`, downloaded with `curl` from Maven Central. The first line of every
Lincheck log shows `kotlinx.coroutines.Job` loaded from that jar. The app declares no direct coroutines dependency, and 1.10.2
is the highest version among the POMs of its direct dependencies that were checked (ktor 3.4.3; the androidx ones ask
for 1.8.1 or 1.9.0). The app builds with Kotlin 2.3.21, and the kit's 2.2 compiler compiled the file.

11 `hunt-*` calls: 1 `hunt-javac`, 3 `hunt-compile`, 2 `hunt-run-class`, 5 `hunt-run`. No `hunt-fetch` (the jar was
fetched with `curl`), no jcstress, no herd. The finding is a plain interleaving. 11 test JVMs.

## Scope
The JVM code of the repository is 231 Kotlin files (`upstream-files.txt`): 226 in `app` (the Android app) and 5 in
`api` (the downloader plugin API, WebView-based). The survey grep of `GUIDE-RUN3.md` §2 matched only 4 production
files: `Redux.kt` (kotlinx `Mutex`), `AnnouncementRepository.kt` (`Mutex`), `DownloadedAppRepository.kt`
(`AtomicLong`) and `OnboardingAppList.kt` (a Compose UI file). A second grep looked for threads, executors,
`runBlocking`, `launch`/`async`, `by lazy`, `CompletableDeferred`, `Channel`, `MutableStateFlow`, plain shared `var`s and
maps. Nearly all the code is Compose UI and view models on the main thread, Room DAOs, Koin modules, network calls
through ktor, or work in another process. Only one class implements its own coordination and can be built without an
Android runtime:

- `app.revanced.manager.data.redux.Store` ("React Redux-like state management", `Redux.kt:16`). It is the action
  queue behind `SourceManager`, the base of `PatchBundleRepository` and `DownloaderRepository`. Every change to the
  patch bundle and downloader lists goes through it: reload, reset, add local/remote, remove, update check, auto-update
  flag. The design: a `Mutex`, a `Channel(capacity = 10)`, a plain `isRunningActions` flag ("Do not touch these without
  the lock") and one runner coroutine that stops after 200 ms without actions (`withTimeoutOrNull`). The app creates
  it with `CoroutineScope(Dispatchers.Default)` (`SourceManager.kt:85-88`). It is called from view models and, at
  start-up, from several `Dispatchers.Default` coroutines at once (`ManagerApplication.kt:77-86`).

The Store is tested at the class level. Its scope gets a test-driven dispatcher (`tests/StoreSupport.kt`,
`ManualDispatcher`): `runTasks()` stands for a worker of `Dispatchers.Default` and runs the queued coroutines.
`fireTimers()` stands for kotlinx.coroutines' `DefaultExecutor` thread reaching a deadline. The dispatcher implements
`kotlinx.coroutines.Delay`, so `withTimeoutOrNull` registers its timer there (`Delay.kt:149`, `Timeout.kt:146`) and does
not start the real `DefaultExecutor` thread. Every program is a litmus-style block with real threads, checked by
`Lincheck.runConcurrentTest` (classic) and the harness's `explore` (sc/jmm). A test-only copy, `tests/FixedStore.kt`,
waits with `select { onReceive; onTimeout(200) }` and serves as the control for the proposed fix.
`tests/StoreRealDispatcherDemoTest.kt` repeats the finding without Lincheck on the real `Dispatchers.Default` and
`DefaultExecutor`.

Left out (reasons in the inventory): everything else. The rows below either delegate to a JDK, kotlinx or androidx
primitive, run on the main thread only, or need Android services, WorkManager, binder IPC or a second process. The
repository holds no vendored copy of a structure from the earlier runs (JCTools, Agrona, Disruptor, CLHM).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `app.revanced.manager.data.redux.Store` (Redux.kt) | event bus (serialised action queue) | kotlinx `Mutex` around `Channel(capacity = 10).send` + plain `isRunningActions` (lines 22-36); one runner coroutine launched on demand, `withTimeoutOrNull(200L) { receive() }`, stops under the mutex when the channel is empty (lines 39-49); state in a `MutableStateFlow`; `isRunningActions = false` without the lock on cancellation (line 57) | `tests/FindingStoreLostActionTest.kt` (F1), `tests/StoreTest.kt`, `tests/StoreHandOffTest.kt`, `tests/StoreRealDispatcherDemoTest.kt`; copy: `tests/FixedStore.kt` → `tests/FixedStoreLostActionTest.kt` |
| `app.revanced.manager.domain.manager.SourceManager` (+ `PatchBundleRepository`, `DownloaderRepository`) | registry | all state changes are `Store` actions (`dispatchAction`, SourceManager.kt:94-104); actions run one at a time on the runner | through `Store` (F1 loses its actions); not built itself: Koin `inject`, Room DAOs, `Application`, network |
| `app.revanced.manager.domain.repository.AnnouncementRepository` | cache (memoised network call) | check-then-act on a plain `cachedAnnouncements` entirely inside `Mutex.withLock` (lines 12-20) | no: correct by construction (one mutex around the whole check-then-act); needs `ReVancedAPI` (ktor `HttpClient`) |
| `app.revanced.manager.domain.worker.WorkerRepository` | registry | plain `mutableMapOf` (LinkedHashMap) `workerInputs`: `launchExpedited` puts on the main thread (line 32) before `enqueueUniqueWork`; `claimInput` gets and removes in `PatcherWorker.doWork` (lines 21-22, PatcherWorker.kt:134) on a WorkManager thread | no: the constructor needs `WorkManager.getInstance(Application)`; the put happens before the enqueue that starts the worker, so the map is shared only if a second patch is launched while the first worker claims its input |
| `app.revanced.manager.domain.installer.RootInstaller` | future | plain `var remoteFS: CompletableDeferred` completed/replaced in `ServiceConnection` callbacks (main thread, lines 25-35), read by `awaitRemoteFS` on IO threads (lines 38-49) | no: Android `ServiceConnection`, libsu `RootService`; a stale read returns the previous deferred (its `await` times out after 20 s, line 46) |
| `app.revanced.manager.domain.repository.DownloadedAppRepository.download` | counter | `AtomicLong downloadSize` (CAS once, line 79) and `downloadedBytes` (`addAndGet`, line 89) feeding a conflated `channelFlow` | no: progress reporting only; downloader plugin, Android `PackageManager` |
| `app.revanced.manager.patcher.runtime.ProcessRuntime` | future | `CompletableDeferred`s completed by a `BroadcastReceiver` and by binder callbacks of the patcher process | no: Android broadcast and binder IPC with a second process; delegation to `CompletableDeferred` |
| `app.revanced.manager.patcher.runtime.process.PatcherProcess` | other (publication) | plain `eventBinder` written in `start` (line 54) before `scope.launch` (line 56), read by the `CoroutineExceptionHandler` (line 37) | no: separate `app_process` process; the write happens before the launch that can fail |
| `app.revanced.manager.patcher.logger.Logger.withJavaLogging` | other | swaps level and handlers of the global JUL root logger and restores them in `finally`, without a lock (lines 61-80) | no: static global state; one patching session at a time |
| `app.revanced.manager.domain.repository.ManagerUpdateRepository` | other | three `MutableStateFlow`s written one after another in `refresh` (lines 26-28) | no: readers may see a moment of mixed values; UI state, no own coordination |
| `app.revanced.manager.domain.manager.base.BasePreferencesManager` (`Preference.getBlocking`) | other | `runBlocking { get() }` over androidx DataStore (line 81) | no: delegation to DataStore |
| `app.revanced.manager.patcher.patch.PatchBundle` (`manifest`, `manifestAttributes`) | lazy init | Kotlin `by lazy` (synchronized) (lines 18, 27) | no: delegates to `kotlin.Lazy` |
| `app.revanced.manager.domain.repository.DownloaderRepository.Api30ResourceImpl` | cache | plain `WeakReference<ResourcesLoader>` field, check-then-create (lines 208-221) | no: Android resources, used by `DownloaderActivity` on the main thread; a race would only build a second loader |
| `app.revanced.manager.ManagerApplication` (`firstActivityCreated`) | other | plain flag in `ActivityLifecycleCallbacks` (line 92) | no: main thread only |
| `app.revanced.manager.downloader.webview` (api module: `WebViewCallbacks`, `WebViewFragment` view model) | listeners | plain callback `var`s; rendezvous `Channel` of commands in a `ViewModel` | no: Android WebView/Fragment, main thread |

## Results
Checker timeout 120 s. The programs are litmus-style blocks with real threads (`app`, `timer`, `worker`). They throw
on a forbidden outcome, so that the checkers stop there and print the execution. `waiting` is the number of registered
idle timeouts at the end: 1 while a runner waits for the next action, 0 when no runner runs. `sent` says whether every
`dispatch` call returned.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingStoreLostActionTest | app.revanced.manager.data.redux.Store | init dispatch(a), worker runs the runner; app: dispatch(b) ‖ timer: deadline ‖ worker: run queue; post: run queue, state | FAIL: `state=a sent=true waiting=0`, interleaving app → timer → worker (3000 invocations configured; the whole run took 45 s, so it failed long before the last) | FAIL: Lincheck internal error, replay divergence (TG1). Its one completed execution ended with the lost action, without a trace | FAIL: as sc (TG1) | BUG-SC (F1) |
| StoreTest | app.revanced.manager.data.redux.Store | P1 two dispatchers into an idle store; P2 dispatch while the runner stops after its timeout; P3 two dispatchers to the waiting runner; P4 dispatch while the runner executes | TIMEOUT. Run 1 (1000 per program, `StoreTest.classic.run1.log`): P1 passed in 83 s, then the timeout. Run 2 (200 per program, `StoreTest.classic.log`): P1 passed (28 s), P2 passed (64 s), timeout in P3 | TIMEOUT (1000 per program, `StoreTest.sc.run1.log`): TG1 in every program, 3 executions each; P1's third one reported the impossible `launched=1 state= sent=true waiting=0` after a divergence | TIMEOUT (`StoreTest.jmm.run1.log`): TG1; P1 as sc; P2 0 executions, "has hung" | NO-FINDING (classic, P1/P2); sc/jmm TOOL-GAP |
| StoreHandOffTest | app.revanced.manager.data.redux.Store | P3 and P4 of StoreTest | PASS (150 interleavings each, 49 s and 25 s) | not run (TG1) | not run (TG1) | NO-FINDING |
| FixedStoreLostActionTest | test-only copy `FixedStore` (`tests/FixedStore.kt`) | the program of FindingStoreLostActionTest | PASS (200 interleavings). Run 1 with 800: TIMEOUT without a failure (`FixedStoreLostActionTest.classic.run1.log`) | not run (TG1) | not run (TG1) | NO-FINDING (control for the fix) |
| StoreRealDispatcherDemoTest (`realThreads`, no Lincheck) | Store and FixedStore on the real `Dispatchers.Default` / `DefaultExecutor` | 40 timed rounds each: dispatch(b) 198.0-201.8 ms after the runner went idle, all workers held busy around the deadline | Store: 3 of 40 actions lost (offsets 0, 1000, 1400 µs after 198 ms); FixedStore: 0 of 40 (status FAIL by design: it fails when anything is lost) | — | — | supports F1 |

The `warm-up` lines of the Finding logs also run the program once on real threads, without Lincheck, with the
test-driven dispatcher. The lost action came out in 2 of 3 JVMs (`state=a` in the classic and jmm logs, `state=ab` in
the sc log). The fixed order "app dispatch, then timer, then worker" on one thread gives `state=a sent=true waiting=0`
every time with `Store`, and `state=ab sent=true waiting=1` with `FixedStore`.

## Findings

### F1. `Store.dispatch` returns, but its action never runs when the runner's 200 ms idle timeout fires after `receive()` took the action — BUG-SC
- Test: `tests/FindingStoreLostActionTest.kt`. Logs: `out/logs/FindingStoreLostActionTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`. Real-dispatcher run:
  `tests/StoreRealDispatcherDemoTest.kt`, `out/logs/StoreRealDispatcherDemoTest.realThreads.log`. Control with the fix:
  `tests/FixedStoreLostActionTest.kt`, `out/logs/FixedStoreLostActionTest.classic.log`.
- Scenario and results (`classic`):

  | Main | Thread 1 (app) | Thread 2 (timer) | Thread 3 (worker) |
  |---|---|---|---|
  | *init:* dispatch("a"); runTasks() (runner executes "a", waits in `receive()` with a 200 ms timer) | | | |
  | | dispatch("b"): returns | | |
  | | | fireTimers() | |
  | | | | runTasks() |
  | *after:* runTasks(); result `state=a sent=true waiting=0` | | | |

  Expected `state=ab`. Every order in which the worker runs the runner before the deadline gives `ab`.
- Explanation (the classic trace shows every step with its line):
  1. Thread 1, `dispatch("b")` (`Redux.kt:27-36`): `send` finds the runner suspended in `receive()`. It clears the cell
     and hands the element over (`BufferedChannel.kt:472-482`, kotlinx.coroutines 1.10.2). `tryResume0` resumes the
     receiver and dispatches it to the scope's dispatcher (`BufferedChannel.kt:2951-2960`). `isRunningActions` is true,
     so `dispatch` returns (`Redux.kt:31`).
  2. Thread 2, the timer: `TimeoutCoroutine.run` cancels the job of `withTimeoutOrNull` (`Timeout.kt:156-158`). The
     continuation is already resumed, so `cancel` returns false.
  3. Thread 3, the worker: `DispatchedTask.run` finds the job inactive. It calls `cancelCompletedResult` on the element
     and resumes `receive()` with the `TimeoutCancellationException` (`DispatchedTask.kt:91-95`). The channel has no
     `onUndeliveredElement`, so the element is dropped. `withTimeoutOrNull` returns `null` for its own timeout
     (`Timeout.kt:107-111`). The runner takes the mutex, finds `queueChannel.isEmpty` true, sets
     `isRunningActions = false` and returns (`Redux.kt:43-47`).
  In the app the three roles are real threads: the caller's thread, kotlinx.coroutines' `DefaultExecutor` (the timer of
  every scope whose dispatcher is not a `Delay`, `Delay.kt:149`, `DefaultExecutor.kt:10-21`), and a worker of
  `Dispatchers.Default`. The window is the time between the hand-over and the moment a worker runs the resumed runner.
  The caller's action is lost for good: `dispatch` returned normally and nothing is logged. The next `dispatch` starts a
  new runner without it. Affected actions: add a remote or local bundle, remove, reload, reset, update check,
  auto-update flag (`SourceManager.kt:133-286`); at start-up `ManagerApplication.kt:77-86` dispatches reloads and update
  checks from several coroutines.
- Contract: kotlinx.coroutines documents the behaviour that the Store does not handle. `Channel.kt:434-440`: "There is
  a **prompt cancellation guarantee**: even if `receive` managed to retrieve the element from the channel, but was
  cancelled while suspended, `CancellationException` will be thrown, and, if the channel has an `onUndeliveredElement`
  callback installed, the retrieved element will be passed to it." `Channel.kt:1178-1181`: "it can be successfully
  extracted from the channel, but still be lost if the receiving operation is cancelled in parallel." `Timeout.kt:86-88`
  (`withTimeoutOrNull`): "The timeout event is asynchronous with respect to the code running in the block and may happen
  at any time, even right before the return from inside the timeout block." The Store's own intent is that a dispatched
  action runs even when it arrives during the timeout: `Redux.kt:45-46`, "// New actions may be dispatched during the
  timeout." followed by the check that keeps the runner alive for them. The intent also shows in Redux semantics
  (`Redux.kt:16`) and in the callers, which never check whether an action ran.
- Fix (test-only copy, `tests/FixedStore.kt`): `select { queueChannel.onReceive { it }; onTimeout(200L) { null } }`
  instead of `withTimeoutOrNull(200L) { queueChannel.receive() }`. A select removes the element only when it picks the
  receive clause. Classic PASS (200 interleavings); real dispatcher 0 of 40 lost. Other fixes: keep the runner alive (no
  timeout), or give the channel an `onUndeliveredElement` that re-queues the action (that breaks the order).
- Hardware: not a memory-model issue. All racing accesses are atomics inside kotlinx.coroutines. The interleaving is
  reachable under SC and was reproduced on real threads (3 of 40 rounds with the real `Dispatchers.Default`, see Results).
- Upstream: not found. GitHub issue search in ReVanced/revanced-manager for `withTimeoutOrNull`, `redux` and lost or
  ignored bundle actions found nothing related. The file is unchanged since it was added (af8e2b44, PR #1951) and is
  identical on `main`, `dev`, `v2.6.0` and `v2.7.0-dev.11`.
- Confidence: high for the mechanism (classic trace with source lines, deterministic fixed-order run, real-dispatcher
  run, fix control). The rate in the field is unknown: it needs a dispatch within the pickup latency of
  `Dispatchers.Default` before the runner's 200 ms deadline. That window is microseconds on an idle pool and grows when
  the pool is busy. An on-device reproduction would raise it.

## Tool gaps and limitations met
- **TG1 — the experimental checker diverges on replay as soon as a coroutine runs through the test-driven dispatcher**
  (`sc` and `jmm`, all Store programs). The same family as v2rayng's G1 and L19 (which is listed as fixed in this kit).
  - `[ERROR] Expected to replay event with label [0, 478] Read^req(CombinedContext@61::element) but got
    Read^req(CombinedContext@210::element)`, in `kotlin.coroutines.CombinedContext.get` ← `kotlinx.coroutines.DispatchedTask.run`
    (`DispatchedTask.kt:91`) ← `ManualDispatcher.runTasks` (`FindingStoreLostActionTest.jmm.log`). Then
    `... Read^rsp(CombinedContext@61::element, 4) but got Read^req(kotlinx.coroutines.internal.ThreadContextKt::NO_THREAD_ELEMENTS)`,
    "Check failed", "... but got ThreadFinish" and "Wow! You've caught a bug in Lincheck".
  - StoreTest adds `Expected to replay event ... Read^rsp(kotlinx.coroutines.internal.DispatchedContinuation::_reusableCancellableContinuation$volatile$FU, 141)
    but got Read^req(... NO_THREAD_ELEMENTS)` and "Concurrent test has hung" (P2 under `jmm`).
  - New detail compared with v2rayng: the divergence is in the main thread's `runTasks()` of the *initial* part
    (`FindingStoreLostActionTest.kt:27`). The coroutine there was launched and run by the same thread, so dispatching to
    another thread is not needed. `#Restarted = 1` in the stats.
  - Effect: false failure. After a divergence, P1 reported `launched=1 state= sent=true waiting=0` (sc and jmm), an
    outcome that no execution can produce: the classic checker and every real-thread run end with `ab` or `ba`. Hangs
    and timeouts too. sc/jmm results of this repository are therefore not evidence either way.
  - Not reduced again: `repos/v2rayng/tests/ToolGapCoroutineLaunchReplayTest.kt` reproduces the family.
- **L1 (limitation) — the classic checker is slow on coroutine code**: 80-320 ms per interleaving for these 3-4-thread
  programs (`Mutex`, `Channel`, `select`, job cancellation). 1000 interleavings per program do not fit in 120 s, so
  StoreTest, FixedStoreLostActionTest run 1 and StoreTest run 2 timed out. Lower invocation counts were used and are
  stated above.
- No `VerifyError` and no "Failed to retransform" in any log. The logs carry harmless warnings: `Irreducible CFG detected
  for app.revanced.manager.data.redux.Store::runActions` (Lincheck's loop analysis of the suspend state machine) and
  `Failed to get object field offset for field arg$1` (fields of indy lambdas).

## Notes
- Stub: `java-src/android/util/Log.java` (`d` and `e` return 0). Nothing else is stubbed. The coroutine machinery,
  `Mutex`, `Channel` and `MutableStateFlow` are the real kotlinx.coroutines 1.10.2.
- `ManualDispatcher` implements `CoroutineDispatcher` and `kotlinx.coroutines.Delay` (an `@InternalCoroutinesApi`
  interface). `dispatch` queues, `invokeOnTimeout` records a timer that `fireTimers` runs (skipped once disposed). That
  is the contract of `Dispatchers.Default` (queue to a worker) and `DefaultExecutor` (run the timeout block on its own
  thread). `scheduleResumeAfterDelay` throws: the Store never calls `delay`.
- `StoreTest.kt` was changed after its first classic run (1000 → 200 invocations per program; the comment in the file
  points at `StoreTest.classic.run1.log`). The sc/jmm logs of that class are from the first `hunt-run-class` call and
  carry the suffix `.run1`. `FixedStoreLostActionTest.kt` went from 800 to 200 classic invocations between its two runs.
  The comments of `StoreRealDispatcherDemoTest.kt` were reworded after its run (no code change).
- Two more observations on `Store`, not tested and not candidates:
  - `dispatch` holds the mutex while `send` may suspend on a full channel (`Redux.kt:24, 27-29`). The runner's timeout
    branch needs the same mutex (line 44). If 11 dispatches got the mutex between a runner's timeout and its lock
    request, the 11th would wait for space that only the runner frees, and the runner would wait for the mutex. That
    is a deadlock of the whole store. The app dispatches at most a handful of actions at once, so this was not pursued.
  - The `CancellationException` path writes `isRunningActions = false` without the mutex (line 57). The comment on
    line 56 accepts it, and the stores' scopes are never cancelled in the app.
- `upstream/` (sparse clone) and the downloaded sources jar were deleted. The kotlinx.coroutines 1.10.2 sources quoted
  above are under `sources/kotlinx-coroutines-1.10.2/`.
