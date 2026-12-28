# ben-manes/caffeine — com.github.ben-manes.caffeine:caffeine:3.3.1

## Scope
Caffeine 3.3.1 deliberately replaces volatile accesses by weaker `VarHandle` modes, so the code with the most
relaxed-memory surface was chosen:

- `BoundedLocalCache` (through `Caffeine.newBuilder()…build()`, `Cache` and `Cache.asMap()`), with
  `executor(Runnable::run)` so that the test owns every thread. Its generated entries (`PS`, `PSW`, `PSMS`, …)
  declare `key`/`value`/timestamps volatile but access them with `set` (plain), `getOpaque`/`setOpaque`,
  `getAcquire`/`setRelease` and the fences `storeStoreFence`/`loadLoadFence`. Tested: map semantics on one key,
  on two keys, and with `expireAfterWrite` and a manual ticker. The maximum size is never reached: eviction is
  asynchronous and best-effort by design ("the cache may evict an entry before this limit is exceeded or
  temporarily exceed the threshold while evicting") and is not tested.
- `MpscGrowableArrayQueue`, the write buffer (package-private shaded JCTools queue, release stores of indices
  and elements). Contract: multiple producers, "This implementation is correct for single consumer thread use
  only" (Javadoc of `poll`/`peek`), hence `nonParallelGroup = "consumer"`.
- `BoundedBuffer` (`StripedBuffer` + `RingBuffer`), the read buffer. Contract (`Buffer` Javadoc): "A
  multiple-producer / single-consumer buffer that rejects new elements if it is full or fails spuriously due
  to contention"; it is lossy by design, so only conservation is checked (what the consumer receives is
  exactly what was reported as added).

Left out: `UnboundedLocalCache` (a `ConcurrentHashMap` decorator, all accesses volatile),
`ConcurrentStatsCounter` (seven `LongAdder`s, statistics), `AsyncCache` and its synchronous view (a test was
written but removed unrun when the run budget was cut), weak/soft references (GC), `refreshAfterWrite`,
`expireAfterAccess`/variable expiration (documented as best effort), iterators and `size()` (weakly
consistent), `Policy` snapshots, `TimerWheel`/`FrequencySketch`/deques (guarded by the eviction lock, not
thread-safe on their own), and the drain-status state machine as such (it only decides *when* maintenance
runs, which the documentation leaves open).

## Results
JDK 17. Random tests: 2 threads × 2 operations, 1 before, 1 after; `hunt-run-class` semantics
(`sc`/`classic` not run when `jmm` passes).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| BoundedCacheSingleKeyTest | com.github.benmanes.caffeine.cache.BoundedLocalCache (`maximumSize(100)`) | put, getIfPresent, remove, putIfAbsent, replace on one key; random, 8 × 600 | not run | not run | PASS | NO-FINDING |
| FindingBoundedCacheStoreBufferingTest | com.github.benmanes.caffeine.cache.BoundedLocalCache (`maximumSize(100)`) | custom scenario: put, getIfPresent on two keys | not run | PASS | FAIL | BUG-JMM-SB (F1) |
| MpscGrowableArrayQueueTest | com.github.benmanes.caffeine.cache.MpscGrowableArrayQueue (2, 4) | offer, poll, peek; random, 12 × 1500 | not run | not run | PASS | NO-FINDING |
| FindingMpscGrowableOfferFullTest | com.github.benmanes.caffeine.cache.MpscGrowableArrayQueue (2, 4) | custom scenario: offer, poll | not run | PASS | FAIL | BUG-JMM-SB (F2) |
| BoundedBufferConservationTest | com.github.benmanes.caffeine.cache.BoundedBuffer | offer (retried on FAILED), drainTo; 3 custom scenarios on an existing ring buffer | not run | not run | PASS | NO-FINDING |
| ExpireAfterWriteCacheTest | com.github.benmanes.caffeine.cache.BoundedLocalCache (`expireAfterWrite`, manual ticker) | put, getIfPresent, advance on one key; 1 custom scenario + random, 12 × 1500 | PASS | TIMEOUT (240 s) | FAIL | TOOL-GAP (T1) |
| ExpiredEntryOverwriteTest | com.github.benmanes.caffeine.cache.BoundedLocalCache (`expireAfterWrite`, manual ticker) | the custom scenario of the row above alone | not run | TIMEOUT (120 s) | FAIL | TOOL-GAP (T1) |
| ToolGapStoreStoreFenceTest | java.lang.invoke.VarHandle.storeStoreFence / loadLoadFence | litmus (message passing) | — | PASS | FAIL | TOOL-GAP (T1) |
| StripedBufferNewStripeLitmusTest | com.github.benmanes.caffeine.cache.StripedBuffer.expandOrRetry | litmus: two producers attach/find a new ring buffer | — | not run (see Notes) | not run (see Notes) | TOOL-GAP (T2); question C1 open |
| ToolGapVarHandleIntToLongTest | java.lang.invoke.VarHandle.set(long field, int value) | reproducer | — | not run | not run | TOOL-GAP (T2), reproducer not run |

