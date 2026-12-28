# libgdx/libgdx — com.badlogicgames.gdx:gdx:1.14.2

Third run, rank 75. Tested: the newest release on Maven Central, `com.badlogicgames.gdx:gdx:1.14.2` (tag `1.14.2` =
commit `6b164672625ff2f009d3628e592e032b9269f112`), with its sources jar. JDK 17. Fetch command:
`bin/hunt-fetch repos/libgdx com.badlogicgames.gdx:gdx:1.14.2` (adds `gdx-jnigen-loader-2.5.2`). The survey of the
backends and extensions, which the release jar does not contain, read a sparse clone of the pinned commit
`3879c4e3d59ce0bb483fa0d4c1e751c6748daf73` (still the head of `master`); `upstream-files.txt` lists its JVM files and
`upstream/` was deleted at the end. `Timer.java`, `AtomicQueue.java`, `AssetManager.java`, `AssetLoadingTask.java`,
`AsyncExecutor.java`, `AsyncResult.java`, `InputEventQueue.java` and `PauseableThread.java` are identical in 1.14.2
and on `master`. No stubs, nothing compiled from source. 13 of the 18 `hunt-*` calls used (1 fetch, 3 compile,
9 runs), no jcstress run (both candidates are interleaving bugs).

## Scope

Survey: the grep of `GUIDE-RUN3.md` §2 over `gdx` (the 1.14.2 sources, 622 files) and over `backends/` and
`extensions/` of the pinned commit, then reading every ranked file, plus a grep for thread creation (`new Thread`,
`Executors`, `ThreadPoolExecutor`). libGDX is a game framework whose code is meant for the main (GL) thread: its
collections and pools are not thread-safe, and there is no relaxed-access API anywhere (no `VarHandle`, `Unsafe`, field
updater, `lazySet`; the only atomics are `AtomicQueue`'s and two counters). The classes with their own cross-thread
logic are the `Timer` (a timer thread that hands due tasks to the main loop), the `AssetManager` (a loading thread
that runs `AssetLoadingTask`s polled by the main thread), `AtomicQueue` (a lock-free single-producer/single-consumer
ring buffer) and, in the backends, the main-loop runnable queues and Android's lifecycle handshake.

Tested (3 structures):

1. **`com.badlogic.gdx.utils.Timer`** with `Timer.Task` and `Timer.TimerThread` — category (b), own lock-based
   coordination between three roles: any thread schedules and cancels ("This method can be called at any time",
   `Timer.java:219`; the class comment names the lock of every piece, lines 27-30), the timer thread makes tasks due
   and posts them (`TimerThread.run` → `Timer.update` → `addPostedTask`, lines 144-166, 287-331), the main loop runs
   them (`runPostedTasks`, lines 315-324). The timer thread's step (`tick`, the body of `TimerThread.run` without the
   wait) and the main loop's frame are operations in two non-parallel groups. → **F1**.
2. **`com.badlogic.gdx.assets.AssetManager`** with `AssetLoadingTask` — category (b)/(c): the manager's methods are
   `synchronized`, its loading thread (`new AsyncExecutor(1, "AssetManager")`, `AssetManager.java:123`) runs
   `AssetLoadingTask.call()` and the main thread polls the task's `volatile` flags and futures
   (`AssetLoadingTask.java:42-49, 87-137`). Main-thread operations (`load`, `update`, `unload`, `isFinished`) and the
   loading thread's step (`work`) are in two non-parallel groups. → **F2**.
3. **`com.badlogic.gdx.utils.AtomicQueue`** — category (a)/(4): lock-free ring buffer on two `AtomicInteger`s and an
   `AtomicReferenceArray`. "A queue that allows one thread to call put(Object) and another thread to call poll().
   Multiple threads must not call these methods." (`AtomicQueue.java:28-29`): producer and consumer groups.
   → no finding.

