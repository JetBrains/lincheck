# bazelbuild/bazel — upstream sources at `241f456ccc8c3114e1459b4e915d8a2573e27221` (master, no Maven artifact)

Third run, rank 70. Bazel's Java code is not published as a library, so the sources of the pinned commit (still the
head of `master` when cloned) were read from a sparse clone of `src/main/java` (3,110 Java files).
The ten files the tests need were copied **unmodified** into `java-src/` (checked with `cmp`) and compiled with
`hunt-javac` against `guava:33.7.2-jre`, `failureaccess:1.0.3`, `error_prone_annotations:2.50.0` and
`jsr305:3.0.2`, the versions pinned in Bazel's `MODULE.bazel`. No stubs.

**JDK 21 with `--enable-preview`.** `ReaderPreferringReadWriteLock.java:114` declares an unnamed variable
(`var _ = ...`, Java 22; a preview feature of Java 21). The sources were compiled with
`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 JDK_JAVAC_OPTIONS="--release 21 --enable-preview" bin/hunt-javac repos/bazel`
(only that class is marked as using preview features), the tests with `HUNT_JAVA_HOME=...21... bin/hunt-compile`, and
every run with `HUNT_JAVA_HOME=...21... HUNT_JVM_ARGS="--enable-preview"`.
18 of the 18 `hunt-*` calls used (list under Notes); no jcstress run. `upstream/` was deleted at the end;
`upstream-files.txt` lists all JVM source files of the commit.

## Scope

Survey: the grep of `GUIDE-RUN3.md` §2 over `src/main/java`, ranked per file, plus a grep for the relaxed-access API
(`lazySet`, `setRelease`, `getAcquire`, `getOpaque`/`setOpaque`, `getPlain`/`setPlain`, `compareAndExchange`,
`VarHandle`, field updaters). Most of Bazel's concurrency is `synchronized` or `ConcurrentHashMap` code inside the
build engine (Skyframe, action execution, remote execution, the UI), which cannot be built without a running server.
The self-contained primitives live in `lib/concurrent` and a few utilities around it. The brief's hints are partly
stale: `ConcurrentFifo`, `PriorityWorkerPool`, `TieredPriorityExecutor` and `RefCountedKeyedLocker` no longer exist at
this commit (the tiered executor was removed); `MultisetSemaphore`, `StripedKeyedLocker`, `AbstractQueueVisitor` and
the Skyframe node entries do.

Tested (4 structures, in the order of `GUIDE.md` §3a):

1. **`lib.concurrent.EagerRequestBatcher`**, "a lock-free, asynchronous request batcher" (`EagerRequestBatcher.java:35`).
   Submitters reserve a slot with a CAS on a packed size/refcount `long`, store the request with a **plain** array
   store, and the buffer is detached by a CAS of the volatile `state` field; `State` has two **plain** fields and its
   unpublished instances are mutated in place across CAS retries (lines 64-81, 168-285). Categories 2 and 4.
   Tested twice: through the public factory and Guava's `Multiplexer` adapter (`EagerRequestBatcherTest`), and with the
   package-private constructor and a recording `BatchExecutionStrategy` (`EagerRequestBatcherCoreTest`), whose
   bookkeeping is lock-free so that `sc`/`jmm` finish. No in-tree caller at this commit (`RequestBatching` is its
   only user); it is the newest code of the package. → no finding.
2. **`lib.concurrent.MultisetSemaphore`** (`NaiveMultisetSemaphore`, built by `newBuilder().maxNumUniqueValues(k)`):
   a `synchronized` multiset plus a `java.util.concurrent.Semaphore` whose permits are acquired **outside** the lock,
   with a recount afterwards (lines 150-175). Category (b) of `GUIDE-RUN3.md` §2.3, `@ThreadSafe`, with an explicit
   atomicity contract. → **F1**.
3. **`lib.remote.ReaderPreferringReadWriteLock`**, the per-action lock of `RemoteRewoundActionSynchronizer`: a volatile
   `int` updated by VarHandle CASes, with monitor `wait`/`notifyAll` for blocked writers and readers (lines 54-127).
   Own lock-based coordination with a flag-then-check hand-off (the writer records `WRITER_WAITING`, the last reader
   wakes it). → no finding.
