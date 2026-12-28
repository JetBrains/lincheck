# micronaut-projects/micronaut-core — io.micronaut:micronaut-core:4.10.37

JDK 17. The brief's `io.micronaut:micronaut-core:5.3.0` is compiled for Java 25 (class file version 69 in all 551
classes), which neither JDK 17 nor JDK 21 loads; the newest 4.x release, 4.10.37 (class file version 61), was tested
instead, and the 5.3.0 jars and sources were removed again. The code of F1 is unchanged on the default branch 5.3.x.

## Scope
The four structures of `micronaut-core` that are shared between threads without a lock on the reader's side:

- `io.micronaut.core.util.clhm.ConcurrentLinkedHashMap` — Micronaut's fork of ConcurrentLinkedHashMap 1.4.2 (taken
  from Groovy's copy, which adds `computeIfAbsent`). It is a `ConcurrentHashMap` of nodes (`AtomicReference` to an
  immutable value-and-weight pair) plus an LRU policy kept "eventually consistent" through lossy read buffers
  (`lazySet` of slots and counters) and a write queue, drained under `evictionLock.tryLock()` and steered by a
  `drainStatus` written with `lazySet` (§3a items 1 and 3). Tested: the `ConcurrentMap` operations without eviction
  (random), one interleaving found by reading the code (F1), and the drain-status protocol with eviction (F2).
  Contract: "A hash table supporting full concurrency of retrievals" (line 51), `implements ConcurrentMap` (line 103);
  eviction is best effort: "the maximum weighted capacity to coerce the map to and may exceed it temporarily"
  (lines 1694–1695), so eviction timing is not checked for linearizability.
- `io.micronaut.core.util.CopyOnWriteMap` — "Thread-safe map that is optimized for reads" (line 39): writers copy a
  `HashMap` under `synchronized` and publish it with `VarHandle.setRelease`, readers load it with `getAcquire`
  (lines 99–105). `maxSize` 100, so the random eviction (`ThreadLocalRandom`) never runs.
- `io.micronaut.core.util.SupplierUtil.memoized` / `memoizedNonEmpty` — "Caches the result of supplier in a thread
  safe manner" (lines 30, 61): double-checked locking with a volatile flag and a plain `value` field
  ("Doesn't need to be volatile", lines 38–39, 70–71) (§3a item 2).
- `io.micronaut.core.execution.DelayedExecutionFlowImpl` (through `DelayedExecutionFlow.create()`) — a completer and a
  subscriber race on each step's volatile `output` and `next` ("set mine, then look at yours", `atomicSetOutput` /
  `atomicSetNext`, lines 245–307) with a `synchronized` deconfliction path (§3a item 3). Roles: steps are added by one
  thread (plain `tail`, line 43), so `map`/`onComplete` are in one non-parallel group; `complete()` is the
  "Single-threaded version that does not allow completing twice" (lines 69–70), so `complete`/`tryComplete` share
  the other group.

Left out: `DefaultBeanIntrospector.getIntrospections` (a double-checked lock over a non-volatile field, see Notes:
it needs `SoftServiceLoader`, class loading and static caches, which the checker cannot run);
`MicronautMetaServiceLoaderUtils` (static volatile cache); `DefaultClassPathResourceLoader` (file system, class-level
locks); `ImperativeExecutionFlowImpl` and `CompletableFutureExecutionFlowImpl` (not thread-safe by themselves /
a `CompletableFuture` wrapper); the reactive publishers (brief: skip); `LinkedDeque` (guarded by `evictionLock`).
Other modules (`micronaut-inject`, `micronaut-http`) were not fetched (budget).