How the collaborators are replaced (no library code changed):
- Timer: `Gdx.app` is a `FrameApp` whose `postRunnable` queues under a lock and whose `frame()` runs the queue like
  the backends' main loops (`tests/TimerSupport.kt`). Every `Timer` registers with the static `Timer.thread`, and the
  constructor of `TimerThread` starts a real thread (`Timer.java:276-285`). The fixture ends that thread once per JVM
  through the public API: it schedules a task whose application refuses `postRunnable`; the real thread makes it due,
  `addPostedTask` throws (line 328), the exception leaves `TimerThread.run` (rethrown at line 299, printed at the top
  of every Timer log) and the thread ends without `dispose()`, so `Timer.thread` keeps the object. Each test instance
  then empties that object's `instances`/`postedTasks`/`runTasks` and sets a fresh `Gdx.app`. The tests live in
  package `com.badlogic.gdx.utils` to reach these package-private members.
- AssetManager: the manager stores its thread pool in a final field; right after construction the field is set
  through `sun.misc.Unsafe` to a `ManualAsyncExecutor` (`tests/ManualAsyncExecutor.kt`), an `AsyncExecutor` subclass
  that wraps each task in a `FutureTask` (as the pool does) and runs it when the test's `work()` operation asks. Two
  in-memory loaders: `"a"` depends on `"b"`. The loaders are registered from the first operation, not the test
  constructor, because the loader map is keyed by `Class` objects (mindustry's G1). Package `com.badlogic.gdx.assets`.

Left out (details in the inventory): `InputEventQueue` (fully `synchronized`; its users fill and drain it on the main
thread), `PauseableThread` (plain flags in a thread loop: only eventual visibility, a liveness question; unused in
libGDX), `AsyncExecutor`/`AsyncResult` (wrappers over the JDK pool), the loaders' `synchronized(items)` hand-overs,
the backends (GLFW, Android, RoboVM, LWJGL 2 runtimes; their runnable queues are copy-under-lock hand-offs like
`FrameApp`), `NetJavaImpl` and `RemoteInput` (real sockets), and the collections and pools (not thread-safe).

Not a copy of a structure from the earlier runs (no JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap code).

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.badlogic.gdx.utils.Timer` (+ `Timer.Task`, `Timer.TimerThread`) | scheduler | static `threadLock` monitor + `wait`/`notifyAll` timer thread; `synchronized` on `Timer`, `Task`, `postedTasks`; `volatile Task.timer`; batch posted with `Application.postRunnable` | `tests/TimerTaskTest.kt`, `tests/FindingTimerCancelDuringFrameTest.kt` |
| `com.badlogic.gdx.utils.AtomicQueue` | queue | `AtomicInteger` indices + `AtomicReferenceArray` (SPSC) | `tests/AtomicQueueTest.kt` |
| `com.badlogic.gdx.assets.AssetManager` | cache | `synchronized` methods; one-thread `AsyncExecutor`; `clear()` releases the lock around `finishLoading()` | `tests/AssetManagerLoadingTest.kt`, `tests/FindingAssetManagerUnloadDuringDependenciesTest.kt` |
| `com.badlogic.gdx.assets.AssetLoadingTask` | state machine | `volatile` flags and futures polled by the game thread | same two tests |
| `com.badlogic.gdx.utils.async.AsyncExecutor` / `AsyncResult` | other | wrappers over `Executors.newFixedThreadPool` and `Future` | no: delegates to the JDK (replaced by `ManualAsyncExecutor` in the AssetManager tests) |
| `com.badlogic.gdx.InputEventQueue` | queue | `synchronized` producers; `drain()` copies under the monitor, dispatches outside it | no: all shared state under the monitor; filled and drained on the main thread by `DefaultLwjgl3Input`/`DefaultLwjglInput` |
| `com.badlogic.gdx.utils.PauseableThread` | other | `Thread` subclass; plain `paused`/`exit`; `synchronized` `wait`/`notifyAll` | no: liveness of a plain flag only; unused in libGDX |
| `ModelLoader`, `g3d.particles.ParticleEffectLoader` | other | `synchronized(items)` hand-over loading thread → GL thread | no: fully locked |
| `TextureLoader` and other `AsynchronousAssetLoader`s with per-loader state | other | plain fields written in `loadAsync`, read in `loadSync`, ordered by `AssetLoadingTask`'s volatile `asyncDone`/future | no: `loadSync` needs OpenGL; the handshake is the one the AssetManager tests drive |
| `com.badlogic.gdx.graphics.g2d.PixmapPacker` | other | `synchronized` methods | no: fully locked; native pixmaps |
| `com.badlogic.gdx.utils.BufferUtils` (`unsafeBuffers`) | registry | static `synchronized` list of native buffers | no: off-heap; fully locked |
| `com.badlogic.gdx.net.NetJavaImpl` | registry | `ThreadPoolExecutor`; `synchronized` connection/listener maps | no: real HTTP, thread pool |
| `com.badlogic.gdx.input.RemoteInput` / `RemoteSender` | other | socket thread, plain input-state fields, `postRunnable`; `synchronized` socket writes | no: real socket; debugging utility without a thread-safety promise |
| `StreamUtils$OptimizedByteArrayOutputStream` | other | `synchronized toByteArray` | no: fully locked |
| `com.badlogic.gdx.utils.GdxNativesLoader` | lazy init | static `synchronized load()` | no: native libraries; fully locked |
| `Pool`, `Pools`, `Array`, `ObjectMap`, … | other | none | no: not thread-safe and not documented as such |
| `backends.lwjgl3.Lwjgl3Application` / `Lwjgl3Window` / `Lwjgl3Graphics` | other | `synchronized(runnables)` copy-then-run; `volatile` running/size fields | no: GLFW; same hand-off shape as `FrameApp` |
| `backends.headless.HeadlessApplication` | other | `synchronized(runnables)`, own loop thread | no: starts its own thread; locked hand-off |
| `backends.android.AndroidGraphics` | state machine | `volatile` pause/resume/destroy flags + `synchronized(synch)` `wait(4000)`/`notifyAll` UI ↔ GL thread | no: Android runtime; timed waits |
| `backends.android.AndroidLiveWallpaperService` (+ wallpaper graphics/app) | state machine | static and instance `synchronized` engine lifecycle | no: Android runtime |
| `backends.android.DefaultAndroidInput` | queue | `synchronized(this)` event lists and pools, UI thread → GL thread | no: Android runtime |
| `backends.android.AsynchronousSound` | other | `AtomicInteger` + `Handler` posts | no: Android runtime |
| `backends.lwjgl.LwjglApplication` / `LwjglAWTCanvas` / `LwjglAWTInput` | other | `synchronized` runnables and event lists | no: LWJGL 2 / AWT |
| `backends.iosrobovm.IOSApplication` / `DefaultIOSInput` | other | `synchronized` runnables and touch events | no: RoboVM |
| `tools.texturepacker.TexturePacker$ProgressListener` | other | `volatile cancel` | no: one volatile flag in a desktop tool |

## Results

Random scenarios: 2 threads × 2-3 operations, 1-2 before, 1 after; finding tests: one custom scenario, up to 10 000
invocations. Checker timeout 120 s. `hunt-run-class` runs `jmm`, then `sc` if `jmm` fails, then `classic` if `sc`
fails; the `classic` run of `TimerTaskTest` was started separately, as a second check of the passing `jmm` run.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| TimerTaskTest | com.badlogic.gdx.utils.Timer (+ Task, TimerThread) | schedule, cancel, isScheduled, runs; tick (timer thread); frame (main loop); 6 random × 1000 + 1 custom | PASS | not run | PASS | NO-FINDING |
| FindingTimerCancelDuringFrameTest | com.badlogic.gdx.utils.Timer (+ Task, TimerThread) | custom: schedule, tick; frame ‖ cancel, runs; runs | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingTimerCancelDuringFrameTest.cancelLaterTaskOfSameFrame | com.badlogic.gdx.utils.Timer | plain single-threaded check (not a checker) | — | — | — | FAIL as expected (F1, same-frame variant) |
| AtomicQueueTest | com.badlogic.gdx.utils.AtomicQueue | put (producer) / poll (consumer), capacity 3; 8 random × 1000 + 1 custom | not run | not run | PASS | NO-FINDING |
| AssetManagerLoadingTest | com.badlogic.gdx.assets.AssetManager (+ AssetLoadingTask) | load, update, unload, isFinished, state (main); work (loading thread); 6 random × 500 + 1 custom | PASS | TIMEOUT | TIMEOUT | NO-FINDING (partial) |
| FindingAssetManagerUnloadDuringDependenciesTest | com.badlogic.gdx.assets.AssetManager (+ AssetLoadingTask) | custom: load, update; unload, update ‖ work; isFinished | FAIL | FAIL | FAIL | BUG-SC (F2) |

Execution counts: `TimerTaskTest.jmm` 7 scenarios, 25 executions, all 7 exhausted (fewest 2); `classic` 7 × 1000
invocations, none exhausted. `AtomicQueueTest.jmm` 9 scenarios, 488 executions, all exhausted (fewest 9) — every
access is volatile or atomic, so `jmm` cannot differ from `sc` there. `AssetManagerLoadingTest` (final version,
`loopBound = 300`, `loopIterationsBeforeThreadSwitch = 100`): `classic` 7 × 500 invocations, none exhausted; `sc` and
`jmm` did not finish the first scenario in 120 s. Its first version (default loop bound 50) failed under `sc` and
`jmm` with a false hang (tool gap G1 below; `out/logs/loopbound50/`), and the first version of the AssetManager
finding test showed the same hang under `sc`/`jmm` next to the real invalid result (G1, G2); the final version fails
cleanly under all three. No `VerifyError`, no "Failed to retransform" in any log. The `sc`/`jmm` logs of the
AssetManager tests carry two warnings "Failed to get object field offset for field arg$1/arg$2" (also seen in other
repositories' logs); the clean final runs show they did not affect the result.

## Findings

### F1. `Timer.Task.cancel()` returns while the main loop has already taken the task, and the task runs afterwards — BUG-SC
- Test: `tests/FindingTimerCancelDuringFrameTest.kt`; logs
  `out/logs/com.badlogic.gdx.utils.FindingTimerCancelDuringFrameTest.{classic,sc,jmm}.log`, single-threaded variant
  `….cancelLaterTaskOfSameFrame.log`. Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (identical under all three checkers; trace from `classic`):

  | Thread 1 (main loop) | Thread 2 |
  |---|---|
  | schedule(): void | |
  | tick(): void | |
  | frame(): 1 | cancel(): void |
  | | runs(): 0 |
  | runs(): 1 | |

  `runs()` = 0 right after `cancel()` means the task had not run when `cancel()` returned; the frame then ran it
  (`frame()` = 1). Frame first would give `runs()` = 1; cancel first would give `frame()` = 0.
- Explanation (`sources/com/badlogic/gdx/utils/Timer.java`): the timer thread makes the one-shot task due, clears
  `task.timer` and posts it (`postedTasks = [task]`, `postRunnable(runPostedTasks)`, lines 152-162, 326-331). The main
  loop runs `runPostedTasks`: under the `postedTasks` lock it copies the tasks into `runTasks` and clears
  `postedTasks` (lines 316-319), then runs `runTasks` outside the lock (lines 320-323). `cancel()` takes `threadLock`,
  removes the task from `postedTasks` (line 222, `removePostedTask` lines 333-339), finds `timer == null` and resets
  the task (lines 223, 229-230). It never looks at `runTasks`, so a cancel between line 317 and line 322 is lost. The
  classic trace switches threads exactly at the start of the task's `run()`. Same root, no second thread: when task A
  and task B are due in the same frame and A's `run()` cancels B, B runs anyway — `cancelLaterTaskOfSameFrame`
  prints "B ran 1 time(s) after A cancelled it in the same frame".
- Contract: "Cancels the task. It will not be executed until it is scheduled again. This method can be called at any
  time." (`Timer.java:219`). The upstream test asserts it (`tests/gdx-tests/src/com/badlogic/gdx/tests/TimerTest.java`,
  `testCancelPosted`: "Cancelled task should not run."), and PR #7393, which introduced `postedTasks`, states the goal:
  "Code on the app thread may cancel a task that has been posted but not executed yet. It is then very confusing for
  the app to see a task `run` after it has been cancelled."
- Hardware: an interleaving bug (locks only), found by all three checkers; no jcstress needed.
- Upstream: related, not reported. PR #7393 (opened 2024-04-28, merged 2024-05-04 as `ceb57dde44`) fixed
  run-after-cancel between frames. Its description says `postedTasks` stays locked while the tasks run and names the
  copy only as an option ("we could do like the LWJGL backends … synchronizing only long enough to copy the tasks
  that will run"); the merged commit already has the copy into `runTasks`, which opens this window. In issue #7660
  (2025-07-04, a long-press task running after its cancel) the maintainer wrote: "Between the copy and running the
  tasks, some other thread could try to cancel the task, but that should not be possible in this case because the
  touch up event that cancels the task should happen on the game thread", and that for cancels from other threads
  app code would need its own checks; he also holds that on the game thread "the cancel either happens before or
  after TimerThread#runPostedTasks". So the cross-thread window is known to the maintainer but undocumented (the
  Javadoc says "at any time"), and the same-frame variant contradicts the game-thread claim. #7660 itself was traced
  to `ActorGestureListener` (multi-pointer touch up) and closed without a Timer change; `Timer.java` on `master` is
  identical to 1.14.2.
- Confidence: high that it happens (exact classic trace; the single-threaded variant is deterministic). Medium that
  the maintainers call the cross-thread case a bug (see #7660); high for the same-frame case. A fix: take the posted
  tasks one at a time under the lock (`removeIndex(0)` per task), or re-check under the lock that a task was not
  cancelled before running it.

### F2. `AssetManager.update()` reports loading finished after `unload()`, then the loading thread queues the unloaded asset's dependency — BUG-SC
- Test: `tests/FindingAssetManagerUnloadDuringDependenciesTest.kt`; logs
  `out/logs/com.badlogic.gdx.assets.FindingAssetManagerUnloadDuringDependenciesTest.{classic,sc,jmm}.log` (final
  version), first version in `out/logs/loopbound50/`. Plain-language write-up: `explanations/F2.md`,
  `stories/F2.json`.
- Scenario and results (identical under all three checkers; trace from `classic`):

  | Thread 1 (game thread) | Thread 2 (loading thread) |
  |---|---|
  | load(): void | |
  | update(): false | |
  | unload(): void | work(): true |
  | update(): true | |
  | isFinished(): false | |

  With the loading step atomic: before `unload` it would leave the task of `"b"` on top, so `update()` = false;
  after `unload` it would see the cancel flag and add nothing, so `isFinished()` = true.
- Explanation: `update()` submitted the task of `"a"` (`AssetLoadingTask.java:113-114`). The loading thread's
  `call()` reads `cancel` (volatile, line 62) = false, asks the loader for the dependencies (line 65) and removes
  duplicates (line 67) — the classic trace switches here. The game thread's `unload("a")` finds the task first on the
  stack, sets `cancel = true` and returns (`AssetManager.java:224-231`); its `update()` pops the cancelled task
  (lines 575-590) and returns `true` (line 424). Then `call()` runs `manager.injectDependencies("a", ["b"])` (line 68),
  which records `"b"` under `"a"` and pushes a task for it (`AssetManager.java:499-520`, `addTask` 545-549) without
  consulting the flag; `isFinished()` (line 449) is false, and the next `update()` loads `"b"`, whose only parent is
  gone and which nothing unloads until `clear()`. Each access is volatile or locked; the bug is the check-then-act
  gap between line 62 and line 68. For real loaders the gap is `getDependencies`, which reads and parses the asset
  file (bitmap fonts, atlases, models).
- Contract: `update()`: "@return true if all loading is finished." (`AssetManager.java:414`); `isFinished()`:
  "Returns true when all assets are loaded." (line 446); `unload()`: "Removes the asset and all its dependencies, if
  they are not used by other assets." (line 220). `AsynchronousAssetLoader.unloadAsync`'s Javadoc
  (`AsynchronousAssetLoader.java:42-51`) accepts that `loadAsync` "may still be executing" after an unload, but says
  nothing that lets the manager queue new tasks for the unloaded asset.
- Hardware: an interleaving bug, found by all three checkers; no jcstress needed.
- Upstream: not found (issue and PR search for "AssetManager unload loading", "injectDependencies",
  "AssetLoadingTask cancel"); both files on `master` are identical to 1.14.2.
- Confidence: high that the interleaving happens; medium that it is treated as a bug. The harm is small: a queued
  task after "finished" (a loading screen that stops calling `update()` leaves it queued) and one leaked dependency.
  A dependency injected just *before* `unload()` is loaded and leaked as well, without any race, because `unload()`
  cancels only the root task ("thus not a dependency", line 223); what the race adds is that `update()` has already
  reported the manager finished. A fix: re-check the parent task's `cancel` inside the `synchronized`
  `injectDependencies` and drop the injection.

## Tool gaps and limitations met

- **G1 — L32 (open remainder): a 64-iteration scan is reported as a hang under `sc` and `jmm`.** With the default
  `loopBound` 50, both AssetManager tests failed under `sc` and `jmm` with "The execution has hung": the loading
  thread was in `ObjectMap$MapIterator.findNextIndex` (`ObjectMap.java:515-516`), which scans the 64-slot key table
  of a loader map from `AssetManager.getLoader` (`AssetManager.java:345`), while the other thread had work left.
  `loopBound = 300` with `loopIterationsBeforeThreadSwitch = 100` removes it (the finding test then fails cleanly
  under all three checkers); logs of the first runs in `out/logs/loopbound50/`. The partial fix of L32 covers a long
  loop that runs alone; this one does not run alone.
- **G2 — misleading first block in those hang reports (cf. L29).** The trace-collecting replay of the hung
  execution diverged ("Non-determinism found"), and the report printed the replay's ending first, under
  "= Invalid execution results =" with an interleaving trace, and only then the original "= The execution has hung ="
  with "The execution trace is unavailable". For `AssetManagerLoadingTest` (first version) the results in that first
  block are linearizable: `load`, `update`, then `update` ×3, `work`, `work`, `state` in sequence give exactly them
  (`update` false ×3, `work` true then false, `state` "a=false b=false queued=2"). A reader who takes the first block
  for the failure sees a correctness failure that does not exist. Not reduced to a reproducer (budget); logs
  `out/logs/loopbound50/com.badlogic.gdx.assets.AssetManagerLoadingTest.{sc,jmm}.log`.
- **G3 — L26: lock-heavy code is slow under the experimental checker.** With the higher loop bound, `sc` and `jmm`
  did not finish the first scenario of `AssetManagerLoadingTest` (3 × `update` ‖ 2 × `work`: `synchronized`
  manager, `FutureTask`, map scans) in 120 s; `classic` explored all seven scenarios.

## Notes

- The real Timer thread is ended once per JVM by an exception thrown from the fake application's `postRunnable`;
  its stack trace ("Exception in thread "Timer" … Task failed: com.badlogic.gdx.utils.Timer") at the top of every
  Timer log is that set-up step, not a test failure.
- The AssetManager tests write the manager's final `executor` field with `sun.misc.Unsafe.putObject` right after
  construction (`tests/AssetManagerSupport.kt`); the replaced pool never started a thread.
- Wrong tests fixed before any run: none; the first compile failed on Kotlin's exposure rule for the
  package-private `Timer.TimerThread` type (fixed by keeping it private to the fixture).
- `AssetManagerLoadingTest` and the AssetManager finding test were run twice (default loop bound, then 300; G1); both
  sets of logs are kept.