4. **`lib.concurrent.QuiescingFutureTask`** (base `AbstractQuiescingFuture`): a Guava `AbstractFuture` that counts
   in-flight subtasks with VarHandle `getAndAdd`, keeps the first exception via `setException` and later ones in a
   `ConcurrentLinkedQueue` created with **`getAcquire`** + CAS (lines 143-233), and runs `getValue()` or
   `doneWithError()` at quiescence. `QuiescingFuture` and `AccumulatingQuiescingFuture` share the base and were not
   tested separately. → no finding in the scenarios that ran; one scenario was a wrong test.

Left out (details in the inventory): `TaskDeduplicator` (reviewed; budget), `CancellableTask` (interrupts the
executing thread, which would be a Lincheck worker), `TaskGroup` and the queue visitors (start threads or need a
`ForkJoinPool`), the Skyframe node entries (no stand-alone contract; large closure), `DeserializationCache`
(`WeakReference` entries whose `clear`/`refersTo` are native), `RemoteRewoundActionSynchronizer` itself (needs the
Skyframe graph and artifacts; its lock is structure 3), and the static opaque-access caches (static state, immutable
values).

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `lib.concurrent.EagerRequestBatcher` | buffer | VarHandle CAS on volatile `state` and on a volatile packed `long`; plain `State` fields; plain `Object[]` slots | `tests/EagerRequestBatcherTest.kt`, `tests/EagerRequestBatcherCoreTest.kt` |
| `lib.concurrent.RequestBatching` (`Operation`, multiplexer adapters) | future | Guava `AbstractFuture`, `Futures.addCallback`, `whenAllComplete` | through `tests/EagerRequestBatcherTest.kt` (`MultiplexerAdapter`) |
| `lib.concurrent.MultisetSemaphore` (`NaiveMultisetSemaphore`) | lock | `synchronized` multiset + `Semaphore` acquired outside the lock | `tests/MultisetSemaphoreTest.kt`, `tests/FindingMultisetSemaphoreSpuriousBlockTest.kt` |
| `lib.remote.ReaderPreferringReadWriteLock` | lock | VarHandle CAS on volatile `int` + monitor `wait`/`notifyAll` | `tests/ReaderPreferringReadWriteLockTest.kt` (incl. `ReaderPreferenceLitmusTest`) |
| `lib.concurrent.QuiescingFutureTask` / `AbstractQuiescingFuture` | future / counter | VarHandle `getAndAdd` on volatile `int`, `getAcquire` + CAS lazy `ConcurrentLinkedQueue`, VarHandle CAS state, Guava `AbstractFuture` | `tests/QuiescingFutureTaskTest.kt` |
| `lib.concurrent.QuiescingFuture`, `AccumulatingQuiescingFuture` | future / counter | same base as above | no: same code as `QuiescingFutureTask`'s base |
| `lib.concurrent.TaskDeduplicator` (`RefcountedFuture`, `IndividuallyCancelableFuture`) | registry / future | `ConcurrentHashMap.compute` + `AtomicInteger.updateAndGet` refcount + volatile flag + Guava futures | no: budget (4 structures); reviewed, no suspicion |
| `lib.concurrent.CancellableTask` | state machine | `synchronized` phases + `CountDownLatch` + `Thread.interrupt` | no: interrupts the executing (Lincheck) thread; budget |
| `lib.concurrent.IncrementableCountDownLatch` | lock | AQS shared mode, CAS on state | no: a `CountDownLatch` copy with a CAS increment; budget |
| `lib.concurrent.SettableFutureKeyedValue` | future | VarHandle CAS on a plain `boolean`, Guava `AbstractFuture` | no: one ownership CAS; the plain flag is read by the owning thread only |
| `lib.concurrent.TaskGroup` | scheduler | `AtomicBoolean`, `IncrementableCountDownLatch`, concurrent thread set, volatile results | no: starts one (virtual) thread per subtask |
| `lib.concurrent.AbstractQueueVisitor`, `QuiescingTask`, `MultiExecutorQueueVisitor`, `ForkJoinQuiescingExecutor` | scheduler | atomics, volatile flags, field updater, thread pools / `ForkJoinPool` | no: needs real thread pools |
| `lib.concurrent.WorkStealingThreadPoolExecutor` | pool | `ThreadPoolExecutor` subclass | no: real threads |
| `lib.concurrent.BlockingStack` | queue | delegates to `LinkedBlockingDeque` | no: only delegates |
| `lib.concurrent.FastHotKeyAtomicLongMap` | counter | `ConcurrentHashMap` of `AtomicLong` | no: only delegates; `clear()` documented as orphaning counters |
| `lib.concurrent.StripedKeyedLocker` | lock | Guava `Striped<ReadWriteLock>` + `AtomicBoolean` close guard | no: thin wrapper |
| `lib.concurrent.PooledInterner` | cache | Guava weak interner read reflectively, static instance set | no: reflection on Guava internals, static registry, weak references |
| `lib.concurrent.safeexecutor.SafeExecutorOwner`, `SafeCallbackListener` | pool | `ExecutorService` + virtual-thread rejection dispatcher | no: real thread pools |
| `lib.remote.RemoteRewoundActionSynchronizer` | lock / registry | Dekker-style registration (concurrent set + `VarHandle.fullFence` + volatile double-checked Caffeine cache), monitors | no: needs Skyframe graph, artifacts, Caffeine weak values, `Profiler` singleton; its lock is tested |
| `lib.remote.util.AsyncTaskCache` | cache | `synchronized` + RxJava subjects | no: RxJava-based; budget |
| `skyframe.AbstractInMemoryNodeEntry`, `IncrementalInMemoryNodeEntry`, `NonIncrementalInMemoryNodeEntry` | state machine | `synchronized` methods + volatile `value`/`dirtyBuildingState`/`version` for unsynchronized readers | no: needs the `SkyKey`/`Version`/`GroupedDeps`/`DirtyBuildingState` closure and Skyframe's phase protocol |
| `lib.skyframe.serialization.DeserializationCache` | cache | segment monitors + lock-free reads of `AtomicReferenceArray` tables, rehash published by a volatile write | no: `WeakReference` entries (`clear`/`refersTo` are native, not modelled); budget |
| `lib.skyframe.SkyframeTransitiveTargetCounter` | counter | `compareAndExchange` on chunk array, VarHandle `int[]` `getAndAdd`, `CountedCompleter` | no: needs a `ForkJoinPool` and the Skyframe graph |
| `lib.actions.cache.PersistentPathFragmentIndexer` | map | `ReentrantLock` writers, lock-free readers of a volatile `AtomicReferenceArray` copied with `setPlain` | no: needs `PersistentIndexMap` on a file system |
| `lib.cmdline.LabelNameDeduper`, `lib.skyframe.serialization.strings.UnsafeStringCodec`, `net.starlark.java.eval.StarlarkInt` (small-int cache) | cache | static `AtomicReferenceArray` with `getOpaque`/`setOpaque` of `String`s / final-field objects | no: static state; immutable values with final fields; lossy by design ("deduping efficacy is non-deterministic", `LabelNameDeduper.java:23-24`) |
| `lib.skyframe.serialization.analysis.NestedMatchMemoizingLookup`, `InvalidationDataInfoOrFuture`, `lib.skyframe.serialization.WriteStatuses` | future / counter | VarHandle CAS min-updates and refcounts over Guava futures | no: deep in the serialization layer; budget |
| `lib.collect.nestedset.DigestDeduper` | other | plain arrays | no: "This class is not thread safe" (`DigestDeduper.java:28`) |

