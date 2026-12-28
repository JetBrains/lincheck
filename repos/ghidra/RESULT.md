# NationalSecurityAgency/ghidra — upstream sources at `89a3e1f6f0cf3749f0e894f9dd4cce771955dde7` (master, no Maven artifact)

Third run, rank 1. Ghidra is not published on Maven Central, so the sources of the pinned commit (still the head of
`master` when cloned) were read from a sparse clone. The 26 files the tests need were copied **unmodified** into
`java-src/` (checked with `cmp`) and compiled with `hunt-javac`, against `commons-collections4:4.6.0` and
`commons-lang3:3.20.0`, the versions in `Ghidra/Framework/Generic/build.gradle`. No stubs.
`scripts/closure.py` computes the file set (the import and same-package closure of the tested classes,
listed in `scripts/closure.txt`). JDK 17. 16 of the 18 `hunt-*` calls used, no jcstress run.
`upstream/` was deleted at the end. `upstream-files.txt` lists all JVM source files of the commit.

## Scope

Survey: the grep of `GUIDE-RUN3.md` §2 over the production Java sources of `Ghidra/Framework`, `Ghidra/Features`
and `Ghidra/Debug` (about 12,800 files under `src/main/java`), then ranked per module.
There is no relaxed-access API anywhere: no `VarHandle`, `Unsafe`, field updater, `lazySet`, `setRelease` or
`getAcquire`. A grep for these finds only Swing's `setOpaque` and one `VarHandle` import in PyGhidra reflection code.
Almost all of Ghidra's own coordination is `synchronized` or `ghidra.util.Lock`
(a thin `ReentrantReadWriteLock` subclass) around database, GUI, file-system and thread-pool code.
The candidates the hunt can test are the small, self-contained utilities of `Framework/Generic`,
where some readers skip the lock on purpose.

Tested (3 structures):

1. **`ghidra.util.datastruct.CopyOnWriteWeakSet`**, created through the public
   `WeakDataStructureFactory.createCopyOnWriteWeakSet()`. Writers are `synchronized` and publish a new `WeakHashMap`
   through the **plain** field `WeakSet.weakHashStorage`. `contains`, `size`, `isEmpty` and `iterator` read it
   without the lock. This is category 2 of GUIDE §3a and the only racy plain publication I found in a class meant for
   concurrent use. 28 calls of the factory method in Ghidra. → **F1**.
2. **`ghidra.async.AsyncReference`**, the observable value of the async utilities, used by the debugger. Every
   method is `synchronized`, except that `addChangeListener` copies the listener list **before** it takes the
   monitor. That is a check-then-act on shared state, and also a plain read of a field written under the lock.
   → **F2** (interleaving) and **F3** (relaxed memory).
3. **`ghidra.util.datastruct.ThreadSafeListenerStorage`**, the storage behind the public `ListenerSet`
   (created in 23 production files),
   "thread safe, allowing adding and removing listeners while events are being fired" (`ListenerSet.java:27-28`).
   Iteration runs outside the monitor, and an `AtomicInteger` iterator count tells the `synchronized` writers to copy
   instead of mutating in place (category 3: flag-then-check). Tested directly, because `ListenerSet` dispatches
   through a `java.lang.reflect.Proxy` (addendum B3). → no finding; `sc`/`jmm` TIMEOUT on one random scenario.

