# PhilJay/MPAndroidChart — com.github.PhilJay.MPAndroidChart:MPChartLib:v4.0.1 (JitPack AAR)

JDK 17. v4.0.1 (2026-09-28, tag commit `5e97310da3d50a55b922bf3c07c998aeaa18fa20`) is the newest release.
It is a rewrite of the library in Kotlin, published on JitPack under new coordinates; the 3.x line
(`com.github.PhilJay:MPAndroidChart`, Java) is no longer developed.
The AAR's `classes.jar` is `lib/MPChartLib-v4.0.1.jar` (class files version 61).
Its sources jar is unpacked in `sources/`, and every line number below is from it.
The sources jar has the same 155 files as `MPChartLib/src/main` at the pinned commit `fae4ad79`
(tree listing in `upstream-files.txt`), and `ObjectPool.kt` is identical there.
No clone, no stubs, no `hunt-fetch`: the only dependency, `kotlin-stdlib` 2.0.21, comes from the Lincheck classpath.
4 of the 18 `hunt-*` calls used (1 compile, 2 `hunt-run-class`, 1 `hunt-run`); no jcstress, no herd (no `jmm`-only failure).

## Scope
MPAndroidChart is an Android chart `View` library.
Almost all of it draws on the main thread and says so.
The data classes are not synchronised: "Call `addEntry` on the UI thread. […] the chart is a `View` and does not
synchronise its data" ([docs/dynamic-data](https://philjay.cc/mpandroidchart/docs/dynamic-data/)).
`ChartAnimator` says "All members are main-thread only" (ChartAnimator.kt:17-18).
The survey grep of `GUIDE-RUN3.md` §2 over the 155 production files matches 16 files.
Every match except `ObjectPool.kt` is a false positive: `notifyDataSetChanged`, `notifyGesture`, and the word "notify" in KDoc.
There is no `volatile`, no atomic, no lock, no thread pool and no coroutine in the library.