## Results
2 threads; random scenarios 2 operations per thread, 1 before (0 for `SupplierMemoizedTest`), 1 after; checker
timeout 120 s; `hunt-run-class` semantics (`sc`/`classic` not run when `jmm` passes).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ClhmMapTest | io.micronaut.core.util.clhm.ConcurrentLinkedHashMap (capacity 100) | put, get, remove, remove(k,v), replace, replace(k,old,new), putIfAbsent, computeIfAbsent; keys 2..3; random 8 × 1000 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (sc/jmm: tool limitation T1) |
| FindingClhmRetiredEntryTest | io.micronaut.core.util.clhm.ConcurrentLinkedHashMap (capacity 100) | custom: put(2,2); remove(2,2) ‖ replace(2,3), get(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ClhmDrainStatusTest | io.micronaut.core.util.clhm.ConcurrentLinkedHashMap (capacity 1) | custom: put(2,2) ‖ put(3,3); then get(2), get(3), size() | PASS | TIMEOUT (120 s; 300 s) | FAIL | JMM-SPEC-ONLY (F2), consequence BY-DESIGN |
| CopyOnWriteMapTest | io.micronaut.core.util.CopyOnWriteMap (maxSize 100) | put, get, remove, remove(k,v), replace, putIfAbsent, computeIfAbsent, size; random 8 × 1000 | not run | not run | PASS | NO-FINDING |
| SupplierMemoizedTest | io.micronaut.core.util.SupplierUtil.memoized / memoizedNonEmpty | get, getNonEmpty; random 8 × 1000 | not run | not run | PASS | NO-FINDING |
| DelayedExecutionFlowTest (first version) | io.micronaut.core.execution.DelayedExecutionFlowImpl | tryComplete, complete; map+onComplete, peek; seen; random 8 × 1000 | FAIL | FAIL | FAIL | WRONG-TEST (fixed, see Notes) |
| DelayedExecutionFlowTest | io.micronaut.core.execution.DelayedExecutionFlowImpl | tryComplete, complete (completer); map+onComplete (subscriber); seen; random 8 × 1000 | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `ConcurrentLinkedHashMap`: while `remove(key, value)` runs, `replace(key, v)` reports the key as unmapped and a later `get(key)` returns the old value — BUG-SC
- Test: `tests/FindingClhmRetiredEntryTest.kt`, logs: `out/logs/FindingClhmRetiredEntryTest.{classic,sc,jmm}.log`;
  plain-language explanation `explanations/F1.md`, state story `stories/F1.json`.
- Scenario and results (identical under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 2): null | |
  | remove(2, 2): true | replace(2, 3): null |
  | | get(2): 2 |

  If `remove(2, 2)` took effect first, `get(2)` would return `null`; if it came later, `replace` would have found 2,
  stored 3 and returned 2. No order of the three calls explains the results.
- Explanation: `remove(Object, Object)` retires the node first — `tryToRetire` CASes its weighted value to a negative
  weight (`ConcurrentLinkedHashMap.java:796`, `481–484`) — and only then unlinks it from the hash table
  (`data.remove(key, node)`, line 797). The class comment defines a retired entry as one that "is not in the
  hash-table" (lines 133–134); the one-argument `remove` keeps that order (`data.remove` at line 776, `makeRetired` at
  line 781). In the window, `replace(K, V)` finds the node (line 819), sees a weight that is not positive and returns
  `null` (lines 826–828), while `get` finds the same node and returns its value (lines 602–607). The classic trace
  shows the CAS at line 796 followed by a thread switch inside `data.remove`, then thread 2's `replace` reading the
  retired value and its `get` returning 2. All accesses are volatile or CAS; no relaxed-memory reasoning is involved.
  From the code (not run): in the same window `putIfAbsent` returns the retired value (lines 655–662),
  `replace(key, old, new)` returns `false` (lines 857–858) and `put` spins until the unlink (lines 664–668).
- Contract: the class `implements ConcurrentMap` (lines 102–103). JDK 17 `ConcurrentMap.java`: "A Map providing
  thread safety and atomicity guarantees." (line 45); `replace`: "Replaces the entry for a key only if currently mapped
  to some value. … except that the action is performed atomically." (lines 223–231).
- Hardware: not needed (a plain interleaving between two consecutive statements; the classic checker runs on real
  memory).
- Upstream: not found. The micronaut-core issues and PRs that mention `ConcurrentLinkedHashMap` (16 issues, 6 PRs)
  are unrelated; the open PR #14551 only makes `ObjectHolder` static. `remove(Object, Object)`, `replace(K, V)` and
  `get` are unchanged on 5.3.x and identical to the original ConcurrentLinkedHashMap 1.4.2 (its last release), which
  Micronaut copied through Groovy (commit 519e26e63f, 2019). The first run tested no ConcurrentLinkedHashMap copy;
  the clhm agent of this run tests 1.4.2 itself (`repos/clhm`, `FindingRemoveValueWindowTest`), so the finding is
  inherited from upstream.
- Confidence: high for the behaviour. Impact inside Micronaut is low: the six call sites the GitHub code search lists
  on 5.3.x use the map as a cache (`get`/`put`/`computeIfAbsent`), never `remove(key, value)` or `replace`; the class
  is public API in `io.micronaut.core.util.clhm`.

### F2. `ConcurrentLinkedHashMap`: a writer's `REQUIRED` drain status overwritten by the drainer's `PROCESSING` — JMM-SPEC-ONLY (consequence BY-DESIGN)
- Test: `tests/ClhmDrainStatusTest.kt`, logs: `out/logs/ClhmDrainStatusTest.jmm.log` (FAIL),
  `ClhmDrainStatusTest.sc-120s.log` and `ClhmDrainStatusTest.sc.log` (TIMEOUT at 120 s and 300 s),
  `ClhmDrainStatusTest.classic.log` (PASS).
- Scenario and results (capacity 1):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 2): null | put(3, 3): null |
  | readBothAndSize(): 2 | |

  `readBothAndSize()` reads keys 2 and 3 and returns `size()`. Under interleavings a write task that the drainer missed
  always leaves the status `REQUIRED`, so the first read drains it, evicts one entry and `size()` is 1 (sequentially it
  is 1 too).