## Results

Checker timeout 120-150 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails.
All tests are custom scenarios except the 4 random scenarios of `ReaderPreferringReadWriteLockTest`
(2 threads × 2 operations, 1 before, 1 after).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| EagerRequestBatcherTest | com.google.devtools.build.lib.concurrent.EagerRequestBatcher | submit, completeBatches (public factory, Guava multiplexer adapter); @Validate | PASS (600 inv.) | TIMEOUT | TIMEOUT | NO-FINDING (sc/jmm incomplete) |
| EagerRequestBatcherCoreTest | com.google.devtools.build.lib.concurrent.EagerRequestBatcher | submit, completeBatches (package-private constructor, recording strategy); @Validate | not run | not run | PASS (428 inv., 2 of 3 exhausted) | NO-FINDING |
| MultisetSemaphoreTest | com.google.devtools.build.lib.concurrent.MultisetSemaphore | acquire(x) = acquireAll({x}), release(x); K = 1 | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingMultisetSemaphoreSpuriousBlockTest | com.google.devtools.build.lib.concurrent.MultisetSemaphore | acquire(2) ‖ acquire(2); K = 1 | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ReaderPreferringReadWriteLockTest | com.google.devtools.build.lib.remote.ReaderPreferringReadWriteLock | read (pair under read lock), write (pair increment under write lock); 2 three-thread scenarios | not run | not run | PASS (2400 inv.) | NO-FINDING |
| ReaderPreferenceLitmusTest | com.google.devtools.build.lib.remote.ReaderPreferringReadWriteLock | R1 holds the read lock until R2 got it, W waits (litmus) | PASS (300 inv.) | FAIL* | FAIL* | NO-FINDING (*WRONG-TEST check, fixed) |
| QuiescingFutureTaskTest | com.google.devtools.build.lib.concurrent.QuiescingFutureTask | start(failMask), runSubtask, cancel, outcome | FAIL* | FAIL* | FAIL* | NO-FINDING in scenarios 1-2 (*scenario 3 WRONG-TEST, removed) |

