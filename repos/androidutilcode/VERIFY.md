# Verification — Blankj/AndroidUtilCode (`ThreadUtils.java`, `BusUtils.java` @ 7b4caf9e = `com.blankj:utilcodex:1.31.1`)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ThreadUtils.Task`: `cancel()` racing with the end of `run()` delivers `onCancel` and `onSuccess`/`onFail`, `onDone` twice (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 1197–1301; `classic` re-run FAIL (same interleaving); deliver stub irrelevant (callbacks are posted unconditionally); README entry for `cancel`; upstream issues |
| F2 `ThreadUtils.SyncValue`: blocking `getValue()` returns `null` while `setValue(v)` runs (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 1343–1378; `classic` re-run FAIL; no user of the class (code search); upstream issues |
| F3 `BusUtils`: `post()` after `register(b)` returned misses `b` while the class's first `register()` is still recording it (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 108–156, 308–327; `classic` re-run FAIL, trace shows `subClassNames` empty and the library's own "was not registered before" log; reflection in the test only reaches the private methods the static API calls; README quote; upstream issues |
| G1 sc/jmm crash when JDK reflection inflates a `Method` accessor (tool gap) | genuine Lincheck defect, reduced | new reproducer `tests/ToolGapReflectionInflationMinTest.kt`: FAIL (checker exceptions in the program's threads) without the flag, PASS with `-Dsun.reflect.inflationThreshold=2147483647`; one earlier case hung |

The tested files are byte-identical to the 1.31.1 sources jar (`cmp`), whose SHA-1 matches Maven Central
(`57a3dd6d…`); the pinned commit is still the head of `master` (2024-05-11).

## Stubs

`java-src/android/util/Log.java` (no-op, returns 0), `android/os/Handler.java` and `Looper.java` (every member throws),
`androidx/annotation/*` (annotations).

- `Log`: every call site in the two files ignores the return value and only logs (`ThreadUtils.java` 909, 945, 1069,
  1138, 1158, 1163, 1204; `BusUtils.java` 121, 171, 198, 212, 214, 319, 350, 374). No control flow depends on it.
- `Handler`/`Looper` are used only by the outer class `ThreadUtils` (static initializer line 39, `isMainThread` 61,
  `runOnUiThread` 68–74, `runOnUiThreadDelayed`). The tests never initialise the outer class: `Task` and `SyncValue`
  are static nested classes, the tests set the deliver through the public `Task.setDeliver` (line 1303) so
  `getGlobalDeliver()` (1380–1390) is never reached, and `RecordingTask.onDone()` does not call the library's
  `onDone()` (1329–1336, which only removes the task from the static `TASK_POOL_MAP` and cancels an unset timer).
  Had a stub run, it would have thrown, not faked a behaviour.
- F1 does not depend on the delivery mechanism. The double callback is decided before any delivery: `run()` calls
  `getDeliver().execute(...)` only after its own CAS succeeded (lines 1237–1238, 1249–1250), `cancel()` only after
  its own `state.set(CANCELLED)` (1267, 1275). The real default deliver, `runOnUiThread`, runs the `Runnable` inline
  on the main thread or `HANDLER.post`s it; it never drops or merges runnables, and the runnables call the callbacks
  without looking at the state (1241–1242, 1253–1254, 1278–1279). With the real `Handler` both callbacks therefore
  run on the main thread, one after the other. `cancel(true)` (what `ThreadUtils.cancel(task)` calls, lines 865–867,
  1260–1261) only adds `runner.interrupt()` after the state change (1269–1273), which cannot stop a `Handler.post`.
- `BusUtils` uses no stubbed class besides `Log`; the tests use thread mode `POSTING` (line 303–304: the bus method runs
  on the posting thread), so `ThreadUtils` is not touched either.

## F1. ThreadUtils.Task: cancel() racing with the end of run() delivers onCancel as well as onSuccess (or onFail)

**Source** (`java-src/com/blankj/utilcode/util/ThreadUtils.java`, read by me). State values 1170–1176, `AtomicInteger
state` 1178. `run()` (non-scheduled path): `state.compareAndSet(NEW, RUNNING)` 1210, `doInBackground()` 1227,
`state.compareAndSet(RUNNING, COMPLETING)` 1237 then `getDeliver().execute(onSuccess; onDone)` 1238–1244; on a
`Throwable`, `compareAndSet(RUNNING, EXCEPTIONAL)` 1249 then `onFail; onDone` 1250–1256. `run()` never takes the
monitor of `state`. `cancel(boolean)` 1264–1282: `synchronized (state) { if (state.get() > RUNNING) return;
state.set(CANCELLED); }` 1265–1268, then `onCancel; onDone` 1275–1281. The lock excludes only `cancel`/`timeout`
(1284–1292); both of `run()`'s CASes can fall between the check (1266) and the plain `set` (1267), which overwrites
`COMPLETING`/`EXCEPTIONAL` without looking. The agent's explanation is correct. All accesses are atomic or locked:
an interleaving bug.

**Contract.** No Javadoc on the callbacks. `lib/utilcode/README-CN.md`, line 1139: "cancel : 取消任务的执行" ("cancel the
execution of the task"); `cancel()`'s own guard (line 1266) refuses to cancel a task past `RUNNING`, and every
callback is guarded by its own successful state change — the state machine (distinct terminal states) is an evident
contract that a task ends once, with one of `onSuccess`/`onFail`/`onCancel`. After the race `isCanceled()` (1296)
is `true` for a task whose `onSuccess` ran. The upstream test `ThreadUtilsTest.cancelPoolTask` (lines 369–402) counts
one latch tick per callback, i.e. assumes one callback per task (it would not detect a second one). `Task` is
the async primitive of the library's own `*Async` APIs (`Utils.Task extends ThreadUtils.SimpleTask`, returned by
`ShellUtils.execCmdAsync`, `NetworkUtils.isAvailableAsync`, …), so callers do hold and cancel it.

**Checker artefacts.** None: no relaxed accesses, no static state (outer class never initialised), the task is created
in the test constructor, no reflection.

**Evidence.** `classic` re-run: FAIL, `out/verify-logs/FindingTaskCancelAfterSuccessTest.classic.log`:
`run(): void | cancel(): void`, post `callbacks(): onSuccess=1 onFail=0 onCancel=1 onDone=2`; interleaving: `cancel`
enters the monitor, `state.get(): 0`, switch, the whole `run()` (CAS 0→1, `doInBackground(): 1`, CAS 1→3, delivery),
then `state.set(4)` and `onCancel`. Sequentially only `onSuccess=1 … onCancel=0 onDone=1` or `onSuccess=0 …
onCancel=1 onDone=1` is possible. The `onFail` variant (`FindingTaskCancelAfterFailTest`) was not re-run (budget); the
agent's logs show `onSuccess=0 onFail=1 onCancel=1 onDone=2` under all three checkers, and the source path (1249) is
the same shape.

**Upstream.** Not found. Issue searches (`ThreadUtils cancel`, `onCancel`, `onCancel onSuccess`, `ThreadUtils Task`,
`ThreadUtils 取消`): #1339 (a cancelled scheduled task cannot be restarted), #714 (ANR in `cancel` of a delayed task),
#1107 (timeout timer starts at `setTimeout`), #1379, #1536, #1646 — none about this race. `master` = the tested commit.

**Severity: high** — contradictory notifications: a task that succeeded also reports cancellation and `onDone` runs
twice; `cancel()` acts on a finished task.

## F2. ThreadUtils.SyncValue: the blocking getValue() returns null while setValue(v) runs

**Source.** `SyncValue` 1343–1378: `setValue` claims `mFlag.compareAndSet(false, true)` (1350), then stores the plain
`mValue = value` (1351), then `mLatch.countDown()` (1352). `getValue()` skips `mLatch.await()` when `mFlag.get()` is
`true` (1357) and returns `mValue` (1364). Between 1350 and 1351 the flag is set and the value is not. The timed
`getValue(timeout, unit, defaultValue)` has the same shortcut (1368, 1376). Correct as the agent wrote it.

**Contract.** No Javadoc. Evident from the class: `getValue()` blocks on a latch that `setValue` counts down after the
store, so it returns the stored value; the only value ever stored here is `"v"`, so `null` is a value no sequential
order produces (a `getValue()` ordered before `setValue` would block, not return). Code search finds no user of
`SyncValue` in the repository (only its declaration); it is public API of the published library.

**Checker artefacts.** None that matter: the program uses `kotlin.concurrent.thread` and captured locals, but
`classic` shows the interleaving directly on the library's lines.

**Evidence.** `classic` re-run: FAIL, `out/verify-logs/FindingSyncValueNullTest.classic.log`: `mFlag.compareAndSet(false,
true): true`, switch, `$sv.getValue(): null`, then `mValue = "v"`, `mLatch.countDown()`. Agent's `sc`/`jmm`: 5 of
47 / 5 of 49 executions return `null`.

**Upstream.** Not found (issue search `SyncValue`: only #1328, a `TimeUtils` NPE).

**Severity: high** — the core (blocking) read returns `null` instead of the value being set.

## F3. BusUtils: a post() made after register(b) returned misses b while another thread is still registering the first object of b's class

**Source.** `registerInner` 108–131: under `synchronized (mClassName_BusesMap)` (113–126) it creates the class's
`CopyOnWriteArraySet` and sets `isNeedRecordTags` only when the set is absent (115–119), and adds the object (124).
`recordTags` runs after the lock (127–129) and is the only place that adds the class to `busInfo.subClassNames`
(145). `postInner` → `invokeBus` → `invokeMethod` (`POSTING`: inline, 303–304) → `realInvokeMethod`, which finds
objects only through `busInfo.subClassNames` (311–316) and returns when none (317–321). A second `register` of the
same class between 126 and 145 adds its object, records nothing and returns; a `post` from it reaches nobody.
Correct as the agent wrote it.

**Contract.** `plugin/bus-gradle-plugin/README.md` line 5 (checked identical at the pinned commit): "它也是一款线程安全的事件总线"
("it is also a thread-safe event bus"); line 103: `BusUtils.post(TAG_NO_PARAM);// noParamFun() will receive` after
`BusUtils.register(this)` (94). The upstream `BusUtilsTest.testMultiThread` (commented out, lines 178–188) has
exactly this per-thread pattern: `register(test); post(TAG_ONE_PARAM, …); unregister(test)` from 100 threads.

**Checker artefacts.** The test reaches the private instance methods behind the static API by reflection on a fresh
instance (the static API only delegates to `LazyHolder.INSTANCE`, 67–81, 104–106), and holds the `Method`s in a
static Kotlin object — §B3 shapes, so I relied on `classic`, whose trace is fully explained by the library's lines
and does not depend on the event-structure replay. The reflection affects the `sc`/`jmm` runs only (G1).

**Evidence.** `classic` re-run (with the inflation flag, as the brief asks): FAIL,
`out/verify-logs/FindingBusRegisterPostTest.classic.log`: `registerA(): void | registerB(): void; post(): ""`.
Interleaving: T1 adds `a` under the lock, leaves it, enters `recordTags`, `mClassName_TagsMap.get(...): null`,
switch; T2 `registerB` finds `CopyOnWriteArraySet#1`, adds `b`, no sticky map; `post`: `busInfo.subClassNames`
iterator `hasNext(): false` (311), `buses.size(): 0` (317), and the library logs "The BusInfo { … } was not
registered before." (319) although `b` is registered. Sequentially `post` returns `b` or `a,b`.

**Upstream.** Not found. Searches (`BusUtils register`, `BusUtils not registered`, `BusUtils 线程`): #1715/#1613/#994
("The bus of tag <…> is not exists", a plugin set-up problem), #1077 (posting across activities), #990 (subclass
support), #1002, #1240, #1250 — none about concurrent registration.

**Severity: high** — a notification is lost: an event posted after `register(b)` returned never reaches `b`.

## G1. Tool gap: replay breaks when JDK 17 reflection inflates a Method accessor

**Agent's claim.** `sc`/`jmm` of `FindingBusRegisterPostTest` crash with "Check failed" at
`EventStructure.addObjectAllocationEvent(EventStructure.kt:1405)` under `MethodAccessorGenerator.generate` and then
"Expected to replay event …"; workaround `-Dsun.reflect.inflationThreshold=2147483647`; the agent could not reduce it
(its `ToolGapReflectionInflationTest` passes).

**Reduction** (`tests/ToolGapReflectionInflationMinTest.kt`). On JDK 17 `NativeMethodAccessorImpl.invoke` counts the
calls of a `Method` JVM-wide (`++numInvocations`, shared through the root `Method`) and on the 16th call runs
`MethodAccessorGenerator`, whose `Label` allocates an `ArrayList` (`Label.java:55`, `emitInvoke` line 457). The
reproducer warms one `Method` up with `w` calls made outside Lincheck, then explores a store-buffering program with
one reflective call per thread that always throws at the end, so the first execution is a failure that the checker
replays to report it. A default uncaught-exception handler records checker exceptions that escape into the
program's threads.

| run | log | result |
|---|---|---|
| `sc`, no flag | `out/verify-logs/ToolGapReflectionInflationMinTest.sc.log` | FAIL: `w=0` clean; `w=11`: `Check failed` at `addObjectAllocationEvent(EventStructure.kt:1405)` from `Label.<init>` ← `MethodAccessorGenerator.emitInvoke` ← `NativeMethodAccessorImpl.invoke:63` (the agent's stack), then `Expected to replay event with label [1, 11] Read^rsp(InflationTarget@2::probe, 0) but got ThreadFinish`, escaping into `Thread-10`; `w=12`: `Expected to replay event with label [2, 10] Alloc(ArrayList@17) but got Read^req(InflationTarget@2::probe)` (the replayed execution had the generator's allocation, the replay does not), then `Check failed` in `Thread-17` |
| `sc`, `-Dsun.reflect.inflationThreshold=2147483647` | `out/verify-logs/no-inflation/ToolGapReflectionInflationMinTest.sc.log` | PASS: no case broken |
| earlier version, `w = 0, 11 … 15` | `out/verify-logs/ToolGapReflectionInflationMinTest.sc.v2-hang.log` | same errors for `w=11, 12`; `w=13` hung until the 120 s timeout |
| earlier version, program that never fails, `w = 0, 10 … 15` | `out/verify-logs/ToolGapReflectionInflationMinTest.sc.v1-no-failure.log` | PASS: inflation during the exploration itself (4 executions) broke nothing |

**Verdict: genuine Lincheck defect.** What Lincheck does wrong: it records the allocations of the JDK's reflection
accessor generator (uninstrumented `jdk.internal.reflect` code calling instrumented `java.util` constructors) as
events of the tested program, although whether the generator runs depends on a JVM-wide counter outside the explored
executions. An execution and its replay then run different code, the strict replay check fails, the internal
exception escapes into the program's threads, and the run hangs (w=13) or reports an internal error instead of the
result (BusUtils: "Wow! You've caught a bug in Lincheck" in place of the real failure). In the reproducer it
appears in the replays of a failing execution; inflation during a passing exploration broke nothing in seven cases
(v1). Catalogue: the effect is **L29** (the replay that
collects the trace of a failing execution fails with replay errors on objects allocated by uninstrumented code); the
cause belongs to the **L20** family (state surviving from one execution to the next), here JDK-internal state that
snapshot/restore cannot undo. Reflection inflation is not listed under either; a fix would run
`MethodAccessorGenerator` (or `NativeMethodAccessorImpl`'s inflation) in an ignored section, like `<clinit>` and
`ClassLoader.loadClass` (`TransformationProfile.kt`, `shouldWrapInIgnoredSection`), or disable inflation in the agent.
It hits library code too: `BusUtils` calls every bus method through `Method.invoke` (333, 337). The agent's
`ToolGapReflectionInflationTest` most likely did not reproduce because its programs never fail (as in v1).

## Runs made (10 `hunt-*` calls, no jcstress)

1. `hunt-compile repos/androidutilcode tests/ToolGapReflectionInflationMinTest.kt` (v1)
2. `hunt-run … ToolGapReflectionInflationMinTest sc 120` (v1: PASS; log renamed `sc.v1-no-failure.log`)
3. `hunt-compile …` (v2)
4. `hunt-run … ToolGapReflectionInflationMinTest sc 120` (v2: TIMEOUT; log renamed `sc.v2-hang.log`)
5. `hunt-compile …` (final version)
6. `hunt-run … ToolGapReflectionInflationMinTest sc 120` → FAIL
7. `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647" hunt-run … ToolGapReflectionInflationMinTest sc 120`
   (log dir `out/verify-logs/no-inflation`) → PASS
8. `hunt-run … FindingTaskCancelAfterSuccessTest classic 120` → FAIL
9. `hunt-run … FindingSyncValueNullTest classic 120` → FAIL
10. `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647" hunt-run … FindingBusRegisterPostTest classic 120` → FAIL

All logs of runs 2–10 are under `out/verify-logs/` (`HUNT_LOG_DIR`); the agent's `out/logs/` are untouched. The three
compiles added only `ToolGapReflectionInflationMinTest.kt`'s classes to `out/classes`.

Edits: `explanations/F1.md` (contract paragraph: README entry for `cancel`, "assumes" instead of "relies on" for the
upstream test, the deliver paragraph with `runOnUiThread` lines 68–74). `F2.md`, `F3.md` and the three stories were
checked line by line against the source and the logs and left as they are; `--check-story` reports 0 problems for
each.