- Explanation, from the execution graph: thread 1 holds the eviction lock, writes `drainStatus.lazySet(PROCESSING)`
  (line 406, release), polls its own `AddTask` (CASes `casItem`/`updateHead` inside `ConcurrentLinkedQueue.poll`, called
  at line 465), then reads the queue's `next` pointer as `null` (volatile) and misses thread 2's append (a CAS). Its
  `compareAndSet(PROCESSING, IDLE)` (line 409) succeeds because thread 2's `lazySet(REQUIRED)` (line 394) is
  coherence-ordered before `PROCESSING`; thread 2's `tryLock` (line 404) fails. The later reads see `IDLE` with fewer
  than 32 pending reads (lines 157, 378–385) and do not drain, so `AddTask(3)` is never applied and two entries stay.
  This is the "R" shape (each thread writes `drainStatus` and the other location; the drainer's read misses the
  append), with a CAS of the drainer between its release write and its read. The checker does not order a release
  write before a later volatile read across a CAS of the same thread.
- herd: `herd/ClhmDrainLostRequired.java.litmus` JAM21 **Sometimes**; `herd/ClhmDrainLostRequired.x86-litmus`
  x86-TSO **Never** (the locked `cmpxchg` drains the store buffer); `herd/ClhmDrainLostRequired.litmus` Arm **Never**
  (`DMB ISH; STR` / `CASAL` / `LDAR`); control `herd/ClhmDrainLostRequiredControl.litmus` without the `CASAL`: Arm
  Sometimes. JAM21 allows the execution, the hardware models for HotSpot's code forbid it: SPEC-ONLY.
  A drainer without a task of its own (a reader that drains) has no CAS in between — not produced by this test;
  `herd/ClhmDrainLostRequiredReader.*`: JAM21 Sometimes, x86-TSO Sometimes, Arm Never (the `DMB ISH` of the
  `lazySet` at line 447).
- Contract: none violated. `Builder.maximumWeightedCapacity`: "Specifies the maximum weighted capacity to coerce the map
  to and may exceed it temporarily." (lines 1694–1695); line 106: "best-effort bounding". A stranded task is applied
  by the next write or after 32 reads of one read buffer, so even the x86-possible reader variant is a temporary
  overshoot: BY-DESIGN.
- Upstream: the protocol (`afterWrite`, `tryToDrainBuffers`) is identical to ConcurrentLinkedHashMap 1.4.2; the clhm
  agent of this run investigates it there (`repos/clhm`, `FindingDrainStatusLost*Test`).
- Confidence: high that the checker's execution cannot happen on x86 or Arm (herd). `sc` did not pass (TIMEOUT
  twice); the SC side rests on `classic` PASS and on the protocol argument above.

## Tool gaps and limitations met
- T1 (L26, slowness): the event-structure checker is too slow for `ConcurrentLinkedHashMap`, whose every operation
  takes `ReentrantLock.tryLock`, walks eight read buffers and touches `ConcurrentLinkedQueue` and `ConcurrentHashMap`:
  `ClhmMapTest` `sc` and `jmm` TIMEOUT at 120 s in the first random scenario (`classic` PASS in 35 s);
  `ClhmDrainStatusTest` `sc` TIMEOUT at 120 s and again at 300 s on a two-put custom scenario.
- The `[WARN] Failed to get object field offset for field arg$1/arg$2` lines in the CLHM logs are captured fields of
  hidden lambda classes; they appear in the failing and the passing runs alike and are harmless.
- F2's execution: the checker (and JAM21) do not order a release write before a later volatile read across a CAS of
  the same thread; x86-TSO and Arm do. Not counted as a tool gap, since JAM21 agrees with the checker.

## Notes
- WRONG-TEST, fixed: the first `DelayedExecutionFlowTest` also had `peek()` = `tryCompleteValue()` in the subscriber
  group. All three checkers reported `seen(): [20]` followed by `peek(): null` in one thread
  (logs kept in `out/logs/wrong-test-v1/`). That is the normal order of a callback stage: the `OnComplete` step runs
  the callback (`DelayedExecutionFlowImpl.java:410`) before `work` publishes the step's output (line 59), just as a
  `CompletableFuture` returned by `thenAccept` completes only after its action ran. `peek` was removed; the fixed test
  passes `jmm`.
- Untested lead, not a candidate: in 4.10.37 `DefaultBeanIntrospector.getIntrospections` (lines 108–129) is a
  double-checked lock over the non-volatile field `introspectionMap` (line 47): the `HashMap` is filled with `put`
  under `synchronized (this)` and published by a plain store (line 124); readers outside the lock read the field and
  call `get`. After the last `put`'s node allocation nothing orders its `tab[i]` store before the publishing store,
  so on Arm a reader could miss the last-inserted introspection. It could not be tested (it runs `SoftServiceLoader`,
  class loading and static caches inside the operation). On the 5.3.x branch the field is `volatile` (line 55 there).
- Every test class warms the library classes up once outside the checker (`tests/MicronautSupport.kt`), so that
  static state (the `DrainStatus` enum, the discarding queue, `CopyOnWriteMap.EMPTY`, the SLF4J logger) is not
  initialised inside an explored execution. Keys start at 2 (GUIDE-RUN2 §6).
- `hunt-*` calls used: 12 of 18 (2 fetches, 2 compiles, 8 runs). No jcstress run: F1 is an interleaving bug and F2
  is not a bug.
