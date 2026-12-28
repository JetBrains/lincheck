# airbnb/lottie-android — com.airbnb.android:lottie:6.7.1

The newest release on Maven Central on 2026-12-12 (tag `v6.7.1`, commit `c8addcb776f6cd940abaf55ae6b471e55b626eb9`;
the sources jar's `LottieTask.java` is identical to the tag's).
The AAR was downloaded with `curl` (URLs in `coordinates.txt`); its `classes.jar` is `lib/lottie-6.7.1.jar` and the
sources jar is unpacked into `sources/`.
The class under test, `com.airbnb.lottie.LottieTask`, needs no library dependency at run time,
so the POM's dependencies (`androidx.appcompat:appcompat:1.6.1`, `com.squareup.okio:okio:1.17.6`) were not fetched.
Android's `Looper`, `Handler` and `Log` are replaced by fakes under `java-src/` (see Notes).
JDK 17. 4 `hunt-*` calls: 1 `hunt-javac`, 1 compile, 2 `hunt-run-class` (each ran `jmm`, `sc` and `classic`).
No jcstress, no herd: the candidate is a plain interleaving.

## Scope
The production JVM code of the repository is the `lottie` module (215 Java files in the 6.7.1 sources jar) and the
`lottie-compose` module (14 Kotlin files, 6.7.1 sources jar read for the survey only);
the sample apps, the snapshot tests and the issue repro app are out of scope.
The survey grep of `GUIDE-RUN3.md` §2 matches 23 Java files and one Kotlin file. There are no relaxed accesses
(the only `Unsafe` match is a comment in the vendored moshi `LinkedHashTreeMap`), no lock-free structure and no
vendored copy of a structure of the earlier runs. Most matches are not concurrency at all: the animators'
`notifyStart`/`notifyEnd` listener calls and the keyframe animations' `notifyListeners` run on the main thread
(`@MainThread`). A second grep for `Executor`, `Thread`, `Handler`, `Looper`, `ThreadLocal` and mutable static fields
found the rest of the inventory.

Lottie's threading model is simple: compositions are loaded on `LottieTask.EXECUTOR` (a cached thread pool) and
everything else runs on the main thread, except the optional "async updates" of `LottieDrawable`, which hand the
progress update to a background thread under a `Semaphore`.
The one class with its own cross-thread coordination that can be built without an Android runtime is
`LottieTask`, Lottie's future with listener sets: a volatile result, `synchronized` add/remove/notify methods,
and notification through a `Handler` of the main `Looper`. It was tested with two litmus tests: three threads
(worker, main thread, background thread that adds a listener) for the success and the failure path, and the
minimized finding test.