\* `ReaderPreferenceLitmusTest`: the only failing check was the test's own completeness check
(`values.size >= 1000`); the invocation budget of 1000 also counts inconsistent executions. Under `jmm` 777 of 999
invocations were consistent, under `sc` 782; every outcome was `free` (the lock is free afterwards), with no
deadlock, no exception, no blocked execution. The check was relaxed to `>= 500` after the run (the logged data
satisfies it); the fixed test was not re-run.
\* `QuiescingFutureTaskTest`: all three checkers failed in scenario 3 (`start(0) ‖ runSubtask(), runSubtask()`) with
`runSubtask(): true` then `runSubtask(): false`. That is the test's fault: `runSubtask()` observes the subtask queue
while `start()` is still filling it one subtask at a time, which no sequential order of the two operations explains.
Scenarios 1 (two failing subtasks race for the primary cause) and 2 (two failures race to create the
secondary-cause queue) ran before it without a failure under all three checkers. Scenario 3 was removed from the file
after the run; scenario 4 (a failure racing with `cancel()`) was never reached.

## Findings

### F1. `MultisetSemaphore.acquireAll` blocks forever for a value another thread already holds — BUG-SC
- Test: `tests/FindingMultisetSemaphoreSpuriousBlockTest.kt`; logs:
  `out/logs/FindingMultisetSemaphoreSpuriousBlockTest.{jmm,sc,classic}.log`. The structure test
  `MultisetSemaphoreTest` found it first (its second scenario, minimized by Lincheck to the same two calls).
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and observed results (`maxNumUniqueValues(1)`; post part: `release(2)`, `release(2)`, never reached):

  | Thread 1 | Thread 2 |
  |---|---|
  | acquire(2): void | acquire(2): \<hung\> |

  (`classic` shows the mirror image.) Lincheck: "The execution has hung" under all three checkers. In any sequential
  order the second `acquireAll({2})` finds 2 in the multiset, needs 0 permits and returns.
- Explanation: `NaiveMultisetSemaphore.acquireAll` (`MultisetSemaphore.java:150-175`) counts the values missing from
  the multiset inside `synchronized (lock)` (lines 152-154, `computeNumNeededPermitsLocked` lines 177-182), leaves the
  lock, and calls `semaphore.acquire(oldNumNeededPermits)` (line 156); only afterwards does it recount under the lock
  and correct a stale count (lines 157-167) or add the values (line 170). Both threads count "1 missing" before either
  adds 2; thread 1 takes the single permit, recounts 1 and adds 2; thread 2 parks in `Semaphore.acquire(1)` and
  never reaches the recount that would tell it it needs nothing.
  The classic trace shows the window with the roles swapped:
  thread 2 counts 1 and takes the permit (line 156); before it recounts and adds 2, thread 1 counts 1 as well and
  parks in `Semaphore.acquire(1)` (`AbstractQueuedSynchronizer.acquire`); thread 2 then recounts, adds 2 and returns.
  Plain interleaving; no relaxed memory involved.
- Contract: "`acquireAll(valuesToAcquire)` atomically does the following: Computes `m`, the number of values in
  `valuesToAcquire` that are not currently in the backing Multiset. Adds `valuesToAcquire` to the backing Multiset.
  Blocks until `m` permits are available [...]" (`MultisetSemaphore.java:37-43`, class `@ThreadSafe`, line 31).
  Upstream's own unit test states the property for a serial caller: "when we attempt to acquire permits for 2 of
  those same unique values, we don't block forever" (`src/test/java/com/google/devtools/build/lib/concurrent/MultisetSemaphoreTest.java:62-64`
  at the pinned commit). The code comment at lines 160-164 shows the race was meant to be handled ("another thread won
  the race to acquire the first usage of one of the values [...] we either acquired too many or too few permits").
- Impact: in Bazel's own tree the bounded semaphore is never built (`SkyQueryEnvironment.makeFreshPackageMultisetSemaphore`,
  `TargetPatternFunction` and `PostAnalysisQueryEnvironment` use `MultisetSemaphore.unbounded()`); subclasses (Google's
  internal query environment) may override it. Its callers release what they acquire, so there the second thread
  waits until the holder releases the value although it should not wait at all; it waits forever only if the holder
  waits for it.
