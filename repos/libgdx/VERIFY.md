# libgdx/libgdx — verification of the third run's candidates

Library: `com.badlogicgames.gdx:gdx:1.14.2` (sources jar in `sources/`); `Timer.java`, `AssetManager.java` and
`AssetLoadingTask.java` on `master` (`3879c4e3d59c`, 2026-12-12) are byte-identical to 1.14.2 (fetched with GET and
diffed). JDK 17. Verifier's `hunt-*` calls: 8 of 10 (2 compile, 6 runs), no jcstress (no relaxed-memory candidate).
Logs of the verifier's runs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `Timer.Task.cancel()` returns while the main loop has taken the task, and the task runs afterwards (BUG-SC) | **REAL-BUG, BUG-SINGLE-THREAD, high**: the same-frame variant (task A cancels task B of the same batch, B runs) is the finding; the cross-thread variant is BY-DESIGN | source lines; PR #7393, its commits, and issue #7660; new plain test with the real timer thread (`VerifyTimerSameFrameCancelTest.plain`, FAIL) and its `classic` run (FAIL); re-ran the agent's cross-thread `classic` (FAIL) |
| F2. `AssetManager.update()` reports finished after `unload()`, then the loading thread queues the unloaded asset's dependency (BUG-SC) | **REAL-BUG, BUG-SC, high** | source lines; threading contract; the `Unsafe` executor swap; new plain test with the manager's real `AsyncExecutor` thread and no swap (`VerifyAssetManagerUnloadRealThreadTest.plain`, FAIL); re-ran the agent's `classic` (FAIL); upstream search |
| G1. 64-slot scan reported as a hang under `sc`/`jmm` | TOOL-GAP, L32 (known open remainder), genuine | reproduced in `ToolGapReplayMislabelTest.sc`: the loading thread is cut at slot 50 of `ObjectMap$MapIterator.findNextIndex` |
| G2. Misleading first block of the hang report | TOOL-GAP, L29 (a labelling defect of its fallback, the experimental change), genuine; not a new root cause | reduced to `tests/ToolGapReplayMislabelTest.kt` (one custom scenario, `sc`), reproduced; cause read in `ManagedStrategy.kt` |
| G3. Lock-heavy AssetManager scenario times out under `sc`/`jmm` | TOOL-GAP, L26 (known), genuine | agent's logs only (TIMEOUT 120 s under `sc` and `jmm`, `classic` PASS) |

## F1. A task that cancels another task of the same frame does not stop it

**Verdict: REAL-BUG, BUG-SINGLE-THREAD, severity high.**
The agent's cross-thread scenario is real behaviour but BY-DESIGN by the maintainer's statement (below); the
single-thread variant the agent found on the side contradicts the Javadoc, the purpose of PR #7393 and the
maintainer's own statement, and is the finding.

### Source (`sources/com/badlogic/gdx/utils/Timer.java`)

- `Timer.update` (lines 144–166, under `threadLock` and the timer's monitor) clears `task.timer` of a due one-shot
  task (line 153), removes it from `tasks` (154) and calls `thread.addPostedTask(task)` (162).
- `addPostedTask` (326–331): under `postedTasks`, posts `runPostedTasks` when the list is empty (328) and adds the task
  (329). All tasks due before the next frame accumulate in one batch.
- `runPostedTasks` (315–324), on the main loop thread: under `postedTasks` copies the batch into `runTasks` (317) and
  clears `postedTasks` (318); outside the lock runs `runTasks` in order (320–322); clears `runTasks` (323).
- `Task.cancel` (220–232): under `threadLock`, `removePostedTask(this)` (222, body 333–339: removes from
  `postedTasks` only); `timer` is `null` for a posted one-shot task, so only `reset()` (229–230, 234–237).
  Nothing consults `runTasks`.

So once line 317–318 has run, a cancel of any task of the batch is a no-op for this frame. Two ways to reach it:
(a) another thread cancels between line 319 and the task's turn at line 322 (the agent's scenario; the `classic`
trace switches at the start of the task's `run()`); (b) on the main loop thread itself, a task of the batch cancels a
later task of the same batch from its `run()`. The agent's explanation of both is correct.

### Contract

`Timer.java:219`: "Cancels the task. It will not be executed until it is scheduled again. This method can be called
at any time."
PR #7393 (https://github.com/libgdx/libgdx/pull/7393, the change that introduced `postedTasks`, merged 2024-05-04 as
`ceb57dde44`): "Code on the app thread may cancel a task that has been posted but not executed yet. It is then very
confusing for the app to see a task `run` after it has been cancelled. … This can be difficult, eg if a task is
cancelled and rescheduled, the app could see both the cancelled and rescheduled execution."

