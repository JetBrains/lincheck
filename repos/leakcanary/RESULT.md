# square/leakcanary — com.squareup.leakcanary:leakcanary-object-watcher:3.0-alpha-9, shark-hprof + shark-graph from github:square/leakcanary@7534888

JDK 17. Two sources:

- **Maven**: `leakcanary-object-watcher` 3.0-alpha-9 (with `shark-log` and `leakcanary-gc` 3.0-alpha-9). It is the
  newest release on Maven Central (`maven-metadata.xml`, `<release>3.0-alpha-9</release>`, tag `v3.0-alpha-9` =
  `bac94a74`, 2026-06-24). The newest stable release is 2.14, a different code line, whose `ObjectWatcher` is
  `@Synchronized` throughout (checked in its sources jar). `ObjectWatcher.kt`, `ReferenceQueueRetainedObjectTracker.kt`
  and `KeyedWeakReference.kt` of the 3.0-alpha-9 sources jar are identical to the pinned commit, and
  `git diff v3.0-alpha-9 HEAD -- object-watcher/object-watcher/src/main` is empty. Line numbers below are from the
  sources jar (`sources/leakcanary/`).
- **Upstream**: the pinned commit `7534888044a4acff60a220f5ab951df7b77ca769` (2026-12-10, still the head of `main`) for
  `shark-hprof` and `shark-graph`. Commit `91f6932f` (2026-07-29, PR #2878, after 3.0-alpha-9) made `HeapGraph` readable
  from several threads; that is unreleased, and the released `shark-graph` promises no thread safety. The 63 Kotlin
  files of `shark/shark-hprof/src/main` and `shark/shark-graph/src/main` are copied unmodified into `kotlin-src/`
  and compiled with `hunt-javac` (kotlinc 2.2, `-Xskip-metadata-version-check`) against `shark-log` 3.0-alpha-9 (its
  sources are unchanged since the tag) and okio 2.2.2, the version shark declares (`libs.okio2`). The tests then run
  with **okio-jvm 3.18.2** instead of 2.2.2, because Lincheck cannot instrument okio 2.2.2's `Buffer` (G1). Shark
  "depends on Okio 2.x (ensure compatibility with modern Okio)" (`shark-hprof/build.gradle.kts`). No stubs.
  Line numbers of shark files are from `kotlin-src/`.

15 of the 18 `hunt-*` calls used: 2 fetch, 1 `hunt-javac`, 3 compile, 7 `hunt-run-class`, 2 `hunt-run`. No jcstress
and no herd run (the only candidate fails under all three checkers).

## Scope

LeakCanary is an Android library plus Shark, a JVM heap dump parser. The JVM concurrency is small. The survey found
three places with their own coordination outside Android code:

- `leakcanary.ReferenceQueueRetainedObjectTracker` (category (c)/(d) of `GUIDE-RUN3.md` §2): the registry of watched
  objects, documented "[ReferenceQueueRetainedObjectTracker] is thread safe." (line 16). A `ConcurrentHashMap` from
  a random UUID key to a `KeyedWeakReference` whose retained mark is a volatile `long`. Check-then-act on the map in
  `moveToRetained` (lines 137-144) and two-step clears (lines 122-135). Tested with its per-object API
  (`RetainTrigger.isRetained` / `isStronglyReachable` / `markRetainedIfStronglyReachable`).
- `leakcanary.ObjectWatcher` (the brief's hint), deprecated but still the type of `AppWatcher.objectWatcher`, which
  LeakCanary's `HeapDumpTrigger` uses (`InternalLeakCanary.kt:133`). "[ObjectWatcher] is thread safe." (line 16).
  In 3.0 it only forwards to a `ReferenceQueueRetainedObjectTracker` (lines 26-30), posts the retained check to its
  `checkRetainedExecutor` (lines 87-92) and keeps the listeners in a `CopyOnWriteArraySet`. The hint's
  `synchronized` methods are the 2.x code; they are gone in 3.0. Tested with a queuing executor (an operation runs
  the oldest check) and its aggregate queries.
- Shark's concurrent graph reads (unreleased, category 4/lock-based): `shark.HprofHeapGraph`, documented "Can be read
  from several threads at the same time: the index is read only, and the object record cache and the reader that
  fills it are both thread safe" (`HprofHeapGraph.kt:31-34`). A record read goes through `shark.internal.LruCache`
  (every method `synchronized`) and, on a miss, through `RandomAccessHprofReader.readRecord`, which borrows a
  `Buffer` + `HprofRecordReader` pair from a `ConcurrentLinkedQueue` (`RandomAccessHprofReader.kt:40-73`). The graph
  is built from an in-memory heap dump written with shark's own `HprofWriter` (`ByteArraySourceProvider`, wrapped in
  a `CancelableSourceProvider` by a non-`NEVER` cancel signal), with a record cache of one entry so that reads evict
  each other. The per-graph `shark.GraphContext` is tested separately: a `ConcurrentHashMap` whose `getOrPut`
  settles races with `putIfAbsent` ("The value that made it into the store first then wins and is returned to all
  callers", `GraphContext.kt:29-30`).

Determinism: watched objects are held strongly by the tests (no GC), clocks are `AtomicLong`s advanced only by an
operation, executors queue their tasks, and the tests initialise `UUID`'s `SecureRandom` in a static initializer
(Lincheck makes the later `SecureRandom.nextBytes` calls deterministic). Aggregate queries over the tracker's map
(`retainedObjectCount`, `hasRetainedObjects`, ...) iterate a `ConcurrentHashMap` and promise no snapshot; the
random tests keep at most two map entries so that iteration order cannot matter.

Left out: everything in `leakcanary-android-*`, `plumber-*` and `object-watcher-android*` (Android `Handler`,
`Looper`, SQLite, broadcast receivers, notifications); `shark.FileSourceProvider` (positional `FileChannel` reads,
native I/O); the desktop app `shark-dive` (thread pools, sockets, coroutines, files); the rest of `shark` (heap
analysis on one thread). Details in the inventory.

## Inventory

Survey: the grep of `GUIDE-RUN3.md` §2 over the production sources of every module of the sparse clone (`leakcanary/*`,
`object-watcher/*`, `plumber/*`, `shark/*`: 476 production `.java`/`.kt` files of the 689 in the commit): 50 files
match. False positives dropped: Android `NotificationManager.notify(...)` and `notifyScreenExiting()` calls,
"synchronized" in Javadoc (`GcRoot.kt`), `ConcurrentHashMap` as a class name in heap-dump readers
(`OpenJdkInstanceRefReaders.kt`, `ApacheHarmonyInstanceRefReaders.kt`, `MapEntryReader.kt`, `CachedMapValues.kt`),
`AtomicMoveNotSupportedException` in a comment (`HeapDumpFiles.kt`). `leakcanary-gc`, `leakcanary-core`,
`leakcanary-jvm-test` and `leakcanary-test-core` (the other JVM modules) have no shared mutable state.
`git log` shows that `shark` gained its concurrency in July 2026 (`91f6932f`, `96ad6b6f`), after the last release.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `leakcanary.ReferenceQueueRetainedObjectTracker` | registry | `ConcurrentHashMap<String, KeyedWeakReference>`, volatile retained mark, `ReferenceQueue` polling; get-then-mark in `moveToRetained`, clear-then-remove clears | `tests/RetainedObjectTrackerTest.kt`, `tests/FindingTrackerClearWindowTest.kt` |
| `leakcanary.ObjectWatcher` | registry | delegates to the tracker; `Executor` for the retained check; `CopyOnWriteArraySet` of listeners | `tests/ObjectWatcherTest.kt`, `tests/ObjectWatcherRacesTest.kt` |
| `leakcanary.KeyedWeakReference` | other | `@Volatile retainedUptimeMillis`; static `@Volatile heapDumpUptimeMillis` | through the tracker tests |
| `leakcanary.DelayedDeletableObjectReporter`, `DefaultDelayDeletableObjectReporter` | scheduler | no state: forward to a `TriggeredDeletableObjectReporter` and a `DelayedExecutor` | no: delegation only |
| `shark.HprofHeapGraph` | cache | `LruCache` of parsed records + `RandomAccessHprofReader`; read-only index | `tests/HprofHeapGraphReadTest.kt`, `tests/HprofHeapGraphSharedIndexTest.kt` |
| `shark.RandomAccessHprofReader` | pool | `ConcurrentLinkedQueue` of (`okio.Buffer`, `HprofRecordReader`) pairs; buffer cleared before it goes back | through the `HprofHeapGraph` tests |
| `shark.internal.LruCache` | cache | access-ordered `LinkedHashMap`, every method `synchronized(this)` | through the `HprofHeapGraph` tests (cache size 1) |
| `shark.GraphContext` | map | `ConcurrentHashMap`; `getOrPut` = get, compute outside any lock, `putIfAbsent`; `compute` | `tests/GraphContextTest.kt` |
| `shark.ByteArraySourceProvider` | other | read-only array, `@Volatile closed` | through the `HprofHeapGraph` tests |
| `shark.CancelableSourceProvider`, `shark.CancelSignal` | other | no state; asks the signal before each read | through the `HprofHeapGraph` tests (`CancelSignal { null }`) |
| `shark.FileSourceProvider` (`FileRandomAccessSource`) | pool | positional `FileChannel` reads, scratch arrays in a capped `ArrayBlockingQueue` (`offer`/`poll`) | no: native file I/O |
| `shark.ConstantMemoryMetricsDualSourceProvider` | counter | two independent `AtomicLong`s, documented as not a consistent snapshot | no: independent atomics |
| `shark.internal.HprofInMemoryIndex` | lazy init | read-only after `indexHprof`; `by lazy` (synchronized) `localObjectIdsByThreadAndFrame` | no: read only; the lazy is `kotlin.SynchronizedLazyImpl` (`GUIDE-RUN3.md` §6: `kotlin.*` not instrumented) |
| `shark.SharkLog` | other | one static `@Volatile` logger | no: a single volatile field |
| `shark.dive.app.HeapDumpSession` | scheduler | single-thread executor + `AtomicReference<ReadInFlight>` cancel signal | no: real executor thread and coroutines (desktop app) |
| `shark.dive.app.DiveStars`, `DiveVerdicts`, `DiveNotes` | registry | `synchronized` per-file maps, coroutines `Mutex` around file writes | no: file system and coroutines |
| `shark.dive.SessionLog` | other | `synchronized` file writer | no: file I/O |
| `shark.dive.agent.AgentServer` | other | `ServerSocket`, a thread per connection, `AtomicInteger` calls in flight drained with `Thread.sleep` | no: sockets, threads, sleep |
| `leakcanary.internal.HeapDumpTrigger` | scheduler | Android `Handler` + `@Volatile` fields | no: Android runtime |
| `leakcanary.internal.HeapDumpControl` | cache | `@Volatile lateinit` latest decision + `synchronized` update | no: Android runtime |
| `leakcanary.internal.activity.db.ScopedLeaksDb` | other | `synchronized(lock)` open count, `@Volatile lateinit` helper, plain `closed` per opener | no: Android SQLite, static singleton |
| `leakcanary.internal.activity.db.HeapAnalysisTable` | listeners | `CopyOnWriteArrayList`, main-thread notification | no: Android SQLite |
| `leakcanary.internal.RealHeapAnalysisJob` | state machine | `AtomicBoolean` executed, `AtomicReference` canceled (CAS, first reason wins) | no: Android heap dump and files; two independent single-CAS flags |
| `leakcanary.ScreenOffTrigger`, `BackgroundTrigger` | state machine | `AtomicReference` current job / `@Volatile` flag | no: Android broadcast receivers and lifecycle |
| `leakcanary.JobContext` | map | `ConcurrentHashMap` store | no: delegation to a JDK map |
| `leakcanary.ToastEventListener`, `org.leakcanary.internal.LeakUiAppClient` | other | `CountDownLatch` released from the main thread | no: Android main thread and IPC |
| `leakcanary.LeakCanaryProcess` | lazy init | racy `@Volatile Boolean?` cache of an idempotent computation | no: Android process lookup; idempotent |
| `leakcanary.AndroidLeakFixes`, `leakcanary.internal.ReferenceCleaner` | other | `synchronized` on Android framework objects | no: Android framework reflection |

## Results

Random tests: 2 threads × 2 operations, 1 before (2 for the tracker and watcher tests), 1 after. Checker timeout 120 s
(400 s for the two `hunt-run` calls of `HprofHeapGraphSharedIndexTest`). `hunt-run-class` runs `jmm` first, then `sc`
if `jmm` does not pass, then `classic` if `sc` does not pass either.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingTrackerClearWindowTest | leakcanary.ReferenceQueueRetainedObjectTracker | watch(0), markRetained(0); clearTrackedBefore(0) ‖ isRetained(0), isStronglyReachable(0); notifications() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| RetainedObjectTrackerTest | leakcanary.ReferenceQueueRetainedObjectTracker | watch, markRetained, isRetained, isStronglyReachable (targets 0..1), tick, clearTrackedBefore(0..1), clearAll, notifications; 8 random × 1000 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic only) |
| ObjectWatcherRacesTest | leakcanary.ObjectWatcher | (1) watch; clearObjectsWatchedBefore(0) ‖ runCheck; notifications, retainedObjectCount, hasWatchedObjects. (2) watch, runCheck; clearObjectsWatchedBefore(0) ‖ retainedObjectCount, hasWatchedObjects; notifications | FAIL | FAIL | FAIL | BUG-SC (F1; scenario 1 passed) |
| ObjectWatcherTest | leakcanary.ObjectWatcher | watch, runCheck, retainedObjectCount, hasRetainedObjects, hasWatchedObjects, tick, clearObjectsWatchedBefore(0..1), clearWatchedObjects, notifications; 8 random × 1000 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic only) |
| HprofHeapGraphReadTest, okio 2.2.2 (`out/logs/okio-2.2.2/`) | shark.HprofHeapGraph | value(k), nextValue(k), k in 0..2; custom nextValue(0) ‖ nextValue(1), post value(2) + 5 random × 300; graph indexed per invocation | TIMEOUT | FAIL | FAIL | TOOL-GAP (G1) |
| HprofHeapGraphReadTest, okio-jvm 3.18.2 | shark.HprofHeapGraph | as above | TIMEOUT | TIMEOUT | CRASH (G2) | TOOL-GAP (G2, G3) |
| HprofHeapGraphSharedIndexTest | shark.HprofHeapGraph | as above, index built once, a fresh graph per invocation; custom + 3 random × 100 | PASS | not run | TIMEOUT | NO-FINDING (classic only; G3) |
| GraphContextTest | shark.GraphContext | getOrPut, getOrPut→null, get, set, set(null), increment (compute), contains, remove; keys 0..1, values 2..3; custom getOrPut(0,2) ‖ getOrPut(0,3), post get(0) + 8 random × 1000 | not run | PASS | TIMEOUT | NO-FINDING |

