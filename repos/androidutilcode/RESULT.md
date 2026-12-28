# Blankj/AndroidUtilCode — github:Blankj/AndroidUtilCode@7b4caf9e5440046b3fefb63b6b6e2ead7ebaf809

Upstream sources at the pinned commit, as the brief says (the sparse clone's `HEAD` was that commit, 2024-05-11).
`lib/utilcode/src/main/java/com/blankj/utilcode/util/ThreadUtils.java` and `BusUtils.java` are copied unmodified into
`java-src/` and compiled with `bin/hunt-javac`. Both files are byte-identical in the newest release on Maven Central,
`com.blankj:utilcodex:1.31.1` (2022-10-14; sources jar compared with `cmp`), so every finding below is in that release
too. Nothing was fetched with `hunt-fetch`: the two classes use only `java.*` besides the stubbed Android API.
JDK 17. 16 of the 18 `hunt-*` calls used (1 `hunt-javac`, 4 `hunt-compile`, 7 `hunt-run-class`, 4 `hunt-run`);
no jcstress, no herd (no relaxed-memory candidate).

Stubs under `java-src/` (not upstream code):
- `android.util.Log`: no-op logger (returns 0).
- `android.os.Handler`, `android.os.Looper`: compile-only, every member throws `UnsupportedOperationException`.
  `ThreadUtils.java` uses them only in its static initializer (`HANDLER = new Handler(Looper.getMainLooper())`,
  line 39) and in `runOnUiThread`/`isMainThread`. The tests never touch the outer class `ThreadUtils`, only its
  nested classes `Task` and `SyncValue`, so neither runs. A test that reached them would fail, not run against a fake.
- `androidx.annotation.NonNull`, `Nullable`, `CallSuper`, `IntRange`: annotations.

## Scope
AndroidUtilCode is a collection of Android utility classes. Its production JVM code is the `src/main` trees of
`lib/utilcode` (135 files with its tests), `lib/subutil`, `lib/utildebug`, `lib/base`, `lib/common`, the Gradle plugins
under `plugin/` and the demo app under `feature/` (`upstream-files.txt` lists the 355 source files of the commit). The
survey grep of `GUIDE-RUN3.md` §2 over `lib/` and `plugin/` finds no relaxed accesses (`lazySet`, `VarHandle`,
`Unsafe`, field updaters) and no lock-free data structure. The files with the most building blocks are `ThreadUtils`
(32 matches), the two `BaseItemAdapter`s (only `notify*` of `RecyclerView`), `BusUtils` (19), `NotificationUtils`
(Android `notify`), `CacheDiskUtils` (9) and `UiMessageUtils` (8). Almost everything else is Android UI code, static
singletons or double-checked locking over static maps.

Three structures implement their own coordination and can be built without the Android runtime; all three were
tested:

- `ThreadUtils.Task` (state machine): the background task of all `ThreadUtils.executeBy*` methods. A pool thread runs
  it; `ThreadUtils.cancel(task)` cancels it from another thread. Its state is an `AtomicInteger` changed by
  compare-and-set in `run()` (ThreadUtils.java:1197-1258) and by a check-then-set under `synchronized (state)` in
  `cancel()` and `timeout()` (lines 1260-1292). The tests run the task directly on a Lincheck thread (what a pool
  worker does), give it a direct deliver executor through the public `setDeliver` (line 1303) instead of the default
  main-thread one (lines 1380-1390), and override `onDone()` without calling `super` (the library's version only
  removes the task from the static `TASK_POOL_MAP`, where these tasks never are, and cancels a timeout timer that is
  not set; calling it would initialise `ThreadUtils`, whose static initializer needs Android's main `Looper` and starts
  a `java.util.Timer` thread). `cancel(false)` is used: `ThreadUtils.cancel(task)` calls `cancel(true)`, which differs
  only by interrupting the runner after the state change (lines 1269-1273).
- `ThreadUtils.SyncValue` (one-shot value handoff): `AtomicBoolean` flag, plain value field, `CountDownLatch`
  (lines 1343-1378). Tested as a litmus program, because `getValue()` blocks and cannot be a Lincheck operation with a
  sequential specification.
- `BusUtils` (event bus): `ConcurrentHashMap`s of copy-on-write collections, `synchronized` blocks, reflection
  (BusUtils.java:35-38, 108-389). The README of the bus plugin calls it "一款线程安全的事件总线" ("a thread-safe event
  bus", `plugin/bus-gradle-plugin/README.md`, line 5). Its public API is static and works on one lazily created
  singleton (`LazyHolder`, lines 104-106, 456-458), whose state would leak between executions (addendum B3, defect
  L20). The tests build a fresh instance per execution through the private constructor and call, by reflection, the
  private methods the static ones delegate to (`registerBus`, `registerInner`, `unregisterInner`, `postInner`,
  `tests/Support.kt`). The bus method is registered as the bus plugin's injected `init()` does, as the upstream
  `BusUtilsTest` does through `registerBus4Test`, with thread mode `POSTING` (the method runs on the posting thread,
  lines 303-304; the other modes hand it to `ThreadUtils`' real pools or the main thread).

Each finding has a minimized custom-scenario test, and two control tests check the paths of the same classes that
are not affected (`ThreadUtilsTaskTest`, `BusUtilsTest`). Left out (details in the inventory): everything that needs
the Android runtime (`Handler`/`Looper`, `SharedPreferences`, `BroadcastReceiver`, IPC, views), the file system
(`CacheDiskUtils`), real thread pools and timers (`ThreadUtils`' pools, the timeout path of `Task`), and static
singletons and caches whose only coordination is double-checked locking around a static map.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.blankj.utilcode.util.ThreadUtils.Task` (run / cancel) | state machine | `AtomicInteger` state: CAS in `run()` (lines 1201, 1210, 1237, 1249), check-then-set under `synchronized (state)` in `cancel()` (lines 1265-1268); `volatile` `runner`, `isSchedule` | `tests/FindingTaskCancelAfterSuccessTest.kt`, `tests/FindingTaskCancelAfterFailTest.kt`, `tests/ThreadUtilsTaskTest.kt` |
| `com.blankj.utilcode.util.ThreadUtils.Task` (timeout) | state machine | `java.util.Timer` task calling `timeout()` (check-then-set under the same lock, lines 1284-1292), then `onTimeout()`/`onDone()` unconditionally (lines 1214-1222) | no: runs on a real `Timer` thread; by reading it has F1's shape (onSuccess and onTimeout) |
| `com.blankj.utilcode.util.ThreadUtils.SyncValue` | future (one-shot value) | `AtomicBoolean` CAS flag + plain `mValue` + `CountDownLatch` (lines 1343-1378) | `tests/FindingSyncValueNullTest.kt` |
| `com.blankj.utilcode.util.ThreadUtils` (`execute`, `TASK_POOL_MAP`, `cancel(ExecutorService)`) | registry | `synchronized (TASK_POOL_MAP)` check-then-put on a static `ConcurrentHashMap` (lines 941-972), static `Timer` | no: static state, real pools and `Timer`; Android `Handler` in the static initializer |
| `com.blankj.utilcode.util.ThreadUtils` (`getPoolByTypeAndPriority`) | cache | `synchronized` over a static `HashMap` of `ConcurrentHashMap`s (lines 978-996) | no: static, one lock, creates real thread pools |
| `com.blankj.utilcode.util.ThreadUtils.ThreadPoolExecutor4Util`, `LinkedBlockingQueue4Util` | pool / queue | `ThreadPoolExecutor` subclass with an `AtomicInteger` submitted count; `offer()` returns `false` to force a new thread; `volatile mPool`, plain `mCapacity` (lines 998-1108) | no: the JDK pool starts real threads |
| `com.blankj.utilcode.util.ThreadUtils.UtilsThreadFactory` | id generator | `AtomicLong` / static `AtomicInteger` counters (lines 1110-1152) | no: trivial atomics |
| `com.blankj.utilcode.util.ThreadUtils` (`getGlobalDeliver`, `sDeliver`) | lazy init | plain static field, racy lazy initialisation (lines 1380-1390) | no: static; the published `Executor` has no fields, so the race only creates a second equivalent object |
| `com.blankj.utilcode.util.BusUtils` (register / unregister / post) | event bus | `ConcurrentHashMap` + `CopyOnWriteArraySet`/`CopyOnWriteArrayList`, `synchronized (mClassName_BusesMap)`, tag recording after the lock (lines 108-156, 192-221, 308-327), `Method.invoke` | `tests/FindingBusRegisterPostTest.kt`, `tests/BusUtilsTest.kt` |
| `com.blankj.utilcode.util.BusUtils` (sticky events) | event bus | `synchronized (mClassName_Tag_Arg4StickyMap)` around a map of `ConcurrentHashMap`s (lines 158-190, 347-389) | no: budget; by reading, F3's window also hides sticky events from the second object (line 175); `postSticky` racing with `register` can deliver a sticky event twice, as greenrobot EventBus, which the README says it follows ("使用方式和 EventBus 一致") |
| `com.blankj.utilcode.util.BusUtils.BusInfo.method` | lazy init | plain field set on first post (lines 228-234) | no: a racy but idempotent lookup that publishes a JDK `java.lang.reflect.Method` |
| `com.blankj.utilcode.util.CacheMemoryUtils` (`getInstance`) | registry | double-checked locking over a static `HashMap` read without the lock (lines 54-66) | no: static; a `null` from the racy read falls back to the locked path, and the instance's fields are final |
| `com.blankj.utilcode.util.CacheMemoryUtils` (put / get / remove) | cache | delegates to `androidx.collection.LruCache` (`synchronized`) | no: no own coordination |
| `com.blankj.utilcode.util.CacheDiskUtils` (`getInstance`) | registry | double-checked locking over a static `HashMap` (lines 128-143) | no: static, as `CacheMemoryUtils` |
| `com.blankj.utilcode.util.CacheDiskUtils` (`getDiskCacheManager`) | lazy init | plain non-volatile field, no lock (lines 155-168); `DiskCacheManager` has only final fields | no: file system, and the manager starts a thread in its constructor; by reading two threads can create two managers with separate counters |
| `com.blankj.utilcode.util.CacheDiskUtils.DiskCacheManager` | cache | `AtomicLong`/`AtomicInteger` size and count, `Collections.synchronizedMap`, an init thread joined by `wait2InitOk` (lines 650-807) | no: file system, real thread |
| `com.blankj.utilcode.util.CacheDoubleUtils` (`getInstance`) | registry | double-checked locking over a static `HashMap` (lines 48-62) | no: static, as `CacheMemoryUtils` |
| `com.blankj.utilcode.util.SPUtils` (`getInstance`) | registry | double-checked locking over a static `HashMap` (lines 64-77) | no: Android `SharedPreferences` |
| `com.blankj.utilcode.util.UiMessageUtils` | listeners | `synchronized` lists and a `SparseArray`, `Handler` of the main `Looper` (lines 27-191) | no: Android `Handler`/`Looper`, main thread |
| `com.blankj.utilcode.util.UtilsActivityLifecycleImpl` | listeners | `CopyOnWriteArrayList` + `ConcurrentHashMap` (lines 37-38, 106) | no: Android activity callbacks; delegates to JDK concurrent collections |
| `com.blankj.utilcode.util.NetworkUtils.NetworkChangedReceiver` | listeners | plain `HashSet` changed on the main thread through `runOnUiThread`, read by `isRegistered` from any thread (lines 874-925) | no: Android `BroadcastReceiver`, main thread |
| `com.blankj.utilcode.util.MessengerUtils` | registry | static `ConcurrentHashMap` and plain `HashMap`, plain static `sLocalClient` (lines 42-71) | no: Android IPC (`Messenger`, `Service`) |
| `com.blankj.utilcode.util.ApiUtils` | registry / lazy init | `ConcurrentHashMap` + `synchronized (apiClass)` double-check over a plain `HashMap` filled by the injected `init()` (lines 28-101) | no: static singleton; reflection `newInstance` |
| `com.blankj.utilcode.util.DebouncingUtils` | rate limiter | get-then-put on a static `ConcurrentHashMap`, `SystemClock` (lines 59-74) | no: static, Android clock; by reading two concurrent `isValid` calls for one key can both pass, but it debounces UI clicks on the main thread |
| `com.blankj.utilcode.util.DeviceUtils` (`getUniqueDeviceId`) | lazy init | `volatile` static double-checked locking (lines 447-514) | no: correct volatile pattern; Android `Settings`/`SharedPreferences` |
| `com.blankj.utilcode.util.GsonUtils` (`getGson`) | lazy init | get-then-put on a static `ConcurrentHashMap` (lines 70-81) | no: static; a race only builds a second equivalent `Gson` |
| `com.blankj.utilcode.util.LogUtils` | other (file logger) | static single-thread executor for file writes (lines 104, 223, 572), static config | no: file I/O, static |
| `com.blankj.subutil.util.http.HttpUtils` (`getInstance`) | lazy init | non-volatile static field, `synchronized` without a second check (lines 43-56) | no: static, trivial (a race replaces the instance) |
| `com.blankj.subutil.util.http.ExecutorFactory` | pool | static `ThreadPoolExecutor` and a main-thread `Handler` executor (lines 19-39) | no: JDK pool, Android `Handler` |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails. Checker timeout 120 s
(150 s for the explicit `classic` runs). The BusUtils tests run with
`HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` (see tool gap G1).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingTaskCancelAfterSuccessTest | com.blankj.utilcode.util.ThreadUtils.Task | run() ‖ cancel(false); post: callbacks() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingTaskCancelAfterFailTest | com.blankj.utilcode.util.ThreadUtils.Task | run() with a throwing doInBackground ‖ cancel(false); post: callbacks() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ThreadUtilsTaskTest | com.blankj.utilcode.util.ThreadUtils.Task | 4 control scenarios: cancel ‖ cancel; run, then cancel ‖ cancel; cancel, then run ‖ cancel; run ‖ isDone, isCanceled | PASS | not run | PASS | NO-FINDING |
| FindingSyncValueNullTest | com.blankj.utilcode.util.ThreadUtils.SyncValue | litmus: setValue("v") ‖ getValue() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingBusRegisterPostTest | com.blankj.utilcode.util.BusUtils | register(a) ‖ register(b); post(TAG) | FAIL | FAIL (CRASH without the flag) | FAIL (CRASH without the flag) | BUG-SC (F3) |
| BusUtilsTest | com.blankj.utilcode.util.BusUtils | 2 control scenarios once the class is known: register(a) ‖ register(b); post; unregister(a) ‖ post; post: post | PASS | not run | PASS | NO-FINDING |
| ToolGapReflectionInflationTest | checker (reflection inflation during exploration) | writer ‖ reader, each with one Method.invoke | not run | PASS (does not reproduce G1) | not run | TOOL-GAP attempt (G1) |

Details:
- `FindingTaskCancelAfterSuccessTest` (`out/logs/FindingTaskCancelAfterSuccessTest.{jmm,sc,classic}.log`): all three
  report `callbacks(): onSuccess=1 onFail=0 onCancel=1 onDone=2`. Classic: `cancel` reads `NEW` (line 1266), the
  whole `run()` completes, then `cancel` writes `CANCELLED` (line 1267). `sc`/`jmm`: `cancel` reads `RUNNING` (the
  value of the first CAS, line 1210) and writes `CANCELLED` after the second CAS (line 1237).
- `FindingTaskCancelAfterFailTest`: all three report `onSuccess=0 onFail=1 onCancel=1 onDone=2`, with the same
  interleavings.
- `ThreadUtilsTaskTest`: `jmm` explored the 4 scenarios exhaustively in 13 executions (1 in the scenarios whose
  parallel part writes nothing); `classic` exhausted them in 3910 invocations.
- `FindingSyncValueNullTest`: `sc` exhausted 47 executions, `{v=42, null=5}`; `jmm` exhausted 49, `{v=44, null=5}`;
  `classic` reports the interleaving: `setValue`'s CAS (line 1350), then `getValue` sees the flag (line 1357) and
  returns `null` (line 1364).
- `FindingBusRegisterPostTest`: `post(): ` (the empty string: no receiver reached) after `registerB(): void` on the same
  thread, under all three checkers. The first run, with the JVM's default reflection settings, failed under `classic`
  the same way and crashed under `sc` and `jmm` (G1; logs kept as
  `out/logs/FindingBusRegisterPostTest.{sc,jmm}.default-inflation.log`). The rerun with the flag overwrote
  `FindingBusRegisterPostTest.{jmm,sc,classic}.log`.
- `BusUtilsTest`: `jmm` exhausted both scenarios in 8 executions; `classic` ran 5000 invocations per scenario (not
  exhausted), 124 s.

## Findings
### F1. ThreadUtils.Task: cancel() racing with the end of run() delivers onCancel and onSuccess (or onFail) — BUG-SC
- Tests: `tests/FindingTaskCancelAfterSuccessTest.kt`, `tests/FindingTaskCancelAfterFailTest.kt`; logs
  `out/logs/FindingTaskCancelAfter{Success,Fail}Test.{classic,sc,jmm}.log`; explanation `explanations/F1.md`, story
  `stories/F1.json`.
- Scenario and observed results (classic report):
  ```
  | run(): void                                           | cancel(): void |
  | callbacks(): onSuccess=1 onFail=0 onCancel=1 onDone=2 |                |
  ```
  Sequentially only `onSuccess=1 onFail=0 onCancel=0 onDone=1` (run first) or `onSuccess=0 onFail=0 onCancel=1
  onDone=1` (cancel first) is possible.
- Explanation: `cancel(boolean)` checks `state.get() > RUNNING` (ThreadUtils.java:1266) and writes
  `state.set(CANCELLED)` (line 1267) inside `synchronized (state)`. `run()` never takes that lock: it changes the
  state with `state.compareAndSet(NEW, RUNNING)` (line 1210) and `state.compareAndSet(RUNNING, COMPLETING)` (line
  1237; `RUNNING, EXCEPTIONAL` on line 1249 when `doInBackground` throws). Both CASes can land between cancel's check
  and its write, so both threads believe they won: `run()` delivers `onSuccess`+`onDone` (lines 1238-1244), `cancel()`
  overwrites `COMPLETING` and delivers `onCancel`+`onDone` (lines 1275-1281). All accesses are volatile/CAS or locked,
  so this is an interleaving bug, not a memory-model effect.
- Contract: no Javadoc on the callbacks. The state machine is the contract: distinct terminal states (lines
  1170-1176), each callback delivered only after a successful state change, and a lock in `cancel()` that exists to
  make its check-then-set atomic. The upstream test `ThreadUtilsTest.cancelPoolTask`
  (`lib/utilcode/src/test/java/com/blankj/utilcode/util/ThreadUtilsTest.java`, lines 369-402) cancels a pool's tasks
  while they run and counts a `CountDownLatch(count)` down once in each of `onSuccess`, `onCancel` and `onFail`, so it
  assumes one callback per task. After the race `isCanceled()` (line 1296) is `true` for a task whose `onSuccess` ran.
- Hardware: not needed (plain interleaving; classic reproduces it).
- Upstream: not found. Issue search (`ThreadUtils cancel`, `onCancel onSuccess`) shows #1339 (a cancelled scheduled
  task cannot be restarted) and #714 (an ANR in `cancel`), neither about this race. Present in release 1.31.1.
- Confidence: high for the behaviour (all three checkers, minimal scenario). Medium-high for the contract (implicit
  in the state machine and the library's own test, not written down). In an app the window is narrow: the cancelling
  thread must lose the CPU between lines 1266 and 1267 while the task finishes. Real-thread repetition was not tried.

### F2. ThreadUtils.SyncValue: getValue() returns null while setValue(v) runs — BUG-SC
- Test: `tests/FindingSyncValueNullTest.kt`; logs `out/logs/FindingSyncValueNullTest.{classic,sc,jmm}.log`;
  explanation `explanations/F2.md`, story `stories/F2.json`.
- Scenario and observed results: one thread `setValue("v")`, another `getValue()`; `getValue()` returned `null` in 5
  of 47 (`sc`) and 5 of 49 (`jmm`) executions; classic: `getValue() returned null while setValue("v") ran`.
- Explanation: `setValue` claims the flag with `mFlag.compareAndSet(false, true)` (line 1350) and stores
  `mValue = value` (plain, line 1351) only afterwards, then counts the latch down (line 1352). `getValue` skips
  `mLatch.await()` whenever `mFlag.get()` is `true` (line 1357) and returns `mValue` at once (line 1364). Between
  lines 1350 and 1351 the flag is set and the value is not. The timed `getValue(timeout, unit, defaultValue)` has the
  same shortcut (lines 1368, 1376). (Under the relaxed model the shortcut would also lack a happens-before edge to the
  value; the interleaving already breaks it.)
- Contract: no Javadoc. The class exists to hand a value between threads: the blocking `getValue()` waits on a latch
  that `setValue` counts down after storing the value, so it promises the stored value; the flag is an
  optimisation of that wait.
- Hardware: not needed (plain interleaving).
- Upstream: not found (issue search `SyncValue`: one unrelated hit, #1328). `SyncValue` is public API; nothing in
  the repository uses it. Present in release 1.31.1.
- Confidence: high for the behaviour; medium-high for the contract (evident from the code, not documented).

### F3. BusUtils: a post() after register(b) misses b while the class's first register() is still recording it — BUG-SC
- Test: `tests/FindingBusRegisterPostTest.kt` (run with `-Dsun.reflect.inflationThreshold=2147483647`); logs
  `out/logs/FindingBusRegisterPostTest.{classic,sc,jmm}.log`; explanation `explanations/F3.md`, story
  `stories/F3.json`.
- Scenario and observed results (all three checkers):
  ```
  | registerA(): void | registerB(): void |
  |                   | post():           |
  ```
  `post()` returns the receivers it reached: the empty string. Sequentially `registerB` precedes `post`, so `post`
  returns `b` or `a,b`.
- Explanation: `registerInner` adds the object to its class's set under `synchronized (mClassName_BusesMap)`
  (BusUtils.java:113-126); only the thread that created the set (`isNeedRecordTags`, line 118) then calls
  `recordTags` (line 128), after the lock, which adds the class name to `busInfo.subClassNames` (line 145). `post`
  finds objects only through `subClassNames` (`realInvokeMethod`, lines 311-321). A second `register` of the same
  class in between adds its object, records nothing and returns; a `post` from it then finds no class and calls
  nobody. Accesses are `ConcurrentHashMap`, copy-on-write collections and monitors: an interleaving bug.
- Contract: `plugin/bus-gradle-plugin/README.md`, line 5: "它也是一款线程安全的事件总线" ("it is also a thread-safe event
  bus"); its example registers and then posts, `BusUtils.post(TAG_NO_PARAM);// noParamFun() will receive` (line 103).
- Hardware: not needed (plain interleaving).
- Upstream: not found (issue search `BusUtils register`: reports of "The bus of tag <…> is not exists", which is a
  plugin set-up problem, and #990, the request for subclass support that `subClassNames` implements). Present in
  release 1.31.1.
- Confidence: high for the behaviour (all three checkers on the unmodified class, through reflection on its private
  methods; the control `BusUtilsTest` passes once the class is known). The window opens only on the first
  registration of a class and needs a second object of that class to register and post from another thread during
  it; Android apps usually register on the main thread.

## Tool gaps and limitations met
### G1. sc/jmm crash when JDK reflection inflates an accessor during a replayed execution (state that survives executions, L20)
- Effect: crash. The first run of `FindingBusRegisterPostTest` (default JVM settings) ended under `sc` and `jmm` with
  `[ERROR] Check failed.` at `EventStructure.addObjectAllocationEvent(EventStructure.kt:1405)` (the replayed event is
  not an allocation), raised from `jdk.internal.reflect.MethodAccessorGenerator.generate` under `Method.invoke` in
  `BusReflect.post`, followed by `Expected to replay event with label [1, 91] Read^rsp(BusUtils@5::mTag_BusInfoListMap,
  8) but got ActorLabel(...)` and "Wow! You've caught a bug in Lincheck."
  (`out/logs/FindingBusRegisterPostTest.{sc,jmm}.default-inflation.log`). `classic` was not affected.
- Cause, as far as it was traced: on JDK 17 `Method.invoke` uses a native accessor for the first 15 calls of a method
  and then generates an accessor class; the call counter lives in the `NativeMethodAccessorImpl` shared by every copy
  of the `Method` and survives from one explored execution to the next. The execution that makes the 16th call
  allocates objects that the replayed prefix does not have. This is state that outlives an execution, as in L20
  (open). No reproducer: `tests/ToolGapReflectionInflationTest.kt` passes under `sc` in two variants (v1: the 16th
  call in the first execution, 1000 executions, `ToolGapReflectionInflationTest.sc.v1-first-execution.log`; v2: two
  calls per execution, so the 16th falls into the 8th of 17 executions, exhaustive, `ToolGapReflectionInflationTest.sc.log`).
  So the trigger is narrower than "the 16th call falls into a later execution".
- Workaround: `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` keeps the native accessor. With it `sc`
  and `jmm` run `FindingBusRegisterPostTest` and `BusUtilsTest` to the end (the bug, and a pass).

### Other limitations
- `[WARN] Failed to get object field offset for field arg$N` in several logs: the captured variables of Kotlin
  lambdas (as in other repositories), with no visible effect.
- `ThreadUtilsTaskTest` and `BusUtilsTest` have few `jmm` executions (13 and 8). The scenarios are small and every
  access is volatile, atomic or locked; the `classic` runs of both pass too (3910 invocations exhaustive; 10000
  invocations).

## Notes
- The brief says the code is not published; it is (`com.blankj:utilcodex` on Maven Central, newest 1.31.1). The
  brief's instruction (upstream at the pinned commit) was followed, and the two tested files were compared with the
  release's sources jar: identical.
- No relaxed-memory candidate: the repository has no relaxed accesses and no lock-free structure; all three findings
  are plain interleaving bugs that `classic` reproduces.
- After the last compile, the header comment of `tests/ToolGapReflectionInflationTest.kt` was rewritten and one line
  reference in a comment of `tests/Support.kt` was corrected (comments only).
- `upstream/` was deleted after the work; `upstream-files.txt` lists the 355 source files of the commit.
  `upstream-dl/` holds the upstream test files and README read for the contracts, and the 1.31.1 sources jar.