- Hardware: not needed; an ordinary interleaving.
- Upstream: not found. GitHub issue search for `MultisetSemaphore` finds nothing related; the file's last functional
  change is `ce170540ba` "Fix MultisetSemaphore" (2018-08-13), which introduced this acquire-then-recount algorithm to
  fix a deadlock of the earlier add-then-acquire version (b/112412784, an `@Ignore`d test it re-enabled); the Javadoc
  still describes the earlier order. Unchanged on master (the pinned commit was master's head).
- Confidence: high that the behaviour is real (all three checkers, minimal scenario, explained line by line).
  Medium that upstream would call it a bug: the contract is explicit and their test states the property, but no
  in-tree caller uses the bounded variant and the effect is a wait, not a deadlock, under their usage.

No candidate for the other structures. `EagerRequestBatcher` and `ReaderPreferringReadWriteLock` passed `jmm`
(executions bounded, see the counts). `EagerRequestBatcher` keeps its plain `State` fields and slot stores behind
volatile CASes/`getAndAdd`s on both sides, so the relaxed model has nothing to reorder there.

## Tool gaps and limitations met

- **Monitors in the test's own bookkeeping make `sc`/`jmm` unusable** (known, L26 "lock-heavy code is slow under
  sc/jmm", partly fixed). `EagerRequestBatcherTest` (Guava futures + `synchronized` bookkeeping) did not finish its
  first scenario under `sc` or `jmm` in 120 s (6 random + 2 custom scenarios × 1000) nor in 150 s (2 custom × 300),
  while `classic` passed 600 invocations in 62 s. The first `EagerRequestBatcherCoreTest` (recording strategy, still
  `synchronized` bookkeeping) timed out the same way (`out/logs/superseded/`). With atomics instead of monitors
  (and no Guava listener machinery) the same scenarios passed `jmm` in 42 s with 2 of 3 scenarios exhausted. No new
  reproducer: the behaviour matches L26.
- `[WARN] Failed to get object field offset for field arg$1` (lambda capture fields, e.g. the method reference
  `actualValues::add` and `EagerRequestBatcher.this::onBatchDone`) appears in every log; no effect on the results seen.
- No `Failed to retransform`, `VerifyError` or `completed=0` in any log.

## Notes

- **Wrong tests, fixed after their runs** (see the footnotes under Results): the completeness check of
  `ReaderPreferenceLitmusTest`, and scenario 3 of `QuiescingFutureTaskTest`. Neither fixed version was re-run (the
  budget was spent).
- **Logs**: the first `EagerRequestBatcherTest` run (6 random + 2 custom scenarios × 1000, maxBatchSize 3, 120 s:
  TIMEOUT under all three checkers) was overwritten by the second run (current file). `out/logs/superseded/` keeps the
  `ClassNotFoundException` crash of a call made with the short class name (`EagerRequestBatcherTest.*.log`) and the
  first, monitor-based `EagerRequestBatcherCoreTest` (jmm, sc TIMEOUT at 150 s; classic PASS, 900 invocations).
- **Test design**: the batcher tests return `Unit` from every operation and check, in a `@Validate` function after
  completing every batch in flight, that each submitted request was dispatched in exactly one batch of 1..maxBatchSize
  requests (and, through the Guava adapter, answered). `MultisetSemaphore` is tested with custom scenarios only
  because `releaseAll` may only release held values and no sequential order may block.
- `RemoteRewoundActionSynchronizer`'s registration protocol (consumer: add to a concurrent set, `VarHandle.fullFence()`,
  read the volatile `fineLocks`; rewinder: publish `fineLocks`, `fullFence()`, scan the set) is a store-buffering
  shape, but both sides already use volatile/CAS accesses (concurrent set, volatile field), so it is sound even without
  the fences.
- `hunt-*` calls (18): 1 fetch, 1 javac, 6 compiles (two had Kotlin errors: a nullability mismatch and a public
  function exposing the package-private `RequestBatching.Operation`, fixed with a file-private class), 10 run-class
  (MultisetSemaphoreTest; EagerRequestBatcherTest ×3, one with the wrong class name; EagerRequestBatcherCoreTest ×2;
  ReaderPreferringReadWriteLockTest; QuiescingFutureTaskTest; FindingMultisetSemaphoreSpuriousBlockTest;
  ReaderPreferenceLitmusTest). `hunt-run-class` ran `classic` for the finding test because `sc` failed.