Execution counts of the passes:
- `RetainedObjectTrackerTest` classic: 8 scenarios, 5382 invocations, exhausted in 3 of 8 (fewest 42). `jmm` and `sc`
  passed scenarios 1-6 and timed out in scenario 7 (`clearTrackedBefore`, `clearAll` and `watch` in parallel).
- `ObjectWatcherTest` classic: 8 scenarios, 6318 invocations, exhausted in 3 of 8 (fewest 72). `jmm` and `sc` passed
  scenarios 1-4 and timed out in scenario 5 (`watch() ‖ watch()`).
- The random scenarios of these two tests are weak: with 8 or 9 operations to draw from, few of them watch and mark an
  object before the parallel part (see the scenario lists in the `classic` logs). The custom scenarios of
  `FindingTrackerClearWindowTest` and `ObjectWatcherRacesTest` carry the evidence.
- `ObjectWatcherRacesTest` scenario 1 (the production race: a clear against the main thread's retained check) passed
  under all three checkers before scenario 2 failed. Every outcome of it is explained by some order.
- `HprofHeapGraphSharedIndexTest` classic: 4 scenarios, 400 invocations, none exhausted, 330 s (about 0.8 s per
  invocation). `jmm` did not finish scenario 1 (the custom scenario) in 400 s. `sc` was not run (budget; see G3).
- `GraphContextTest` sc: 9 scenarios, 3073 invocations, exhausted in 6 of 9 (fewest 1, a scenario of reads). `jmm`
  passed scenarios 1-4 and timed out in scenario 5. Every access of `GraphContext` is a `ConcurrentHashMap`
  operation, so `jmm` cannot add a behaviour of `GraphContext`'s own code. The real-time order is checked under `sc`
  since L23 was fixed.

## Findings

### F1. A clear of `ReferenceQueueRetainedObjectTracker` is visible half done: a retained object reads "not retained" and then "still strongly reachable" — BUG-SC
- Test: `tests/FindingTrackerClearWindowTest.kt`; logs: `out/logs/FindingTrackerClearWindowTest.{classic,sc,jmm}.log`.
  The same window through `ObjectWatcher`: `tests/ObjectWatcherRacesTest.kt`, scenario 2,
  `out/logs/ObjectWatcherRacesTest.{classic,sc,jmm}.log`. Plain-language write-up: `explanations/F1.md`,
  `stories/F1.json`.
- Scenario and results, the same under all three checkers (target 0 watched at uptime 0 and marked retained):

  | Thread 1 | Thread 2 |
  |---|---|
  | watch(0): void | |
  | markRetained(0): true | |
  | clearTrackedBefore(0): void | isRetained(0): false |
  | | isStronglyReachable(0): true |
  | notifications(): 1 | |

  Before the clear the object is retained and strongly reachable; after it, neither. `isRetained == false` places
  thread 2 after the clear, where `isStronglyReachable` must be `false`. Through `ObjectWatcher` (one watched,
  retained object, `clearObjectsWatchedBefore(0)` ‖ `retainedObjectCount(), hasWatchedObjects()`): `0`, then `true`.
- Explanation (`ReferenceQueueRetainedObjectTracker.kt`, 3.0-alpha-9 sources): `clearObjectsTrackedBefore` copies the
  matching entries (lines 123-124), clears each `KeyedWeakReference` (line 125), which also writes the volatile
  `retainedUptimeMillis = -1L` (`KeyedWeakReference.kt:49-52`), and removes the keys from the `ConcurrentHashMap`
  only afterwards (line 126). `isRetained` (lines 109-114) and `isStronglyReachable` (lines 102-107) each look the key
  up with a lock-free `ConcurrentHashMap.get`. A reader between line 125 and line 126 finds the entry with its mark
  reset. The classic trace shows thread 2 reading `retainedUptimeMillis ➜ -1` and then `isStronglyReachable(0): true`
  while thread 1 is inside `ConcurrentHashMap.replaceNode` of the `removeAll`, before `setTabAt(…, null)`.
  `clearAllObjectsTracked` has the same two steps (lines 133-134). Every access is a CHM operation or a volatile
  field, so this is an interleaving bug and needs no weak memory (and no herd or jcstress test).
- Contract: "[ReferenceQueueRetainedObjectTracker] is thread safe." (`ReferenceQueueRetainedObjectTracker.kt:16`);
  "[ObjectWatcher] is thread safe." (`ObjectWatcher.kt:16`); `TrackedObjectReachability.isRetained`: "true if the
  track object has been marked as retained and is currently strongly reachable" (`TrackedObjectReachability.kt:16`),
  `isStronglyReachable`: "true if the tracked object is currently strongly reachable" (line 5). The observed pair
  says the object is marked retained (nothing un-marks it but the clear), currently strongly reachable, and not
  retained. In 2.14, the newest stable release, `ObjectWatcher` held the same map under its monitor
  (`@Synchronized` `clearObjectsWatchedBefore`, `moveToRetained` and count getters, `ObjectWatcher.kt:59-90, 169,
  184` of the 2.14 sources jar); the 3.0 rewrite (`16ab2432` "Refactor reachability APIs", 2024-01-04, first in
  3.0-alpha-1) moved to a `ConcurrentHashMap` without the lock.
- Impact: small. LeakCanary clears on its background handler thread (`HeapDumpTrigger.kt:196`) and reads
  `retainedObjectCount` on the same thread, so its own readers never overlap the clear. The main thread's retained
  checks can run inside the window; they then call the listener once more for an object that is being dropped, which
  alone is explained by the order "check, then clear" (`ObjectWatcherRacesTest` scenario 1 passes). A user of the
  public `RetainedObjectTracker`/`TrackedObjectReachability` API who reads from another thread sees the half-cleared
  state.
- Hardware: not needed; all three checkers reproduce it as an interleaving.
- Upstream: not found. Issue and pull-request searches (`gh api search/issues`, `repo:square/leakcanary`, 2026-12-12)
  for `clearObjectsTrackedBefore`, `clearObjectsWatchedBefore`, `ReferenceQueueRetainedObjectTracker`,
  "ObjectWatcher race" and "ObjectWatcher thread safe" return nothing related. `docs/design.md` at the pinned commit
  says nothing about the atomicity of the clears. Code unchanged on `main`.
- Confidence: high that the behaviour is real (the classic trace shows it step by step, three checkers agree, the
  source explains it); low to medium that the maintainers call it a bug, because the window is transient and
  LeakCanary's own code does not read across it. A fix is cheap: remove each entry before clearing its reference
  (`watchedObjects.remove(key)?.clear()`), which makes a reader see either the whole entry or none.

## Tool gaps and limitations met

- **G1. okio 2.2.2's `okio.Buffer` fails Lincheck's control-flow analysis and runs uninstrumented** (false failure and
  hang). Every run of `HprofHeapGraphReadTest` with okio 2.2.2 logs `[WARN] Unable to transform okio/Buffer,
  proceeding without instrumentation` with `IllegalArgumentException: Jump edge must be produced by the last opcode
  of the source block: source=B29, target=B13, last=227, jumpIdx=222` (`BasicBlockControlFlowGraph.validateEdgeInvariants`,
  reached from `ManagedStrategy.beforeNewObjectCreation` for `RandomAccessHprofReader$BufferedRecordReader`).
  `sc` and `jmm` then report an impossible result: `nextValue(0): KotlinNullPointerException` (thrown in
  `okio.Segment.pop`, `Segment.kt:87`, from `Buffer.readByteArray`) with `nextValue(1)` hung; `classic` timed out in
  scenario 1. Logs: `out/logs/okio-2.2.2/HprofHeapGraphReadTest.{classic,sc,jmm}.log`. The same message as penpot's G2
  (Clojure bytecode with dead code after a `goto`), seen here for the first time on Kotlin-compiled library code.
  Workaround used: okio-jvm 3.18.2, whose `Buffer` instruments. Not reduced further.
- **G2. `ConcurrentModificationException` in `SnapshotTracker.restoreValues`** (crash), the same stack as zxing's G1
  (`SnapshotTracker.kt:335` ← `:132` ← `ManagedStrategy.restoreMemorySnapshot` ← `runInvocation(ManagedStrategy.kt:250)`).
  `HprofHeapGraphReadTest` `jmm` with okio 3.18.2 crashed this way after 89 s in scenario 1
  (`out/logs/HprofHeapGraphReadTest.jmm.log`); zxing's reading is that an invocation ran past the 30 s invocation
  timeout and a still-running thread then changed the tracked objects during the restore.
- **G3. Shark record reads are too slow for the checkers** (timeouts, L26 partly fixed). With the index built once and
  `invocationTimeoutMs = 100_000`, `classic` needs about 0.8 s per invocation (400 invocations in 330 s) and `jmm` does
  not finish the custom scenario (`nextValue(0) ‖ nextValue(1)`, post `value(2)`) in 400 s. With the index built per
  invocation, `sc` and `classic` timed out in scenario 1 after 120 s. A read touches the synchronized `LruCache`, the
  `ConcurrentLinkedQueue` pool, okio's `Buffer` and its static `SegmentPool` (8 KiB segments). Which of them costs the
  time was not measured. So shark's concurrent reads have a `classic` pass only.
- The tracker and watcher random tests time out under `sc`/`jmm` in scenarios with two parallel map updates
  (`watch() ‖ watch()`, clears against `watch`). `GraphContextTest` times out under `jmm` in its fifth scenario. Same
  L26 slowness on `ConcurrentHashMap`-heavy code.
- `[WARN] Failed to get object field offset for field arg$1` in every log (lambda fields of the tests' clocks and
  listeners). No effect seen.

## Notes

- `HprofHeapGraphReadTest` is kept with both sets of logs (okio 2.2.2 in `out/logs/okio-2.2.2/`, okio 3.18.2 in
  `out/logs/`). `HprofHeapGraphSharedIndexTest` was written after them, with the index built once and opened per
  invocation (`HprofIndex.openHeapGraph()`: a fresh cache, reader pool and source each time). That follows the
  documented split: "Building an index with [indexHprof] should happen on a single thread, but the index that comes
  out of it is read only and can then be read from several threads at the same time" (`HprofInMemoryIndex.kt:72-73`).
  Both read the dump once, single threaded, in a static initializer and check the values 10, 11, 12.
- `lib/local-src.jar` (shark-hprof + shark-graph, 181 classes) was compiled against okio 2.2.2; `okio-2.2.2.jar` was
  removed from `lib/` before the okio 3.18.2 runs. okio 3 keeps okio 2's JVM API, and the single-threaded check in the
  static initializers passed with it.
- `sources/okio/` holds the 2.2.2 sources jar overwritten in part by the 3.18.2 one; not used for any line number.
- The random tests use the test classes as the sequential specification. `RetainedObjectTrackerTest` and
  `FindingTrackerClearWindowTest` share `TrackerFixture` (in `RetainedObjectTrackerTest.kt`); the triggers live in an
  `AtomicReferenceArray` so that the test's own bookkeeping adds no race.
- The upstream sparse clone (`upstream/`) was deleted at the end; `upstream-files.txt` lists the source files of the
  pinned commit.