So the one concurrent primitive is `com.github.mikephil.charting.utils.ObjectPool` (the brief's hint is right).
It is a stack of reusable instances: a plain `Object[]` and a plain pointer, guarded by `@Synchronized` `get`,
`recycle(obj)` and `recycle(list)`. Each instance also has a plain owner id (`Poolable.currentOwnerId`, line 151)
that marks it as stored in a pool. KDoc (ObjectPool.kt:7-11): "Each instance remembers which pool holds it, so the
pool can tell without searching whether an instance is already stored, and it refuses instances that are stored in
this or another pool. […] [create], [get] and [recycle] are synchronised; the capacity and count properties are read
without a lock."
The pools in static fields of `FSize`, `MPPointF`, `MPPointD` and the four viewport jobs are shared by every chart of
the process. They are also shared by any thread that calls the `Utils` helpers, and the docs mention building data on a background thread
([docs/miscellaneous](https://philjay.cc/mpandroidchart/docs/miscellaneous/), "Utils and unit conversion").
That is why the pool is synchronised.

Tested:
- `ObjectPool` within one pool (category (b), own lock-based coordination): `get`, `recycle(obj)` and
  `recycle(list)` in random scenarios. The pool has capacity 2, refills half when empty (`replenishPercentage = 0.5f`,
  the value of every library pool) and keeps at most 3 instances (`maxCapacity = 3`), so the scenarios cross the
  refill, resize and drop paths. Three spare instances, created by the test, are recycled and recycled again.
  Recycling a stored instance throws, which is documented (ObjectPool.kt:79), and the test returns it as `"IAE"`.
  `poolCount` / `poolCapacity` are left out: the KDoc says they are read without a lock.
- `ObjectPool` across two pools (category (c), check-then-act on shared state). The owner id is the one piece of
  state that is read and written under two different locks. `recycle` checks it under the lock of the pool it recycles into (lines 83, 116-124) and then sets it
  (line 89), so two pools do not exclude each other.
- `ObjectPool.recycle(list)` on one thread (plain JUnit, not a Lincheck test): an exception-safety defect found
  while reading the code, under Notes.

Left out: everything else is main-thread or Android-runtime code, see the inventory.

## Inventory
Survey: the grep of `GUIDE-RUN3.md` §2 over `sources/` (16 files, all but one false positives, see Scope), plus a
grep for `Thread`, `Executor`, `Handler`, `post(`, `lazy`, `object`, `companion object` with mutable state, and
caches. The Compose module (`MPChartCompose`, 5 files, not in the tested artifact) was read upstream: it only holds
Compose `mutableStateOf` state.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.github.mikephil.charting.utils.ObjectPool` (and `ObjectPool.Poolable`) | pool | `@Synchronized` `get` / `recycle(obj)` / `recycle(list)` over a plain `Object[]` stack and pointer; plain owner id in every instance; unlocked `poolCount` / `poolCapacity` and unlocked config setters `replenishPercentage` / `maxCapacity` | `tests/ObjectPoolTest.kt`, `tests/ObjectPoolCrossPoolTest.kt`, `tests/ObjectPoolSequentialTest.kt` |
| `ObjectPool.Companion.create` | id generator | `@Synchronized` on the companion, plain static `ids` counter (lines 164, 173-179) | no: two lines under one lock; static state, which the checker cannot reset between executions (L20 partly fixed) |
| `utils.FSize`, `utils.MPPointF`, `utils.MPPointD` (companions) | pool | static final `ObjectPool`, created in the class initialiser; `getInstance` = `pool.get()` + plain writes to the caller's instance | no: delegation to `ObjectPool`; static state |
| `jobs.MoveViewJob`, `ZoomJob`, `AnimatedMoveViewJob`, `AnimatedZoomJob` (`ViewPortJob`, `AnimatedViewPortJob`) | pool | static `ObjectPool` per job type; the job is a `Runnable` posted to the chart `View`, or driven by a `ValueAnimator` | no: needs the Android runtime (`View.post`, `ValueAnimator`), runs on the main thread; the pool part is `ObjectPool` |
| `charts.Chart` (`jobs`, `addViewportJob`, Chart.kt:292-293, 998-1002) | queue | plain `MutableList<Runnable>` capped at 64 | no: main thread (`onSizeChanged`, `post`) |
| `charts.Chart` (`gestureListeners`, `valueSelectedListeners`, `notifyGesture`, lines 151-159) | listeners | plain `MutableList`, iterated over a `toList()` copy | no: main thread, no thread-safety promise |
| `animation.ChartAnimator` | state machine | `IdentityHashMap<Any, ValueAnimator>` of running animations, one slot per animation | no: "All members are main-thread only" (ChartAnimator.kt:17-18); needs `ValueAnimator` |
| `utils.Utils` (object) | other | static shared `Rect` / `Paint.FontMetrics` buffers (lines 109, 123, 157, 344, 373-374); plain static `metrics` set by `init` (line 39) | no: needs the Android runtime (`Paint`, `Rect`, `Context`). The docs allow `init` and the dp conversions on a background thread, not concurrent text measuring. Untested suspicion: two threads that measure text at the same time (`calcTextHeight`, `calcTextSize`) share one `Rect` |
| `formatter.DefaultValueFormatter` (and the static `Utils.defaultValueFormatter`, Utils.kt:174) | lazy init | `lateinit` `DecimalFormat` rebuilt by `setup` when the digit count changes (check-then-act on plain fields, lines 15, 29-33); `DecimalFormat` is not thread-safe | no: used while drawing on the main thread; no thread-safety promise |
| `listener.ChartTouchListener` (`gestureDetector`) | lazy init | `lazy(LazyThreadSafetyMode.NONE)` (ChartTouchListener.kt:43-47) | no: documented as created "on the thread that handles touches" |
| `renderer.YAxisRenderer`, `YAxisRendererHorizontalBarChart` (`drawYLabels`) | other | clamps the label loop to the positions array, "which another thread can change in between" (YAxisRenderer.kt:101, YAxisRendererHorizontalBarChart.kt:107) | no: a defensive bound in drawing code; the data is documented as not synchronised |
| `renderer.BarLineScatterCandleBubbleRenderer` (`cachedIndex`, `cachedEntry`, lines 127-138) | cache | plain per-renderer lookup cache | no: per chart, main thread |
| `data.*` (`DataSet`, `ChartData`, …) | other | plain fields and lists | no: "the chart is a `View` and does not synchronise its data" (docs/dynamic-data) |
| `compose.ChartState`, `compose.ComposeMarker` (MPChartCompose) | other | Compose `mutableStateOf` | no: Compose snapshot state on the main thread; not in the tested artifact |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails as well.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ObjectPoolTest | com.github.mikephil.charting.utils.ObjectPool | get, recycle(spare i), recycle(list of spares i, j): 8 random scenarios, 2 threads × 2 operations, 1 before, 1 after | not run | not run | PASS | NO-FINDING |
| ObjectPoolCrossPoolTest | com.github.mikephil.charting.utils.ObjectPool (owner id across two pools) | recycle1() ‖ recycle2() of one instance; post get1(), get2() | FAIL | FAIL | FAIL | BY-DESIGN (F1) |
| ObjectPoolSequentialTest (plain JUnit, `hunt-run`) | com.github.mikephil.charting.utils.ObjectPool.recycle(list) | one thread: recycle(b); recycle([a, b]); recycle(a) | n/a | n/a | n/a | FAIL as expected: sequential defect, see Notes |

`ObjectPoolTest.jmm` explored every scenario to the end: "8 scenarios, 51 invocations (fewest in one scenario: 6);
exploration exhausted in 8 of 8 scenarios". The count is small because every shared access of the pool is inside
its monitor. Four operations in two threads of two have only C(4,2) = 6 orders of lock acquisition, and the `jmm`
checker found 6-7 executions per scenario. It is a complete check, not an empty one.

## Findings

### F1. Two concurrent recycles of one instance into two pools both succeed, and both pools then hand it out — BY-DESIGN
- Test: `tests/ObjectPoolCrossPoolTest.kt`; logs: `out/logs/ObjectPoolCrossPoolTest.{jmm,sc,classic}.log`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | recycle1(): ok | recycle2(): ok |
  | *after:* get1(): 100 | |
  | *after:* get2(): 100 | |

  `pool1` and `pool2` are two pools of capacity 1, holding their own instances 0 and 1. Instance 100 is held by no
  pool. In every sequential order the second `recycle` sees the first pool's mark and throws, so exactly one
  `recycle` returns `ok`, and only that pool hands out 100.
- Explanation: `recycle(obj)` (ObjectPool.kt:81-91) is `@Synchronized` on the pool it is called on. It calls
  `checkNotOwned(obj)` (line 83), which reads the plain `obj.currentOwnerId` (lines 116-117, field at line 151) and
  throws unless it is `NO_OWNER`. Then it stores `obj.currentOwnerId = poolId` (line 89). Two pools are two monitors, so
  the check and the mark of one `recycle` are not atomic against the other pool's `recycle`. In the classic trace,
  thread 2 reads `currentOwnerId -1` under `pool2`'s lock and is preempted inside `resizePool()`. Thread 1 runs its
  whole `pool1.recycle(x)`: it also reads `-1`, marks `x` with pool 1's id and stores it. Thread 2 resumes, marks `x`
  with pool 2's id and stores it too. `x` is now in both stacks, and each pool's next `get()` returns it, so two
  callers can get the same mutable `MPPointF`/`FSize`. This is a plain interleaving bug and needs no relaxed memory.
  Under the JMM the window is wider: the two monitors give no happens-before edge, so a `recycle` into the second pool
  can miss the mark even after the first `recycle` has returned.
- Contract: the KDoc promises the refusal: "@throws IllegalArgumentException if [obj] is already stored in this pool
  or in another pool" (ObjectPool.kt:79), "it refuses instances that are stored in this or another pool"
  (lines 7-8), and "[create], [get] and [recycle] are synchronised" (lines 10-11). The guide repeats it:
  "recycling the same instance twice throws `IllegalArgumentException`, as does recycling an instance into a pool
  while another pool holds it" ([docs/miscellaneous](https://philjay.cc/mpandroidchart/docs/miscellaneous/),
  "Pooled points and sizes").
  **Against a bug:** the scenario is a client double recycle, which is a misuse. The same sentence of the guide goes
  on: "If you are unsure whether you own an instance, do not recycle it; the pool refills itself", and
  troubleshooting lists the exception as the symptom of "the same pooled instance recycled twice". So the refusal is
  a misuse detector. Within one pool it is exact (one monitor). Across pools it is not, and the documentation does
  not mention threads. Inside the library every pooled type has exactly one pool (`FSize`, `MPPointF`, `MPPointD`,
  one per job type), so this needs a second, user-created pool of the same type *and* a concurrent double recycle.
  Per `GUIDE-ADDENDUM.md` B4 ("a race that needs the client to break the class's documented usage protocol"), it is
  not a bug. It is recorded because it is the only state of the library that is shared across locks.
- Hardware: not needed; plain interleaving.
- Upstream: not found. The issue search for `ObjectPool` finds only memory-leak issues (#4503, #2238, …) and an ANR
  (#5523). The same check-then-mark code is in 3.1.0 (`ObjectPool.java:132-146`) and on master at `fae4ad79`.
- Confidence: high that the behaviour is real (three checkers, one readable trace). Low that the maintainers would
  call it a bug, since it needs a misuse.

## Tool gaps and limitations met
None. Every run completed, every pass was an exhausted exploration with a non-zero execution count, and no
`VerifyError` or replay error appears in the logs. The trace shows pool ids 34 and 35: the static `ids` counter of
`ObjectPool.create` keeps counting across executions (L20, static state). No result depends on it.

## Notes
- **Sequential defect in `recycle(list)`**, not a concurrency issue, verified by `tests/ObjectPoolSequentialTest.kt`
  (`out/logs/ObjectPoolSequentialTest.partialListRecycle.log`). The loop at ObjectPool.kt:108-112 marks each
  instance as stored (`currentOwnerId = poolId`, line 110) and writes it into the array before it checks the next
  instance. The pointer only moves after the loop (line 113). When a later instance is refused, the earlier ones
  stay marked as stored in this pool although the pool does not hold them. Observed:
  `recycle(b)`, then `recycle([a, b])` throws "The object passed is already stored in this pool!" (correct, `b` is
  stored), `poolCount` stays 3, and then `recycle(a)` throws the same message although `a` was never stored. Four
  `get()` calls return `[101, 1, 0, 9]`, never 100. The instance is not reusable afterwards (it can never go back
  into the pool and falls to the GC), and the next `recycle(a)` gives a false "already stored" message.
  `recycle(listOf(a, a))` behaves the same way. 3.1.0 had the same loop (`ObjectPool.java:157-176`).
  Low impact, recorded for the lead. It is not a candidate: it has nothing to do with threads.
- `replenishPercentage` and `maxCapacity` have unlocked setters (lines 29-32, 70-73) that the locked `get`/`recycle`
  read. They are configuration, set right after `create` in every library pool, inside the class initialiser.
- `ObjectPoolTest` returns the ids of the instances, `"ok"`, or `"IAE"` (a documented refusal) and does not read
  `poolCount`. The test class is its own sequential specification.
- `upstream-dl/` (the downloaded AAR and sources jar) was deleted after extraction. The URLs are in `coordinates.txt`.