Left out (reasons in the inventory): `LottieCompositionFactory`'s task cache (static state, no thread-safety promise;
by reading it is the path through which F1 reaches apps), `LottieDrawable`'s async updates (an Android `Drawable`;
the coordination is a JDK `Semaphore`), the textbook double-checked locking in `L`, the file-based `NetworkCache`,
and the `lottie-compose` classes, which delegate to Compose and kotlinx.coroutines primitives.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.airbnb.lottie.LottieTask` | future / listeners | `volatile result` set once by the executor's worker (LottieTask.java:55, 81-87); `synchronized` `addListener`/`removeListener`/`addFailureListener`/`removeFailureListener` and `notifySuccessListeners`/`notifyFailureListeners` over two `LinkedHashSet`s (lines 51-52, 94-140, 169-190); notification posted to a `Handler` of the main `Looper` unless already on the main thread (lines 53, 147-154) | `tests/LottieTaskListenerTest.kt`, `tests/FindingLottieTaskDoubleNotificationTest.kt` (F1) |
| `com.airbnb.lottie.LottieTask.LottieFutureTask` | future | `FutureTask` subclass; `done()` calls `setResult` and clears a plain `lottieTask` field (lines 192-233) | covered: it runs inside the LottieTask tests (the test's executor runs it on the worker thread) |
| `com.airbnb.lottie.LottieCompositionFactory` (`taskCache`, `taskIdleListeners`) | registry | static plain `HashMap` of in-flight tasks with check-then-act `containsKey`/`get`/`put`, entries removed by a `LottieTask` listener, `AtomicBoolean resultAlreadyCalled` (LottieCompositionFactory.java:67-68, 775-822) | no: static state (Lincheck L20), no thread-safety promise; its own comment admits a race (lines 808-812). By reading, its reuse of an in-flight task (line 783) is the app-level path to F1 |
| `com.airbnb.lottie.model.LottieCompositionCache` | cache | static singleton over `androidx.collection.LruCache` (LottieCompositionCache.java:13-19) | no: delegates to `LruCache`, which synchronizes itself; static |
| `com.airbnb.lottie.L` (`networkFetcher`, `networkCache`) | lazy init | static `volatile` fields + `synchronized` double-checked locking (L.java:34-35, 102-132); plain static configuration fields (`fetcher`, `cacheProvider`, `traceEnabled`, lines 26-32) | no: textbook-correct double-checked locking on a volatile field; static; the setters are configuration for `Lottie.initialize` |
| `com.airbnb.lottie.LottieDrawable` (async updates) | other (draw / update hand-off) | `Semaphore(1) setProgressDrawLock` between `draw` and `updateProgressRunnable` on a static `ThreadPoolExecutor` (LottieDrawable.java:213, 227-255, 731-780); plain `isDirty`, `lastDrawnProgress`; main-thread `Handler` for `invalidateSelf` (lines 241-251, 676) | no: Android `Drawable`, `Canvas`, `ValueAnimator`; the shared fields are accessed under a JDK `Semaphore` |
| `com.airbnb.lottie.parser.KeyframeParser` (`pathInterpolatorCache`) | cache | static `SparseArrayCompat<WeakReference<Interpolator>>` under `synchronized (KeyframeParser.class)` (KeyframeParser.java:30, 48-69) | no: static, one monitor, weak references (GC), Android `Interpolator` |
| `com.airbnb.lottie.manager.ImageAssetManager` | cache | `synchronized` on a static lock around bitmap updates (ImageAssetManager.java:24, 161) | no: one monitor; Android `Bitmap` and `Context` |
| `com.airbnb.lottie.network.NetworkCache`, `NetworkFetcher` | cache | files in the app's cache directory, temp file then rename; `@WorkerThread` | no: file system and network |
| `com.airbnb.lottie.utils.LottieThreadFactory` | id generator | `AtomicInteger` pool and thread numbers (LottieThreadFactory.java:7-9) | no: delegates to `AtomicInteger` |
| `com.airbnb.lottie.utils.Logger` | other | plain static `INSTANCE`, replaced by `Lottie.initialize` (Logger.java:11-15) | no: configuration at start-up |
| `com.airbnb.lottie.utils.Utils` | other | static `ThreadLocal` scratch `Path`/`PathMeasure`/arrays (Utils.java:41-69) | no: thread confinement; Android graphics |
| `com.airbnb.lottie.LottieAnimationView` | other | main thread only (`@MainThread`), weak success/failure listeners on a `LottieTask` (LottieAnimationView.java:77-118, 634-652) | no: Android `View`; its task listeners are `LottieTask`'s (F1) |
| `com.airbnb.lottie.compose.LottieCompositionResultImpl` (lottie-compose) | future | `@Synchronized` `complete`/`completeExceptionally` over Compose snapshot state and a `CompletableDeferred` (LottieCompositionResult.kt:92-127) | no: separate artifact; needs the Compose runtime; one monitor |
| `com.airbnb.lottie.compose.LottieRetrySignal` (lottie-compose) | other | kotlinx `Channel(1, DROP_OLDEST)` + snapshot state (LottieRetrySignal.kt:32-48) | no: delegates to `Channel` |
| `com.airbnb.lottie.compose.LottieAnimatable` implementation (lottie-compose) | state machine | Compose `MutatorMutex` (LottieAnimatable.kt:210-254) | no: delegates to `MutatorMutex`; Compose |

## Results
Checker timeout 120 s. Litmus tests: up to 20000 executions per exploration under `sc`/`jmm`; under `classic`,
2000 invocations for the control and 10000 (finding test) or 5000 per path (listener test) for the scenario under
test. `hunt-run-class` ran `jmm`, then `sc` because `jmm` failed, then `classic` because `sc` failed.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LottieTaskListenerTest | com.airbnb.lottie.LottieTask | litmus: worker completes the task (success, then failure path) while the main thread adds listener A and a background thread adds listener B; then the main loop runs the posted messages; outcome 10 * calls(A) + calls(B), 11 expected | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingLottieTaskDoubleNotificationTest | com.airbnb.lottie.LottieTask | litmus: main thread `addListener` while the worker completes the task; then the main loop runs the posted messages; control: listener added before the worker starts | FAIL | FAIL | FAIL | BUG-SC (F1) |

Details. `LottieTaskListenerTest`: both explorations are exhaustive with 9 executions under `sc` and under `jmm`, the
same histogram for the success and the failure path: `11=3, 12=1, 21=2, 22=3`. No execution loses a notification
(no 0 count), so the monitor works; every count of 2 is a double call. `classic` finds `12` on both paths, with a
trace. `FindingLottieTaskDoubleNotificationTest`: control exhaustive with 1 execution (count 1) under both models;
the scenario exhaustive with 2 executions, counts `1=1, 2=1`, under both models. `classic` passes the control in 2000
invocations and finds the count 2 with a trace.

## Findings

### F1. LottieTask calls a listener twice when the main thread adds it after the worker set the result but before the posted notification ran — BUG-SC
- Test: `tests/FindingLottieTaskDoubleNotificationTest.kt` (minimized; uses `tests/LottieTaskSupport.kt`), also shown by
  `tests/LottieTaskListenerTest.kt` for listeners added on a background thread and for failure listeners.
  Logs: `out/logs/FindingLottieTaskDoubleNotificationTest.{classic,sc,jmm}.log`, `out/logs/LottieTaskListenerTest.*.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results. The main thread creates a task whose callable runs on the test's executor; the worker thread
  runs it (`LottieFutureTask.run()` → `done()` → `setResult`); meanwhile the main thread calls `addListener(l)`;
  after the worker is joined, the main thread runs its posted messages, as Android's main loop does.

  | calls of `l` | sc (2 executions, exhaustive) | jmm (2 executions, exhaustive) | classic |
  |---|---|---|---|
  | 1 (expected) | 1 | 1 | — |
  | 2 | 1 | 1 | found (trace in the log) |

  Control: listener added before the worker starts: 1 call only (sc, jmm: 1 execution, exhaustive; classic: 2000
  invocations).