The fourth slot was meant for `ghidra.program.database.DbCache` + `DbObject`, the lock-free fast path of every
program-database object lookup. It cannot be compiled: it uses the unnamed variable `_` (Java 22+,
`DbCache.java:99` and `:161`). Ghidra master needs JDK 25 (`application.java.min=25`), and the kit has JDK 17 and 21.
The class is new in 12.2 (absent from `Ghidra_12.1.4_build`), and 12.2 needs JDK 25 as well. Editing the line
would mean modifying the library, so it was dropped (see the inventory).

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `ghidra.util.datastruct.CopyOnWriteWeakSet` (Generic) | listeners | `synchronized` writers copy a `WeakHashMap` and publish it through a plain field; unlocked readers | `tests/CopyOnWriteWeakSetTest.kt`, `tests/FindingCowWeakSetSizeTest.kt` |
| `ghidra.async.AsyncReference` (Generic) | listeners / state machine | `synchronized`; copy-on-write listener list, copied outside the monitor in `addChangeListener` | `tests/AsyncReferenceTest.kt`, `tests/FindingAsyncReferenceLostListenerTest.kt`, `tests/FindingAsyncReferenceNpeTest.kt` |
| `ghidra.util.datastruct.ThreadSafeListenerStorage` / `ListenerSet` (Generic) | listeners | `synchronized` + `AtomicInteger` iterator count; iteration outside the monitor; `Proxy` dispatch in `ListenerSet` | `tests/ThreadSafeListenerStorageTest.kt` (storage only) |
| `ghidra.program.database.DbCache`, `DbObject` (SoftwareModeling) | cache | `volatile` modification counts, lock-free validity check, `WeakReferenceCache`, `ghidra.util.Lock` | no: Java 22+ syntax (`_`, `DbCache.java:99`, `:161`); master needs JDK 25, the kit has 17/21 |
| `generic.concurrent.ConcurrentQ`, `ProgressTracker`, `FutureTaskMonitor`, `QResult` (Generic) | work queue | `ReentrantLock` + 2 `Condition`s, `volatile` progress fields, `synchronized` listener chains | no: needs a `GThreadPool` (a `ThreadPoolExecutor` with real threads) |
| `generic.concurrent.GThreadPool` (Utility) | pool | `ThreadPoolExecutor` | no: real threads |
| `generic.concurrent.ConcurrentListenerSet` (Generic) | listeners | delegates to `ConcurrentHashMap` | no: only delegates |
| `generic.concurrent.ReentryGuard` (Generic) | other | plain fields | no: "This implementation is *not* thread safe" (`ReentryGuard.java:43`) |
| `ghidra.util.datastruct.CopyOnReadWeakSet` (Generic) | listeners | every method `synchronized` | no: fully locked, weak references |
| `ghidra.util.datastruct.LRUMap`, `FixedSizeHashMap`, `WeakValueHashMap`, `AbstractWeakValueMap`, `SoftCacheMap` (Generic) | map / cache | no synchronization | no: not thread-safe ("Note: this class is not thread safe", `LRUMap.java:38`) |
| `ghidra.util.datastruct.ObjectCache`, `WeakStore` (Generic) | cache | `synchronized`, weak references | no: fully locked, GC-dependent |
| `generic.cache.WeakReferenceCache` (Generic) | cache | `synchronized`, weak references | no: "All public methods are synchronized" (`WeakReferenceCache.java:31`) |
| `generic.cache.CachingPool` (Generic) | pool | `synchronized` + cleanup task on the static `GTimer` thread | no: locked; the cleanup runs on a timer thread (see Notes) |
| `generic.cache.FixedSizeMRUCachingFactory` (Generic) | cache | unsynchronized `LRUMap` | no: not thread-safe |
| `ghidra.util.timer.GTimerCache` (Generic) | cache | `synchronized` + `GTimer` + `System.currentTimeMillis` | no: locked, timer thread, wall clock |
| `ghidra.async.AsyncLazyValue`, `AsyncLazyMap` (Generic) | lazy init / cache | `synchronized` + `CompletableFuture` callbacks | no: fully locked; budget (see Notes) |
| `ghidra.async.AsyncDebouncer`, `AsyncTimer` (Generic) | scheduler | `synchronized` + `java.util.Timer` | no: timer thread |
| `ghidra.async.AsyncFence`, `AsyncPairingQueue` (Generic) | other / queue | `synchronized` + `CompletableFuture` | no: locked; budget |
| `ghidra.util.task.TaskMonitorAdapter` (Generic) | state machine | `volatile` cancel flag, `synchronized` transitions | no: locked |
| `ghidra.util.task.WrappingTaskMonitor` (Generic) | other | plain `delegate` field read without the lock | no: unsynchronized by documented design ("we do not synchronize the methods of this class", lines 27-30) |
| `ghidra.util.worker.AbstractWorker`, `Worker`, `PriorityWorker`, `Job` (Generic) | work queue | `ConcurrentQ`, `volatile` flags | no: thread pool |
| `ghidra.util.graph.AbstractDependencyGraph` (Generic) | other | every method `synchronized` | no: fully locked |
| `ghidra.generic.util.datastruct.SemisparseByteArray` (Emulation) | buffer | every method `synchronized` | no: fully locked |
| `ghidra.util.Lock` (Project) | lock | subclass of `ReentrantReadWriteLock` | no: thin wrapper |
| `ghidra.trace.util.CopyOnWrite.AbstractCowMap` / `HashCowMap` / `WeakHashCowSet` (Framework-TraceModeling) | map | `AtomicReference.getAndUpdate` over copied `HashMap`s | no: CAS only (category 4), budget; the set keys by `System.identityHashCode`, constant under the checker (see Notes) |
| `ghidra.app.plugin.assembler.sleigh.sem.AbstractAssemblyState` (SoftwareModeling) | lazy init | `volatile hasHash` + `volatile hash` | no: both volatile, idempotent |
| `ghidra.formats.gfilesystem.FileSystemRefManager` (Base) | registry | `synchronized` reference list | no: fully locked |
| `db.Table`, `db.DBHandle`, `db.buffers.BufferMgr` (DB) | other | `synchronized` on the database, buffer files | no: needs a database and buffer files |
| `ghidra.framework.data.*TransactionManager`, `GhidraFileData`, `ghidra.framework.task.GTaskManager` (Project) | lock / scheduler | `synchronized`, `ghidra.util.Lock`, thread pools | no: need domain objects, a project, thread pools |
| `docking.widgets.table.threaded.*`, `docking.widgets.fieldpanel.FieldPanel` (Docking) | other | Swing + worker threads | no: GUI |