Hardware (jcstress 0.16, x86-64, 2 cores, OpenJDK 17.0.21, `-m quick`; its 28 default configurations are 14
with `-XX:+UseBiasedLocking` and 14 with `-XX:-UseBiasedLocking`):

| jcstress test | forbidden outcome observed |
|---|---|
| hunt.CaffeinePutGetSB (scenario of F1 as is) | 0 of 48,880,148 |
| hunt.CaffeinePutGetSBOwnEntries (F1, every entry locked only by its writer) | 2,076 of 36,181,326: 2,076 of 18,678,852 with `+UseBiasedLocking` (all 14 configurations), 0 of 17,502,474 with `-UseBiasedLocking` |
| hunt.CaffeineMpscGrowableOfferFull (scenario of F2) | 1,973,634 of 130,585,108 (1.51%) |

## Findings

### F1. `BoundedLocalCache`: two threads overwrite one entry each and then both miss the other's completed `put` — BUG-JMM-SB
- Test: `tests/FindingBoundedCacheStoreBufferingTest.kt`, log: `out/logs/FindingBoundedCacheStoreBufferingTest.jmm.log`
  (`sc` PASS, `classic` not run); hardware: `jcstress/hunt/CaffeinePutGetSB.java`,
  `jcstress/hunt/CaffeinePutGetSBOwnEntries.java`, logs `out/logs/jcstress.Caffeine.log`,
  `out/logs/jcstress.CaffeinePutGetSBOwnEntries.log`.
- Scenario and results (`Caffeine.newBuilder().maximumSize(100).executor(Runnable::run)`):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | put(2, 1): null | |
  | put(1, 2): 1 | put(2, 2): 1 |
  | get(2): 1 | get(1): 1 |

  In every sequential order one of the two `get`s follows the other thread's `put` and must return 2.
- Explanation: `put` on an existing entry stores the value inside `synchronized (prior)`
  (`BoundedLocalCache.java:2572`, `prior.setValue(…)` at `:2596`), and `setValue` is
  `VALUE.setRelease(this, value); VarHandle.storeStoreFence();` (`PS.java:80-81`): a release store.
  `getIfPresent` reads it without a lock: `node.getValue()` (`BoundedLocalCache.java:2374`) is
  `VALUE.getAcquire(this)` (`PS.java:73`). Between a thread's release store and its following acquire load there
  is no volatile write, CAS or full fence: the rest of `put` only reads (`refreshes`, `readBuffer`, the opaque
  `drainStatus`), and the two monitors are different objects, for which the JMM orders nothing.
  This is store buffering. In the graph: `T0:912 Write Release PSMS#8.value=2`, `T0:953 Read Acquire
  PSMS#40.value=1` (`rf: T0:444`, the initial put); `T1:59 Write Release PSMS#40.value=2`, `T1:100 Read Acquire
  PSMS#8.value=1` (`rf: T0:28`). (Generated classes carry no line numbers; the report shows `PS.setValue(:0)`.)
  The unmodelled `storeStoreFence` (T1) is not involved: it orders stores, not a store before a later load.
  The assumption that fails is written down for the timestamp setters of the same entry ("This update may be
  set lazily and rely on the memory fence when the lock is released", `Node.java:126-127`, `:214-215`,
  `:251-252`) and by the maintainer in #1820; a monitor release orders nothing for a thread that does not lock
  the same monitor, and HotSpot's unlock is a locked instruction on x86 only when the lock is not biased.
  Reasoned, not run: the pattern needs the path of `put` that ends in `afterRead` with the read buffer
  disabled (`BoundedLocalCache.java:2626`; here a size-bounded cache that is far from full). When `put` goes
  through the write buffer, or both threads through one enabled read-buffer stripe, each thread CASes a
  common counter between its store and its load, which orders them.
