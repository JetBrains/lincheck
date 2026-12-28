# ben-manes/concurrentlinkedhashmap — com.googlecode.concurrentlinkedhashmap:concurrentlinkedhashmap-lru:1.4.2

JDK 17. Every checker run used `HUNT_JVM_ARGS="-XX:ActiveProcessorCount=1"`, so that `NCPU` = 1 and the map has one
read buffer of 128 slots instead of eight (`ConcurrentLinkedHashMap.java:147-168, 231-242`); this only shrinks the
constructor and the drain loops (a one-CPU host is a supported configuration). The jcstress run used the 8 CPUs.
The `ConcurrentLinkedHashMap.java` of 1.4.2 is identical to the one on the default branch (`master`, last push
2020-10-01, fetched from raw.githubusercontent.com on 2026-12-08).

## Scope
- `ConcurrentLinkedHashMap` (built with `Builder().maximumWeightedCapacity(n)`, default weigher, no listener): the
  only public concurrent structure. Its map operations rest on CAS/volatile accesses of the entry's
  `AtomicReference<WeightedValue>` and on the bundled hash table; the relaxed accesses (`lazySet`) are all in the
  bookkeeping of the eviction policy: the read buffers (`recordRead`, lines 366-378), the drain status
  (lines 403, 415) and the counters written under the eviction lock. Tested (a) as a `ConcurrentMap` with a capacity
  that is never reached (random and targeted custom scenarios), (b) for the drain-status hand-off between a writer
  and the lock holder (capacity 2, observed through the number of entries left), (c) for `remove(key, value)`.
- `ConcurrentHashMapV8` (package-private): the jar's Java 6 backport of JDK 8's `ConcurrentHashMap`, the backing
  store of every map (line 221). Volatile/CAS/`synchronized` only; tested directly with random scenarios.