- Explanation. The classic trace: the worker runs `setResult` (LottieTask.java:81-87): reads `result == null`
  (line 82), stores the result in the volatile `result` (line 85), finds it is not on the main looper (line 149) and
  posts `notifyListenersInternal` (line 152). The main thread then runs `addListener` (lines 94-102) under the task's
  monitor: it reads the result (line 95), calls `l.onResult` (line 97) and adds `l` to `successListeners` (line 100).
  The main loop then runs the posted message: `notifyListenersInternal` reads the result (line 158) and
  `notifySuccessListeners` copies the set, now containing `l`, and calls it again (lines 172-174). The monitor orders
  the two calls but does not prevent the second; nothing records that `l` already received the result.
  `addFailureListener`/`notifyFailureListeners` (lines 121-129, 178-190) have the same shape; the listener test shows
  the same counts for failure listeners and for a listener added on a background thread (where the first call runs
  on that thread and the second on the main thread). All accesses are volatile or under the monitor; the outcome
  needs only a plain interleaving, so `sc` and `jmm` agree.
- How it reaches apps (by reading, not executed): `LottieCompositionFactory.cache` returns the in-flight task from
  its static `taskCache` (LottieCompositionFactory.java:782-784) and removes it only in a listener (lines 795-801),
  which runs in the posted notification. So a second request for the same URL, asset or cache key made on the main
  thread after the worker finished, but before the main loop ran the notification, gets the finished task, and a
  listener added to it is called twice. This is checked even when the composition is already in
  `LottieCompositionCache` (line 782 overrides line 780). `LottieAnimationView.setCompositionTask` then calls
  `setComposition` twice (LottieAnimationView.java:643-644, 87-92); the second call returns early except that it
  calls `playAnimation()` again when `autoPlay` is set (lines 667-670). User listeners are called twice; issue #2449
  shows the consequence for a listener that resumes a coroutine: `IllegalStateException: Already resumed`.
  lottie-compose's own wrapper guards against it (`if (!cont.isCompleted)`, rememberLottieComposition.kt:227-233).