- Contract: `Cache`: "Implementations of this interface are expected to be thread-safe and can be safely
  accessed by multiple concurrent threads"; `asMap()`: "Returns a view of the entries stored in this cache as a
  thread-safe map"; `put`: "If the cache previously contained a value associated with the key, the old value is
  replaced by the new value"; `getIfPresent`: "Returns the value associated with the key in this cache".
  Linearizability is not spelled out. The maintainer describes the cache as "built on top of ConcurrentHashMap
  and acts only to bound it" (issue #1939); `ConcurrentHashMap` promises "Retrievals reflect the results of the
  most recently completed update operations holding upon their onset", which this execution breaks (one of the
  two reads starts after the other thread's `put` has returned), and which a plain `ConcurrentHashMap` keeps.
- Hardware: the scenario as is does not reproduce on x86 (0 of 48,880,148). My explanation, not checked
  separately: its entries were first locked by the thread that built the cache (the `AddTask` of maintenance
  synchronizes on the entry, `BoundedLocalCache.java:2053`), so the writers never hold a lock biased to
  themselves, and releasing an unbiased lock is a `lock cmpxchg`. When every entry is only ever locked by its writer
  (`CaffeinePutGetSBOwnEntries`: each thread inserts its key, overwrites it, reads the other key) the forbidden
  outcome appears in 2,076 of 18,678,852 samples with `-XX:+UseBiasedLocking`, in all 14 such configurations
  (interpreter, C1, C2), and in 0 of 17,502,474 with `-XX:-UseBiasedLocking`. Biased locking is the default up
  to JDK 14 (Caffeine 3 requires Java 11), opt-in in 15–17, gone in 18.
  Caveat: that variant uses an executor that drops the maintenance task, to keep maintenance from locking the
  entries on another thread; `Caffeine.executor` warns that such an executor "may experience non-deterministic
  behavior". A variant with `Runnable::run` and thread-confined keys was not tried.
- Upstream: not found. Related: #1820 (TSAN report on the entry fields; maintainer: "the memory barrier when
  the synchronized mutex is unlocked handles that"), #1939 (question about linearizability of separate calls).
- Confidence: high that the JMM allows it and that the mechanism is the one described (the biased/unbiased
  split matches it exactly); medium that it is reachable in a supported configuration without the dropped
  maintenance; whether it is a bug or accepted weakness is the maintainers' call. Not done: `classic` run,
  herd7 cross-check, AArch64 (where a thin-lock release is not a full barrier either — argued, not checked).

### F2. `MpscGrowableArrayQueue.offer` reports "full" for a queue that completed `poll`s have emptied — BUG-JMM-SB
- Test: `tests/FindingMpscGrowableOfferFullTest.kt`, log:
  `out/logs/com.github.benmanes.caffeine.cache.FindingMpscGrowableOfferFullTest.jmm.log` (`sc` PASS, `classic`
  not run); hardware: `jcstress/hunt/CaffeineMpscGrowableOfferFull.java` (with the accessor
  `jcstress/com/github/benmanes/caffeine/cache/WriteBufferAccess.java`), log `out/logs/jcstress.Caffeine.log`.
- Scenario and results (initial capacity 2, maximum capacity 4):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | offer(3): true | |
  | poll(): 1 | offer(4): true |
  | poll(): 2 | offer(5): false |
  | poll(): 3 | |
  | poll(): null | |

  `poll(): null` means the queue was empty, so both offers come later, and `offer(5)` finds one element of four.
- Explanation: `poll` publishes the consumer index with a release store (`soConsumerIndex(this, index + 2)`,
  `MpscGrowableArrayQueue.java:360` → `C_INDEX.setRelease`, `:581`) and the next `poll` reads the producer index
  (volatile, `:344`). `offer` CASes the producer index (`:288`) and, at the limit, reads the consumer index in
  `offerSlowPath` (`lvConsumerIndex`, `:303` → `C_INDEX.getVolatile`, `:569`), returning `false` when
  `availableInQueue(pIndex, cIndex) <= 0` (`:312-313`, `:281`). Store buffering: nothing follows the release
  store that orders it before the consumer's read. In the graph the consumer writes 2, 4, 6 (`T0:118/155/177`)
  and reads the producer index 6 (`T0:193`, `rf: T0:91`); the producer writes 8 (`T1:17`) and reads the
  consumer index 0 (`T1:36`, `rf: T-1:0`). No fence or unmodelled access is involved.