### What the maintainer accepts (issue #7660, NathanSweet, 2025-07-04)

> "TimerThread#runPostedTasks runs on the game thread and syncs `postedTasks`, copies them to `runTasks` and then runs
> them. Between the copy and running the tasks, some other thread could try to cancel the task, but that should not
> be possible in this case because the touch up event that cancels the task should happen on the game thread.
> If the Android touch up event happens on a different thread, it would explain the crash. In such a case, where the
> cancel can happen at any time from other threads, checking if the actor is null would be needed. Since the touch up
> event should happen on the game thread, checking if the actor is null should not be needed -- the cancel either
> happens before or after TimerThread#runPostedTasks."

So the maintainer knows the cross-thread window and puts the burden on app code ("checking … would be needed") for
cancels from other threads. A cross-thread cancel of a task that is about to start is inherently racy, `cancel()`
returns no status, and the Javadoc's "can be called at any time" reads as "is legal to call"; with the maintainer's
explicit acceptance, the cross-thread case is **BY-DESIGN**. The same statement, however, claims that a cancel on the
game thread "either happens before or after" `runPostedTasks`. A cancel made by a task of the batch happens *during*
it, on the game thread, and is lost. The window was opened by the PR's last commit
`fbf410703f` "Copy tasks since running a task can modify postedTasks" (before it the loop ran over `postedTasks`
under the lock): the maintainer anticipated that a running task modifies `postedTasks` (only `cancel` does that) and
fixed the iteration, not the cancel. libGDX itself cancels a task from another task's `run()`:
`TooltipManager.showTask` calls `resetTask.cancel()` (`sources/com/badlogic/gdx/scenes/scene2d/ui/TooltipManager.java:80`).

### Evidence without Lincheck's memory model

- `tests/VerifyTimerSameFrameCancelTest.kt`, method `plain`: plain JUnit, real `Timer` thread, no fixture. A and B
  are scheduled with delay 0 while the test holds `threadLock`, so the real timer thread posts both in one pass
  (A first, checked); the test thread then runs the posted runnable as the main loop. Log
  `out/verify-logs/com.badlogic.gdx.utils.VerifyTimerSameFrameCancelTest.plain.log` — FAIL:
  ```
  control: B.runs=0 (B.runs when A cancelled it: -1), B.isScheduled()=false, postedTasks after the frame=0
  cancel: B.runs=1 (B.runs when A cancelled it: 0), B.isScheduled()=false, postedTasks after the frame=0
  reschedule: B.runs=1 (B.runs when A cancelled it: 0), B.isScheduled()=true, postedTasks after the frame=0
  ```
  `control` (B cancelled by the game thread between posting and frame, what #7393 fixed) does not run B;
  `cancel` runs B after A cancelled it; `reschedule` (A cancels B and schedules it again in 60 s) runs B now *and*
  leaves it scheduled — the double execution #7393 names.
- Same class, method `classic`: the single-thread steps (with `TimerFixture.tick()` as the timer thread's pass) under
  `Lincheck.runConcurrentTest(100)` — FAIL, "task B ran in the frame after task A had cancelled it (runs=1)"
  (`out/verify-logs/com.badlogic.gdx.utils.VerifyTimerSameFrameCancelTest.classic.log`).
- The agent's fixture-based `cancelLaterTaskOfSameFrame` printed the same ("B ran 1 time(s)").
- Cross-thread variant (BY-DESIGN, for the record): re-ran `FindingTimerCancelDuringFrameTest.classic` — FAIL, same
  results as the agent's (`frame(): 1 | cancel(): void, runs(): 0`, post `runs(): 1`;
  `out/verify-logs/com.badlogic.gdx.utils.FindingTimerCancelDuringFrameTest.classic.log`); the agent's `sc`/`jmm`
  logs fail with the same results. No `VerifyError`/retransform failure in any log.
- Checker artefacts: none apply — the plain test uses no Lincheck; the scenario has locks only.

### Upstream

Related, not reported: PR #7393 (above) and issue #7660 (closed 2026-07-04 without a Timer change; the crash there
was traced to `ActorGestureListener`). Searches for Timer cancel issues/PRs found nothing else. `Timer.java` on
`master` = 1.14.2.