- Contract: "Add a task listener. If the task has completed, the listener will be called synchronously"
  (LottieTask.java:90) and "A task will produce a single result or a single failure" (LottieTask.java:27).
  Upstream accepted the double call as a bug: issue #2449 ("LottieTask listener triggers twice if a cached url is
  retrieved a second time", closed) was fixed by PR #2470 ("Call LottieTask listeners synchronously when already on the
  main thread", merged 2024-02-27, in 6.4.0 and later), whose description says the listener "was called synchronously
  in addListener because it was already done and then because of the post, it was called again". That fix covers only
  a result set on the main thread (the branch at line 149); a result set by the executor's worker still goes through
  the post.
- Hardware: not applicable (plain interleaving; no access mode involved).
- Upstream: #2449 and #2470 as above; no issue or pull request about the remaining worker-thread case found
  (GitHub issue search for "twice", "LottieTask", "listener" after 2024-02-27). The default branch at the pinned commit
  `05ea92e90381eb8a8ae06855ea2b74f322bebbec` (= `master` on 2026-12-12, after PR #2685 "per-window UI thread") keeps the
  same logic with a per-task `uiHandler`: `setResult` lines 93-99, `addListener` lines 106-114, the post at line 164,
  `notifySuccessListeners` at line 181.
- Confidence: high that the double call happens on the unmodified class (all three checkers, control passes; the
  `classic` trace matches the source line by line). Medium for the practical impact: the window lasts from the
  worker's `setResult` until the main loop runs the posted message, and it needs a listener added on the main thread
  (or any thread) in between; the app-level path through `LottieCompositionFactory` is from reading. The test replaces
  Android's main `Looper`/`Handler` by a FIFO queue drained by the test's main thread (see Notes).

## Tool gaps and limitations met
- None new. The `sc`/`jmm`/`classic` logs contain `[WARN] Failed to get object field offset for field arg$1/arg$2`
  for the captured fields of lambdas (Lottie's `this::notifyListenersInternal`, the test's executor and listeners);
  as in earlier runs it is harmless here: the fields are final and written before the lambda is published.
- The `sc`/`jmm` explorations are small (1, 2 and 9 executions) because the only racing accesses are the volatile
  `result` and the task's monitor; all explorations report `exhausted=true` with the executions counted above.

## Notes
- Fakes (`java-src/`, compiled with `bin/hunt-javac` into `lib/local-src.jar`; not Android's implementation):
  - `android.os.Looper`: `getMainLooper()`, `myLooper()` and two test hooks. The main looper is a FIFO message queue
    (`synchronized` `ArrayDeque`) owned by the thread that called `prepareMainLooperForTest()`; only that thread runs
    the messages (`runPendingForTest()`), one at a time and in order, as Android's main loop does. `myLooper()`
    returns the main looper on the main thread and `null` elsewhere; no other test thread has a looper.
    The main looper is a static field written at the start of every execution, before any read.
  - `android.os.Handler`: `Handler(Looper)`, `post(Runnable)` (appends to the looper's queue from any thread),
    `getLooper()`.
  - `android.util.Log`: `d`/`w` print to standard error (used only by `LogcatLogger` when a failure has no listener).
  The behaviour the finding depends on — a background thread's `post` is run later by the main thread, after the
  main thread's current work — is Android's documented `Handler` semantics.
- `LottieTask.EXECUTOR` is a public static field that its Javadoc allows to be replaced for tests
  (LottieTask.java:33-41). The test loads `LottieTask` with `-Dlottie.testing.directExecutor=true` semantics
  (`System.setProperty` before class initialisation, so no thread pool is created) and sets `EXECUTOR` in every
  execution to an executor that keeps the `LottieFutureTask`, which the test then runs on its own worker thread.
- Every test class runs its control scenario once outside the checkers (class loading and lambda linking).
- `upstream-dl/` holds the downloaded AAR, POM and sources jars, the lottie-compose sources jar, and `LottieTask.java`
  at the v6.7.1 tag and at the pinned commit (for the comparison above); it is not committed.