## Results

Random-scenario classes: 2 threads × 2 operations, 1 before, 1 after; `CopyOnWriteWeakSetTest` and
`AsyncReferenceTest` 8 scenarios × 1000 invocations, plus the custom scenario named in the test. `Finding…` classes:
custom scenario only. Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then
`classic` if `sc` fails too; the `classic` runs of the relaxed-memory findings were started separately.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| CopyOnWriteWeakSetTest | ghidra.util.datastruct.CopyOnWriteWeakSet | add, remove, contains, size, snapshot (iteration) | not run | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingCowWeakSetSizeTest | ghidra.util.datastruct.CopyOnWriteWeakSet | add(2) ‖ contains(2), size() — litmus, all outcomes | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| AsyncReferenceTest | ghidra.async.AsyncReference | addListener, removeListener, set (returns the notified listeners), get | not run | PASS | FAIL | BUG-JMM-WEAK (F3) |
| FindingAsyncReferenceLostListenerTest | ghidra.async.AsyncReference | addListener(0) ‖ addListener(1); set(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingAsyncReferenceNpeTest | ghidra.async.AsyncReference | addListener(0) ‖ removeListener(1) | PASS | PASS | FAIL | BUG-JMM-WEAK (F3) |
| ThreadSafeListenerStorageTest | ghidra.util.datastruct.ThreadSafeListenerStorage | add, remove, size, fire (forEach), fireAndAdd (add during forEach) | PASS | TIMEOUT | TIMEOUT | NO-FINDING (partial) |

`AsyncReferenceTest` passes `sc` because none of its 8 random scenarios (all explored exhaustively) has two
concurrent adds, or an add racing a remove of a registered listener, followed by a `set`. The custom scenario of F2
targets that case. `ThreadSafeListenerStorageTest` ran twice: 8 × 1000 (logs in `out/logs/first-run/`), then
4 × 300 (`out/logs/`). Both times `sc` and `jmm` finished the custom scenario and random scenarios 2 and 3 without a
failure, then timed out inside random scenario 4: `add(2)` | `add(3), fireAndAdd(3)` ‖ `fire(), fire()` | `remove(2)`.
`classic` passed all scenarios both times (9 × 1000 and 5 × 300 invocations).

## Findings

### F1. `CopyOnWriteWeakSet`: `contains(x)` finds an element a concurrent `add(x)` just published, then `size()` returns 0 — BUG-JMM-WEAK
- Test: `tests/FindingCowWeakSetSizeTest.kt` (litmus; `explore()` collects every outcome); logs
  `out/logs/FindingCowWeakSetSizeTest.{jmm,sc,classic}.log`. First found by the custom scenario of
  `CopyOnWriteWeakSetTest` (`out/logs/CopyOnWriteWeakSetTest.jmm.log`). Plain-language write-up: `explanations/F1.md`,
  `stories/F1.json`.
- Scenario and results (`CopyOnWriteWeakSetTest`, jmm):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(2): true | contains(2): true |
  | | size(): 0 |

  Litmus histogram, all executions explored. `jmm`: 13 executions, `true/1`×1, `true/0`×3, `false/1`×2,
  `false/0`×6, `NullPointerException`×1. `sc`: 3 executions, `true/1`, `false/1`, `false/0`. `classic`: 5000
  invocations, no outcome outside {`false/0`, `true/1`, `false/1`}.
- Explanation. `add` (`synchronized`, `CopyOnWriteWeakSet.java:56-62`) copies the map (line 58) and puts the element.
  `WeakHashMap.put` stores the new entry into the table slot and then the incremented `size`, both plain stores
  (`WeakHashMap.java:470`, `:471`, JDK 17.0.21). `add` then publishes the map with a plain store into the
  non-volatile field `weakHashStorage` (line 61; field at `WeakSet.java:36`). `contains` and `size` read the field
  without the monitor (lines 96 and 91): `containsKey` reads the table and the slot (`WeakHashMap.java:356`, `:435`),
  and `size()` returns 0 as soon as it reads `size == 0` (`:366-367`). With no happens-before edge, the reader may see
  the new map and its slot but the old `size`. This is message passing through a plain field with no store-store
  order on the writer's side.
  The execution the checker *prints* reaches the outcome through a read-read incoherence: `size()` reads the field
  `size` as 1 and then as 0 (lines 366 and 369). JAM21 allows that, but no processor does
  (`herd/CowSetSizeCoRR.java.litmus` Sometimes, `herd/CowSetSizeCoRR.litmus` Arm Never). The same outcome also has
  a coherent execution, in which `size()` reads 0 once. The counts prove the checker explores it. With the writer's
  stores as above, the reader has exactly 13 rf choices up to its outcome: `contains` true needs the new map, its
  table and the new slot (1 way), and then `size()` can give 0 in three ways (old map, new map with `size` read 0
  once, or new map with `size` read 1 then 0) or 1 in one way. That matches `true/0`×3 and `true/1`×1. The
  `false` and NPE counts (8 and 1) match the same enumeration.
  The NPE outcome is a different shape: the reader sees the new map with its non-final `table` still `null`
  (`WeakHashMap.java:356`, graph in `out/logs/FindingCowWeakSetSizeTest.jmm.log`, third section). It is allowed by
  the JMM, but impossible on HotSpot: `WeakHashMap`'s constructor writes final fields, so every tier ends it with a
  barrier (`herd/CowSetTablePublish.litmus`: Arm Never). It is not part of the candidate.
- herd7. `herd/CowSetSizePublish.java.litmus`: JAM21 **Sometimes**. `herd/CowSetSizePublish.litmus`: AArch64
  **Sometimes**, with the `DMB ISHST` of the last allocation (the `WeakHashMap.Entry`) before the three stores; nothing
  orders the slot, size and publication stores after it. `herd/CowSetSizePublish.x86-litmus`: x86-TSO **Never**.
- Contract. No sentence says "thread-safe". But the class and its factory exist for multi-threaded use.
  `CopyOnWriteWeakSet.java:36-39`: "if this structure is only ever used from a single thread, like the Swing thread,
  then you do not need the overhead of this class". `WeakDataStructureFactory.java:21`: "Factory for creating
  containers to use in various threading environments". Line 50: "Use when iterations outweigh mutations", against
  line 31: "Use when all access are on a single thread". The mutators are `synchronized`. In-repo use:
  `HeadlessTimedTaskMonitor` adds listeners from the task thread (`HeadlessTimedTaskMonitor.java:128`) and iterates
  them on its `java.util.Timer` thread (lines 42-45, 122). A stale `size` also empties an iteration, because
  `WeakHashMap`'s iterator starts from `isEmpty()` (`WeakHashMap.java:781-783`). That consequence was not run.
- Hardware: not reproducible on x86 without compiler reordering (TSO keeps the stores in order); the shape needs
  store-store reordering (Arm, POWER). No jcstress run.
- Upstream: not found (GitHub issue search for `CopyOnWriteWeakSet`: 0 results). The code is identical in
  `Ghidra_12.2_build` (latest release) and in `Ghidra_11.0_build`.
- Confidence: medium. The racing accesses, the checker result, JAM21 and the Arm model agree. The contract is
  evident from the documentation and the use, not stated. A volatile `weakHashStorage` would remove the race.

### F2. `AsyncReference`: two concurrent `addChangeListener` calls, and one listener is never notified — BUG-SC
- Test: `tests/FindingAsyncReferenceLostListenerTest.kt`; logs
  `out/logs/FindingAsyncReferenceLostListenerTest.{classic,sc,jmm}.log`. Write-up: `explanations/F2.md`,
  `stories/F2.json`.
- Scenario and results (classic; `sc` and `jmm` report `set(2): [1]`, the mirror case):

  | Thread 1 | Thread 2 |
  |---|---|
  | addListener(0): void | addListener(1): void |
  | *after:* set(2): [0] | |

  `set(2)` returns the ids of the listeners it notified (the test passes a fresh list as the `cause`, which
  `set` forwards to every listener, `AsyncReference.java:223`, `:164-177`).
- Explanation: `addChangeListener` copies `listeners` and adds to the copy before it takes the monitor
  (`AsyncReference.java:277-278`), then stores the copy under the monitor (lines 279-281). The classic trace: thread 2
  copies the list, takes the monitor and is preempted. Thread 1 copies the same list and blocks on the monitor.
  Thread 2 stores [listener1]. Thread 1 stores [listener0], and listener1 is lost. `removeChangeListener` holds the
  monitor for the whole method (lines 289-295), so a concurrent remove can also be undone by a slower add.
  The random test did not hit this case (see Results).
- Contract: the class Javadoc says the reference is "useful for asynchronous computations" (line 30), and that
  "all change listener are invoked" when the value changes (lines 41-43). Every other method holds the monitor;
  `set` calls the listeners "without the lock" (line 217). Two registrations that both returned normally must both
  be notified. No explicit "thread-safe" sentence.
- Hardware: not needed (an interleaving).
- Upstream: not found. The GitHub issue search for `AsyncReference` finds only the unrelated #2591. The code is
  identical in `Ghidra_12.2_build`. In-repo users register listeners through wrappers such as
  `JdiEventHandler.addStateListener` (`JdiEventHandler.java:84`) and
  `DebuggerTraceManagerServicePlugin.addSaveTracesByDefaultChangeListener` (line 1282).
- Confidence: high that the race is real (all three checkers, classic trace). Medium for the contract.

### F3. `AsyncReference.addChangeListener` throws `NullPointerException` next to a concurrent `removeChangeListener` — BUG-JMM-WEAK
- Test: `tests/FindingAsyncReferenceNpeTest.kt`; logs `out/logs/FindingAsyncReferenceNpeTest.{jmm,sc,classic}.log`.
  First found by `AsyncReferenceTest` (jmm, `addListener(0) ‖ removeListener(0)`). Write-up: `explanations/F3.md`,
  `stories/F3.json`.
- Scenario and results (jmm; `sc` explores all 4 executions and `classic` 5000 invocations without a failure):

  | Thread 1 | Thread 2 |
  |---|---|
  | addListener(0): NullPointerException | removeListener(1): void |

- Explanation: `removeChangeListener` (holding the monitor) builds `new ArrayList<>(listeners)`. The copy constructor
  stores `elementData` (`ArrayList.java:190`, empty case). Then the method stores the copy into `listeners` with a
  plain store (`AsyncReference.java:290`, `:293`). `addChangeListener` reads `listeners` without the monitor
  (line 277). In the graph, it reads the new list (rf `T1:30`, line 293) and then that list's `elementData` from the
  allocation (`null`, `ArrayList.java:369`). `Arrays.copyOf(null, 0)` throws. This is unsafe publication of a
  non-final field through a plain store that the reader reads without the lock.
- herd7: `herd/AsyncRefListenersPublish.java.litmus` JAM21 **Sometimes**; `herd/AsyncRefListenersPublish.litmus`
  AArch64 **Sometimes** for C1/C2 code. No barrier at the exit of the `ArrayList` constructor, which writes no final
  field (`parse1.cpp:1000-1004`, `c1_GraphBuilder.cpp:1486-1490` of jdk17u). The nested `synchronized (this)` is a
  recursive lock and makes no release store. `herd/AsyncRefListenersPublish-interp.litmus` Arm **Never**: the
  interpreter issues `DMB ISHST` at every `_return`, `templateTable_aarch64.cpp:2202-2206`.
  `herd/AsyncRefListenersPublish.x86-litmus` x86-TSO **Never**.
- Contract: as F2. A registration call fails with an exception that no sequential order produces.
- Hardware: Arm/POWER with C1/C2-compiled code only; not reproducible on x86 without compiler reordering. No jcstress.
- Upstream: as F2. Same root cause as F2 (line 277 reads `listeners` outside the monitor); moving lines 277-278 into
  the `synchronized` block fixes both.
- Confidence: medium. The checker, JAM21 and the Arm model agree for compiled code. It needs a C1/C2-compiled
  `removeChangeListener` on a weakly ordered CPU, and the window is tiny.

## Tool gaps and limitations met

- **Static state created inside an explored execution** (consistent with L20, listed as partly fixed). In the first
  version of `FindingCowWeakSetSizeTest`, a lookup of the outcome `"false/0"` in a top-level `setOf(...)` failed in
  a later `explore()` pass under `jmm`, although the set contains it. The set is initialised when the file class
  is first used, inside the first explored execution. The diagnostic pass therefore printed a bogus "outside the
  specification: false/0" (`out/logs/first-run/FindingCowWeakSetSizeTest.jmm.log`). The helper now compares
  strings directly. The outcome histograms are computed outside the checker and were not affected. No reproducer
  was written (budget).
- **Slow `sc`/`jmm` explorations** (L26, partly fixed): `ThreadSafeListenerStorageTest` random scenario 4 does not
  finish within 120 s under either checker, with 1000 or 300 invocations per scenario. Every add or remove during an
  iteration copies a `HashSet`, so each execution makes many plain accesses. Recorded as TIMEOUT.
- **The relaxed model is weaker than JAM21 on hardware coherence** (addendum B1.2): the printed F1 execution uses a
  read-read incoherence on a plain field. JAM21 allows it too, so it is not a false positive. The candidate rests on
  the coherent execution (see F1).
- Harmless warnings `[WARN] Failed to get object field offset for field arg$1` (lambda captures) in several logs.
- Kit limitation, not a checker gap: Ghidra master needs JDK 25, so code using Java 22+ syntax (`DbCache`) cannot be
  compiled.

## Notes

- The classic logs of `FindingCowWeakSetSizeTest` come from the run before the helper change described above. The
  set of allowed outcomes did not change, only how the comparison is written.
- Classes compiled from upstream, unmodified: `ghidra.util.datastruct.{CopyOnWriteWeakSet, CopyOnReadWeakSet,
  ThreadUnsafeWeakSet, WeakSet, WeakDataStructureFactory, ThreadSafeListenerStorage}`,
  `ghidra.async.{AsyncReference, AsyncDebouncer, AsyncTimer, AsyncUtils, DisposedException, SwingExecutorService}`,
  `generic.cache.Factory`, `generic.concurrent.ConcurrentListenerSet`, `ghidra.util.{TriConsumer, Msg, Swing,
  SystemUtilities, ErrorLogger, DefaultErrorLogger, ErrorDisplay, ConsoleErrorDisplay, MessageType}`,
  `ghidra.util.exception.{AssertException, UnableToSwingException}`, `utilities.util.reflection.ReflectionUtilities`.
  The tests never touch `AsyncUtils`, whose static fields start a `Cleaner` thread and a work-stealing pool.
- The test elements are cached `Integer`s, which stay strongly reachable, so the weak references of
  `CopyOnWriteWeakSet` are never cleared during a run.
- Observations from reading, **not tested and not candidates** (sequential logic, outside a linearizability test that
  uses the class as its own specification):
  `CopyOnWrite.AbstractCowMap.computeIfAbsent` returns `map.getAndUpdate(...).get(key)`, the value in the *previous*
  map, so it returns `null` for a key it has just computed. No caller uses it: `AbstractWeakValueMap` calls only
  `put/get/remove/...` on its ref map.
  `AsyncLazyMap.putFuture` removes the key on an error without checking that the failed future is still the
  current one (`AsyncLazyMap.java:105-112`), unlike its success path (lines 113-118). `AsyncLazyValue.request()`
  does the same (lines 62-66). A late failure of a forgotten request can therefore drop a newer pending request.
  `CachingPool.disposeCachedItems` (lines 111-115) disposes the pooled items but leaves them in the pool. After a
  timed cleanup (`setCleanupTimeout` ≥ 0), `get()` can return a disposed item.