### Severity

High: the core operation `cancel()` silently does not take effect — a task cancelled before it started still runs
(and, if rescheduled by the canceller, runs twice), executing app code against state the app has torn down
(the failure mode of #7660).

Explanation and story rewritten for the same-frame variant (`explanations/F1.md`, `stories/F1.json`; story check:
0 problems).

## F2. `update()` reports finished after `unload()`, then the loading thread queues and the manager loads the unloaded asset's dependency

**Verdict: REAL-BUG, BUG-SC, severity high.**

### Source (`sources/com/badlogic/gdx/assets/`)

- `AssetLoadingTask.call()` on the loading thread: reads `volatile cancel` once (line 62), calls
  `getDependencies` (65), `removeDuplicates` (67), then `manager.injectDependencies(...)` (68).
- `AssetManager.injectDependencies` (489–497, `synchronized`) → `injectDependency` (499–520): records the dependency
  under the parent in `assetDependencies` (501–506) and, if not loaded, `addTask` (518; 545–549 pushes a new
  `AssetLoadingTask` onto `tasks`). No check of the parent task's `cancel`.
- `unload` (222–231, `synchronized`): if the asset is `tasks.first()`, sets `cancel = true`, calls
  `currentTask.unload()` and returns; it touches nothing else (comment line 223: "thus not a dependency").
- `update` (415–424) → `updateTask` (570–604): a cancelled task on top is popped (575, 588) and `true` returned
  (590); `update` returns `true` when `loadQueue` and `tasks` are empty (424). `isFinished` (448–449).
- No code ever unloads the dependencies of a cancelled task (`handleTaskError`, 626–649, does so only on errors).

The agent's explanation and line numbers are correct. Check-then-act gap: line 62 → line 68; all accesses are
volatile or under the manager's monitor, so it is an interleaving bug.

### Contract and threading

- `AssetManager.java:414` (`update`): "@return true if all loading is finished."
- `AssetManager.java:446` (`isFinished`): "Returns true when all assets are loaded. Can be called from any thread …"
- `AssetManager.java:220` (`unload`): "Removes the asset and all its dependencies, if they are not used by other assets."
- Threading: the Javadoc assigns no method to a thread except `isFinished` ("any thread"); all public methods are
  `synchronized`. `AssetLoadingTask.java:81-84`: `loadAsync` "is first called on a worker thread … the rest of
  the asset is loaded on the rendering thread"; `AssetLoader.java:45`: `getDependencies` "may be called on a thread other
  than the GL thread". `unload` explicitly handles the asset whose task is being processed (223–231), and
  `AsynchronousAssetLoader.java:42-51` says `unloadAsync` "may be invoked on any thread" and that "`loadAsync` may
  still be executing when this method is called": unloading during loading is a supported use. The test keeps
  `load`/`update`/`unload`/`isFinished` on one thread (the render thread) and `work` (the pool's one thread) on the
  other — no protocol is broken. The allowance in `unloadAsync` covers the loader's own work, not the manager queuing
  new tasks for the unloaded asset.

### The `Unsafe` executor swap

`ManagedAssets` writes `AssetManager.executor` (final, line 77) with `Unsafe.putObject` right after the constructor,
before any task exists (`AssetLoadingTask` captures `executor` at `addTask`, line 548). `ManualAsyncExecutor`
subclasses `AsyncExecutor`, wraps each task in a `FutureTask` as `ExecutorService.submit` does (AsyncExecutor.java:61),
returns an `AsyncResult` over it (same `isDone`/`get`), and runs queued tasks FIFO, one at a time, on demand — the
same guarantees as the real `newFixedThreadPool(1)` (FIFO, one task at a time, submit happens-before run); it only
lets the worker be delayed, which a real thread can be too. Instance final fields are not constant-folded by HotSpot
by default. To remove any doubt, the verifier's plain test uses no swap at all.

### Evidence without Lincheck's memory model

- `tests/VerifyAssetManagerUnloadRealThreadTest.kt`, method `plain`: the manager's own `AsyncExecutor(1,
  "AssetManager")` thread; the parent loader's `getDependencies` is held on a latch (the window real loaders spend
  reading the file); the test thread unloads "a" and calls `update()`, then opens the latch, waits for the pool
  (a no-op task behind it), then calls `update()` until it returns `true`. Log
  `out/verify-logs/com.badlogic.gdx.assets.VerifyAssetManagerUnloadRealThreadTest.plain.log` — FAIL:
  ```
  race=true: update() after unload("a") = true; then the loading thread finished: isFinished() = false, queued = 1; after update() until true: isLoaded("a") = false, isLoaded("b") = true, loadedAssets = 1; unload("a") again threw "Asset not loaded: a"
  race=false: update() after unload("a") = false; then the loading thread finished: isFinished() = false, queued = 2; after update() until true: isLoaded("a") = false, isLoaded("b") = true, loadedAssets = 1; unload("a") again threw "Asset not loaded: a"
  ```
- Re-ran `FindingAssetManagerUnloadDuringDependenciesTest.classic` — FAIL with the agent's results
  (`load(): void, update(): false | unload(): void, update(): true ‖ work(): true | isFinished(): false`); the trace
  reads `cancel ➜ false`, then `getDependencies`, then blocks at `injectDependencies`' monitor while the main thread
  finishes `unload` and `update(): true`
  (`out/verify-logs/com.badlogic.gdx.assets.FindingAssetManagerUnloadDuringDependenciesTest.classic.log`).
  The agent's `sc`/`jmm` logs fail with the same results; no hang, `VerifyError` or retransform failure.

### What depends on the race and what does not

The `race=false` line shows that the orphaned, leaked dependency does not need the race: if the loading thread has
already queued "b" when `unload("a")` runs, `unload` cancels only the root task and "b" is loaded and kept anyway
(`update()` then returns `false` first). The race adds that `update()` has already declared loading finished — a
loading screen that switches away on `update() == true` and keeps calling `update()` in `render()` loads "b"
afterwards. One fix covers both: drop the dependencies of a cancelled task (re-check `cancel` under the monitor in
`injectDependencies`, and remove already-queued dependency tasks of a cancelled root in `unload`/`updateTask`).
The lead may want to record the race-free leak as part of this finding (it is the same root: cancelled tasks'
dependencies are never removed); it was not reported separately by the agent.

### Upstream

Not found: issue and PR searches (`AssetManager unload dependency`, `AssetManager unload loading`,
`AssetManager unload cancel`, `injectDependencies`) return unrelated reports (#3373, #5929, #6144, #879, #1628).
Both files on `master` = 1.14.2.

### Severity

High: `update()`, the operation games poll to learn that loading is done, returns `true` too early, and afterwards an
asset nobody requested is loaded and never released (`unload("a")` throws, only `clear()`/`dispose()` frees it) — a
resource leak (for real loaders a GPU texture of a font or atlas page).

Explanation and story reviewed and corrected (`explanations/F2.md`: real-thread result, the leak, the race-free
leak; `stories/F2.json`: a "loaded assets" column ending with `["b"]`; story check: 0 problems).

## Tool gaps

### G1 — 64-slot scan in the parallel part reported as a hang (L32, open remainder)

`tests/ToolGapReplayMislabelTest.kt` (the custom scenario of `AssetManagerLoadingTest` with the default
`loopBound` 50), `sc`: `work(): <hung>`; the last event of the loading thread is
`Read … Object[]#56[50] … at ObjectMap$MapIterator.findNextIndex(ObjectMap.java:516)` — the 64-slot key-table scan
(lines 513–516, reached from `AssetManager.getLoader`, line 345) cut at iteration 50 while the other thread can still
run. the experimental change lifts the bound only for a loop that runs alone (in the experimental checker only outside the parallel
part), so this is the known remainder of L32. Genuine.

### G2 — the L29 fallback prints the replay's unchecked results as "Invalid execution results"

Reproduced with `tests/ToolGapReplayMislabelTest.kt`, `sc`
(`out/verify-logs/com.badlogic.gdx.assets.ToolGapReplayMislabelTest.sc.log`): line 19–21
"Non-determinism found …", "== The failure is reported without execution trace; the replay to collect the trace
ended with ==", "= Invalid execution results =", results `update(): false ×3 ‖ work(): true, work(): false`,
`state(): a=false b=false queued=2`, followed by "The following interleaving leads to the error:" and a full trace;
only at line 2591 comes the real failure, "= The execution has hung =" with "The execution trace is unavailable".
Those first results are linearizable (`load, update, update, update, update, work, work, state` gives exactly them).
Cause (`lincheck-src`, `ManagedStrategy.kt`): when the trace-collecting replay differs, `tryCollectTrace` logs
`loggedResults.failureForReporting()` (lines 351–358), and `failureForReporting()` turns *any* completed replay into
an `IncorrectResultsFailure` (lines 372–375) without checking its results, so it prints under the failure heading.
Not a new root cause — the divergence is L29's (here the replay did not hang where the original was cut by the loop
bound; why was not analysed) — but a genuine labelling defect of L29's fallback (the experimental change): a reader takes the first block
for a correctness failure that does not exist. The fallback should label it "the replay ended with these
(unchecked) results" or print it after the real failure.