- Contract: the class has no Javadoc of its own for `offer`; it is an `AbstractQueue` (`Queue.offer`: "Inserts
  the specified element into this queue if it is possible to do so immediately without violating capacity
  restrictions") and "a shaded copy of MpscGrowableArrayQueue provided by JCTools", whose `offer` returns "false
  iff full"; the code comment claims the strict counterpart for `poll` ("poll() == null iff queue is empty").
  Impact on the cache: none found — the only caller, `BoundedLocalCache.afterWrite` (`:1638-1662`), treats
  `false` as "run maintenance in this thread".
- Hardware: reproduced on x86-64, `true, true` in 1,973,634 of 130,585,108 samples (1.51%).
- Upstream: not found in Caffeine (#556, #892 are TSAN reports on this class). The same algorithm is upstream
  JCTools' `BaseMpscLinkedArrayQueue`; `repos/jctools` F1 is the same pattern in `MpscArrayQueue`.
- Confidence: high that the behaviour is real; low that it matters for Caffeine. Not done: `classic` run.

### C1. `StripedBuffer`: a ring buffer attached to an existing table may be found before its write counter — candidate, not verified
- Read from the code only: `expandOrRetry` attaches a new buffer with a plain array store (`rs[j] = create(e)`,
  `StripedBuffer.java:171`) and producers find it with a plain array load (`:136`, `:162`); the `RingBuffer`
  constructor sets `writeCounter` with a plain store (`WRITE.set(this, 1)`, `BoundedBuffer.java:73`). A producer
  that sees the new buffer but `writeCounter == 0` would claim index 0 again and overwrite the creator's
  element: two `SUCCESS`, one element. If real it is unsafe publication (not x86) and harmless for the cache
  (a lost read event of a buffer that is lossy by design).
- Missing: everything. `tests/StripedBufferNewStripeLitmusTest.kt` cannot run because of T2.

## Tool gaps and limitations met
- T1. `VarHandle.storeStoreFence()` and `VarHandle.loadLoadFence()` are not modelled (only `fullFence`,
  `releaseFence`, `acquireFence` are). `ToolGapStoreStoreFenceTest`: (stamp, value) = (1, 0) is allowed with
  them and forbidden with `releaseFence`/`acquireFence`. Caffeine pairs exactly these two fences
  (`PS.setValue`, `BoundedLocalCache.hasExpired:1048`), so every expiring cache fails `jmm` with "new write
  time, old value" (`get(1): 1` after the entry expired; `T1:36 Read Opaque writeTime=20`, `T1:44 Read Acquire
  value=1`).
- T2. A `VarHandle` write of an `int` argument to a `long` field (`WRITE.set(this, 1)`, `BoundedBuffer.java:73`)
  throws inside the checker under `sc` and `jmm`: `ClassCastException: class java.lang.Integer cannot be cast
  to class java.lang.Long` at `EventStructureObjectTrackerKt.getOrRegisterValueID(EventStructureObjectTracker.kt:174)`.
  No `RingBuffer` can be created in checked code; reproducer `ToolGapVarHandleIntToLongTest` written, not run.
- T3. An object reachable only through a variable captured by a lambda (a ticker lambda over an `AtomicLong`)
  gives `NullPointerException` at `MemoryLocationKt.getAtomicAccessMemoryLocation(MemoryLocation.kt:88)` under
  `sc` and `jmm` (`classic` passes); worked around with a named class (`ManualTicker`).
- T4. Speed: `sc` did not finish one two-operation scenario on an expiring cache in 120 s (10,000-invocation
  cap), nor 12 random scenarios × 1500 invocations in 240 s; `classic` did the latter in 59 s.

## Notes
- WRONG-TEST, fixed: the first `ExpireAfterWriteCacheTest` used a ticker lambda (T3); it failed `sc` and `jmm`
  inside the checker and passed `classic`. The logs kept are those of the fixed version.
- `StripedBufferNewStripeLitmusTest` ran once under its first name (`FindingStripedBufferLostOfferTest`) and
  failed under `jmm` and `sc` with the exception of T2; I deleted those logs when renaming the class and did
  not re-run it, so T2 rests on that one observation.
- `BoundedBufferConservationTest` creates the first ring buffer in the test constructor (outside the checked
  execution) because of T2, so the creation of ring buffers is not covered.
- Written, never run, removed: a two-key random test of the bounded cache (superseded by F1's scenario), a test
  of the unbounded cache and one of the AsyncCache view.
- Two script calls outlived the 10-minute tool limit and were moved to the background by the tool; I waited
  for the first and stopped the second while it was queued before two probe runs (no JVM was running).
- `CaffeineWarmUp` (in `tests/CaffeineSupport.kt`) builds and uses one cache of each configuration on the plain
  JVM before the checker starts, so that class loading and `LocalCacheFactory`'s reflective lookup are not
  part of the checked executions.