- Left out: `LinkedDeque` (`@NotThreadSafe`, "in the absence of external synchronization, they do not support
  concurrent access", `LinkedDeque.java:30-31, 48`; used under the eviction lock only); `size()`, `weightedSize()`,
  `isEmpty()`, iterators and the `ascending*/descending*` snapshots (not promised exact: "a best-effort bounding",
  line 108; `ConcurrentHashMapV8.java:57-63` for `size`); eviction order (approximate LRU, "a strict policy ordering
  is not possible", lines 125-126); weighers other than the singleton (`UpdateTask` is unreachable with weight 1);
  `setCapacity`, `clear`, eviction listeners (budget).
- Thread-safety contract: `@ThreadSafe` and `implements ConcurrentMap<K, V>` (lines 103-105); "A hash table
  supporting full concurrency of retrievals, adjustable expected concurrency for updates, and a maximum capacity"
  (line 53). No operation is restricted to one thread.
- First-run relation: CLHM is the ancestor of Caffeine. The shape of Caffeine's F05 (store buffering across two
  entries, a release store of the value inside `synchronized`) is absent here: an overwrite is a CAS of the entry's
  `AtomicReference` (line 739) and a read is a volatile `get()` (line 1179). `ClhmMapScenariosTest` scenario 1 runs
  exactly that shape and passes. The copies of CLHM in jackson-databind, micronaut-core and Groovy carry F1 (below).

## Results
Capacity 16 and keys 2..3 (values 5..7) unless stated; no key 1 (kit defect: a `hashCode()` of 1 reads as 0).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ClhmMapTest | com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap | put, putIfAbsent, remove, get, containsKey, replace, replace(k,o,n); random 2×2+1+1 | PASS (8×1000) | TIMEOUT (8×1000); not run (3×300) | TIMEOUT (8×1000); PASS (3×300) | NO-FINDING |
| ClhmMapScenariosTest | com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap | 2 custom scenarios: two-key overwrite/read (F05 shape); remove vs putIfAbsent+get | PASS (2000 each) | TIMEOUT (2000 each); not run (700 each) | TIMEOUT (2000 each); PASS (700 each) | NO-FINDING |
| ConcurrentHashMapV8Test | com.googlecode.concurrentlinkedhashmap.ConcurrentHashMapV8 | put, putIfAbsent, remove, remove(k,v), get, replace, replace(k,o,n); random 6×500 | not run | not run | PASS | NO-FINDING |
| FindingRemoveValueWindowTest | com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap | custom: remove(2,5) ‖ replace(2,6); get(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingDrainStatusLostReaderTest | com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap (capacity 2) | custom: put(3); put(4) ‖ get(2); then get + count | PASS | PASS | FAIL | BY-DESIGN (F2) |
| FindingDrainStatusLostTest | com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap (capacity 2) | custom: put(3) ‖ put(4); then get + count | PASS (3000) | TIMEOUT (3000); PASS (1000) | FAIL (3000 and 1000) | JMM-SPEC-ONLY (F3) |

"not run": `hunt-run-class` skips `sc`/`classic` after a `jmm` pass. A pass with a bounded number of invocations
means no failure among the explored executions, not an exhausted exploration (the logs carry no statistics).

## Findings

### F1. `remove(key, value)` retires the entry before unlinking it: `replace` reports "no mapping" and a later `get` returns the removed value — BUG-SC
- Test: `tests/FindingRemoveValueWindowTest.kt`; logs: `out/logs/com.googlecode.concurrentlinkedhashmap.FindingRemoveValueWindowTest.{classic,sc,jmm}.log`
  (all three FAIL with the same results). Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 5): null | |
  | removeIf(2, 5): true | replace(2, 6): null |
  | | get(2): 5 |

  `replace` returning `null` says the mapping was gone; nothing puts 5 back, yet the next `get` returns 5. If
  `replace` came first it would return 5 and store 6, and `remove(2, 5)` would fail.
- Explanation (classic trace, lines 236-313 of the log): `remove(key, value)` reads the node (line 766), CASes a
  retired copy `new WeightedValue<V>(expect.value, -expect.weight)` into it (`tryToRetire`, lines 494-495) and only
  then removes the node from the hash table (`data.remove(key, node)`, line 775; the unlink is
  `ConcurrentHashMapV8.java:1138` inside `synchronized (f)` at line 1120). Thread 2 runs in that window:
  `replace` finds the node (line 800), sees weight −1 and returns `null` (lines 805-807); `get` finds the same node in
  the table (line 672) and returns `node.getValue()` = `get().value` = 5 (lines 677, 1179) without checking the
  weight. The same window makes `putIfAbsent` (lines 729-731) and `containsKey` report the key present while
  `replace(k, o, n)` (line 836) and a second `remove(k, v)` report it absent. `remove(key)` is not affected: it unlinks
  first (line 754) and retires afterwards (line 759). Pure interleaving; all accesses are CAS/volatile.
- Contract: the class implements `ConcurrentMap` and is `@ThreadSafe` (`ConcurrentLinkedHashMap.java:103-105`).
  JDK 17 `ConcurrentMap.java`: "A Map providing thread safety and atomicity guarantees" (line 45); `remove(key,
  value)`: "Removes the entry for a key only if currently mapped to a given value. … except that the action is
  performed atomically" (lines 160-171); `replace(key, value)`: "… except that the action is performed atomically.
  … @return the previous value associated with the specified key, or null if there was no mapping for the key"
  (lines 223-239). The class's own state comment says a retired entry "is not in the hash-table" (lines 135-136),
  which the window violates.
- Hardware: not needed (an interleaving; `classic` reproduces it).
- Upstream: not found. All 52 issues/PRs of ben-manes/concurrentlinkedhashmap listed via the GitHub API (GET);
  #10 ("Identity problem") discusses `remove(key, value)` semantics, not this window. Not fixed: `master` is identical
  to 1.4.2. The same code (`remove(key, value)` retiring before `data.remove`, `get` ignoring the weight, `replace`
  returning `null` for a retired node) is in jackson-databind `PrivateMaxEntriesMap` (branch 2.19, lines 617-624,
  695-719, 730-737), micronaut-core `io.micronaut.core.util.clhm.ConcurrentLinkedHashMap` (branch 4.9.x, lines
  601-608, 787-811, 819-828) and Groovy `org.apache.groovy.util.concurrent.concurrentlinkedhashmap.ConcurrentLinkedHashMap`
  (master, lines 732-739, 929-953, 965-972), all fetched with GET on 2026-12-08 (not tested here).
- Confidence: high (three checkers, a readable trace, a one-switch window). Severity is a judgement call: the
  inconsistency lasts only while a `remove(key, value)` is in flight, but a caller using `replace`/`putIfAbsent`
  as a presence test gets answers that contradict each other.

### F2. A write's drain request can be lost while a reader holds the eviction lock: the map stays above its capacity after the next reads — BY-DESIGN
- Test: `tests/FindingDrainStatusLostReaderTest.kt`; logs: `out/logs/…FindingDrainStatusLostReaderTest.{jmm,sc,classic}.log`
  (jmm FAIL, sc PASS, classic PASS, 1500 invocations). Litmus: `herd/DrainLostReader.{java.litmus,litmus,x86-litmus}`,
  control `herd/DrainLostNoBarrier.litmus`. Hardware: `jcstress/ClhmDrainLostReader.java`.
- Scenario and results (capacity 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 5): null | |
  | put(3, 6): null | get(2): 5 |
  | put(4, 7): null | |
  | getThenCount(): 3 | |

  `getThenCount` reads key 2 and counts keys 2..4. Under every interleaving it returns 2: a write task that is still
  queued leaves the status `REQUIRED`, and the `get` applies it and evicts.
- Explanation (jmm graph; T0 = thread 1, T1 = thread 2): the writer's `afterWrite` queues its task
  (`writeBuffer.add`, line 402: `ConcurrentLinkedQueue` CAS of the last node's `next`, T0:569), marks a drain as
  needed with a release store (`drainStatus.lazySet(REQUIRED)`, line 403, T0:574) and calls `tryLock` (line 413),
  which fails (T0:580 reads the state 1 written by T1:61). The reader had seen `REQUIRED` from the writer's first put
  (`drainOnReadIfNeeded`, line 390, T1:48) and took the lock after that put had drained itself. Holding the lock it
  stores `PROCESSING` with `lazySet` (line 415, T1:67), drains its read buffer (`slot.lazySet(null)`, line 453, T1:90;
  `readBufferDrainAtWriteCount[i].lazySet`, line 457, T1:134) and polls the write buffer: the volatile load of the
  last node's `next` (JDK `ConcurrentLinkedQueue.java:394`, T1:142) reads `null` — it misses T0:569. Its
  `compareAndSet(PROCESSING, IDLE)` (line 418, T1:151) then succeeds, because the coherence order of `drainStatus` is
  … → T0:574 (REQUIRED) → T1:67 (PROCESSING) → T1:151 (IDLE). The task stays queued with status `IDLE`; later reads
  drain only when a read buffer holds 32 unprocessed reads (`READ_BUFFER_THRESHOLD`, lines 159, 388-392), so the map
  keeps 3 entries. Pattern: store buffering of the "R" shape — the reader's `PROCESSING` store becomes visible after
  the writer's `REQUIRED` store although the reader's later load already missed the writer's earlier CAS. Between
  T1:67 and T1:142 there are only release stores and plain accesses (no CAS); with the drainer's own task in the queue
  there is a CAS in between, see F3.
- Litmus: `herd/DrainLostReader.java.litmus` JAM21 **Sometimes**; `herd/DrainLostReader.x86-litmus` x86-TSO
  **Sometimes**; `herd/DrainLostReader.litmus` AArch64 **Never** — C2 emits `DMB ISH` before every `lazySet` store
  (`herd/README.md`), and the unconditional `lazySet` at line 457 sits between the `PROCESSING` store and the poll;
  control `herd/DrainLostNoBarrier.litmus` (no store in between) AArch64 Sometimes.
- Contract: none violated. `Builder.maximumWeightedCapacity`: "Specifies the maximum weighted capacity to coerce the
  map to and may exceed it temporarily" (lines 1517-1519); the design comment calls the policy "eventually
  consistent with the map" (lines 112-113) and the class "a best-effort bounding" (line 108). The overflow ends with
  the next write or after 32 reads of one read buffer. (Internal intent, not a contract: "These buffers are drained at
  the first opportunity after a write", lines 121-122.)
- Hardware: jcstress on this x86-64 machine (`-m quick`, 56 configurations, the drainer entering
  `tryToDrainBuffers()` directly, as `drainOnReadIfNeeded` does after 32 reads): `2, 1` (lost signal) in **0 of
  11,516,826** samples; all samples `1, 0`. x86-TSO allows the outcome, but the window (a store still buffered while
  the other thread completes a CAS and a store) was not hit. Cannot happen on AArch64 for C2's code (see Litmus).
- Upstream: not found (issue #52 is about write-queue growth under stress). Not fixed on `master`.
- Confidence: high that the checker's execution is allowed by JAM21 and x86-TSO; low that it matters: the effect is
  a delayed eviction that the documentation allows.

### F3. The same lost drain request when the lock holder drains its own write first — JMM-SPEC-ONLY
- Test: `tests/FindingDrainStatusLostTest.kt`; logs: `out/logs/…FindingDrainStatusLostTest.{jmm,sc,classic}.log`
  (3000 invocations: jmm FAIL, sc TIMEOUT, classic PASS) and `out/logs/inv1000/…FindingDrainStatusLostTest.{jmm,sc}.log`
  (1000 invocations, the current class: jmm FAIL, sc PASS). Litmus: `herd/DrainLostOwnTask.{java.litmus,litmus,x86-litmus}`.
- Scenario and results (capacity 2): `put(2, 5)`; then `put(3, 6)` ‖ `put(4, 7)`; then `getThenCount()`: **3**
  (every interleaving gives 2).
- Explanation: as F2, with thread 1's `put(3)` as the lock holder: `lazySet(PROCESSING)` (line 415, T0:362), then
  it polls its own task — `casItem` (T0:404) and `casHead` (T0:411), both CAS — and its next poll's volatile load of
  `next` (T0:468) misses thread 2's append (T1:78), whose `lazySet(REQUIRED)` (T1:83) is ordered before T0:362 in the
  coherence order (T1:83 → T0:362 → T0:477).
- Litmus: `herd/DrainLostOwnTask.java.litmus` JAM21 **Sometimes** (it agrees with the checker);
  `herd/DrainLostOwnTask.x86-litmus` x86-TSO **Never** (the `lock cmpxchg` of `casItem` drains the store buffer before
  the load); `herd/DrainLostOwnTask.litmus` AArch64 **Never** (CASAL and the `DMB ISH` of line 457's `lazySet`).
  Allowed by the model, not by the hardware HotSpot runs on.
- Contract: as F2 ("may exceed it temporarily") — by design even if it happened.
- Upstream: not checked separately (same code as F2).
- Confidence: high in the classification; kept for the record because it is the execution the checker reports first.

## Tool gaps and limitations met
- Timeouts (L26, lock-heavy code): every `put`/`remove` takes the eviction lock and drains two buffers, so the
  event-structure checker is slow: `ClhmMapTest` with 8 random scenarios × 1000 invocations and
  `ClhmMapScenariosTest` with 2 × 2000 timed out under both `sc` and `jmm` (120 s / 150 s), and
  `FindingDrainStatusLostTest` `sc` with 3000 invocations timed out (120 s). Rerun with fewer invocations
  (3 × 300, 2 × 700, 1000): those passes are bounded, not exhaustive. The `classic` checker handled the large
  configurations (all PASS).
- Avoided, not demonstrated: `ConcurrentHashMapV8.addCount` falls back on contention to `fullAddCount`, which reads a
  per-thread `CounterHashCode` from a static `ThreadLocal` and draws new ones from the static `AtomicInteger
  counterHashCodeGenerator` (`ConcurrentHashMapV8.java:2259-2272, 3965-3984, 4003-4007`) — state that outlives an
  explored execution (as hystrix's G4 in the first run). Every size-changing operation of the tests first sets a fresh
  `CounterHashCode` with a constant code (`tests/ClhmSupport.kt`, `pinThreadHash`); this only selects the counter cell.
- `[WARN] Failed to get object field offset for field arg$1/arg$2` in the `sc`/`jmm` logs (Lincheck's own lambdas);
  no effect on the results.

## Notes
- WRONG-TEST avoided rather than fixed: `remove(key, value)` is left out of the random map test because F1 would make
  it fail under every checker; F1 has its own test.
- Log files and class versions: the root `ClhmMapTest` log is the 3 × 300 run of the current class; the 8 × 1000 run
  is in `out/logs/ClhmMapTest-8x1000/`. The root `ClhmMapScenariosTest` logs are the 2000-invocation version; the
  current class (700) ran into `out/logs/inv700/`. The root `FindingDrainStatusLostTest` logs are the 3000-invocation
  version; the current class (1000) ran into `out/logs/inv1000/`. The classes differ from those versions only in
  `randomScenarios`/`invocationsPerScenario`.
- `hunt-*` calls (17 of 18): fetch; compile ×4; `hunt-run-class` ×10 (FindingRemoveValueWindowTest, ClhmMapTest ×2,
  FindingDrainStatusLostTest ×2, FindingDrainStatusLostReaderTest, ClhmMapScenariosTest ×2, ConcurrentHashMapV8Test);
  `hunt-run` ×1 (FindingDrainStatusLostReaderTest classic); `hunt-jcstress` ×1. `hunt-herd` and `herd7` (x86) free.
- The tests are in package `com.googlecode.concurrentlinkedhashmap` (package-private `ConcurrentHashMapV8`); run them
  with their FQN, e.g. `bin/hunt-run repos/clhm com.googlecode.concurrentlinkedhashmap.FindingRemoveValueWindowTest classic`.
- The micronaut agent of this run tests micronaut-core's copy of this class and reports the same two patterns
  (`repos/micronaut/tests/FindingClhmRetiredEntryTest.kt`, `repos/micronaut/herd/ClhmDrainLostRequired*`); the results
  here were obtained independently on the original.