### G3 — lock-heavy AssetManager scenario times out under `sc`/`jmm` (L26)

Agent's logs: `AssetManagerLoadingTest` `sc` and `jmm` TIMEOUT at 120 s in scenario 1 (synchronized manager,
`FutureTask`, map scans, `loopBound` 300), `classic` PASS (7 × 500 invocations). Known, partly fixed L26; not re-run.

## Runs made by the verifier

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/libgdx` | 10 files |
| 2 | `hunt-run … com.badlogic.gdx.utils.VerifyTimerSameFrameCancelTest plain 120` | FAIL (expected) |
| 3 | `hunt-run … com.badlogic.gdx.utils.VerifyTimerSameFrameCancelTest classic 120` | FAIL (expected) |
| 4 | `hunt-run … com.badlogic.gdx.assets.VerifyAssetManagerUnloadRealThreadTest plain 120` | FAIL (expected) |
| 5 | `hunt-run … com.badlogic.gdx.assets.FindingAssetManagerUnloadDuringDependenciesTest classic 120` | FAIL (expected) |
| 6 | `hunt-run … com.badlogic.gdx.utils.FindingTimerCancelDuringFrameTest classic 120` | FAIL (expected) |
| 7 | `hunt-compile repos/libgdx` | 11 files |
| 8 | `hunt-run … com.badlogic.gdx.assets.ToolGapReplayMislabelTest sc 120` | FAIL (G1 hang + G2 mislabelled block) |

All with `HUNT_LOG_DIR=repos/libgdx/out/verify-logs`. No `upstream/` clone was made (GET of raw files only, in `/tmp`).
