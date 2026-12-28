# apache/pulsar — org.apache.pulsar:pulsar-common:5.0.1

Scouting pass (brief's "Scout mode"): custom scenarios only, every class run once, 10 of the 12 allowed
`hunt-*` calls used. Entries under "Findings" are **candidates** for the lead to re-verify.

## Scope
Four structures of `org.apache.pulsar.common.util.collections`, chosen for plain memory that one thread writes
and another reads without a common lock (GUIDE §3a, items 2 and 3):

- `ConcurrentBitSet` — a `java.util.BitSet` behind a `StampedLock`; every read method runs the `BitSet` code in
  optimistic mode over the plain fields `words` / `wordsInUse` and validates the stamp afterwards
  (three test classes, one per suspicion, plus a litmus for the relaxed-memory one).
- `ConcurrentLongLongPairHashMap` — open-addressing table in a plain `long[]` behind a `StampedLock`,
  `get` reads four slots optimistically (the same design as `ConcurrentLongPairSet`).
- `ConcurrentLongHashMap` — the same idea, rewritten in 5.0.x around an immutable `Table` record published
  through a volatile field.
- `GrowableArrayBlockingQueue` — two-lock array queue: `data`, its slots and both indices are plain,
  consumers hold a `ReentrantLock`, producers a `StampedLock` in write mode, only `size` is volatile.

Left out: `ConcurrentLongPairSet` (same algorithm as the pair map; four-structure cap);
`ConcurrentOpenLongPairRangeSet` (a `ConcurrentSkipListMap` of `ConcurrentBitSet`s, compound operations with
no documented atomicity; one candidate from reading in Notes); `ConcurrentRoaringBitmap` (package-private,
plain read/write lock sections, no optimistic reads); `ConcurrentBitSetRecyclable` (deprecated, Netty recycler);
`OpenLongPairRangeSet`, `TripleLongPriorityQueue`, `SegmentedLongArray` (documented as not thread-safe);
`GrowablePriorityLongPairQueue` (every public method `synchronized`, `size` volatile);
`forEach` / `keys` / `values` / `items` of the maps ("do not guarantee thread safety" in the Javadoc);
`take` / `poll(timeout)` of the queue (`Condition.await`); `RateLimiter` and `AsyncSemaphoreImpl`
(`synchronized` sections driven by a scheduled executor); `FutureUtil`, `Backoff` (not looked at: helpers, not
data structures).

Classes named in the brief that `pulsar-common` 5.0.1 does not contain (checked against the upstream branches):
`ConcurrentOpenHashMap`, `ConcurrentOpenHashSet`, `ConcurrentSortedLongPairSet` exist on `branch-3.0` and
`branch-3.3` only; `ConcurrentLongLongHashMap` is on none of `branch-3.0` / `3.3` / `4.0` / `v5.0.1`;
`ConcurrentBitmapSortedLongPairSet` lives in `pulsar-broker`. No older version was fetched.

## Results
JDK 17 (the class files of `pulsar-common` 5.0.1 are version 61, so JDK 21 was not needed).
Custom scenarios only (`iterations(0)`), 2 threads; invocation cap per scenario 10 000 (bit set classes),
5 000 (maps), 1 500 (queue).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingBitSetGetDuringGrowTest | org.apache.pulsar.common.util.collections.ConcurrentBitSet | custom: `set(64)` ‖ `get(64)` on a fresh set | PASS | PASS | FAIL | BUG-JMM-WEAK candidate (F1) |
| BitSetGetDuringGrowLitmusTest | org.apache.pulsar.common.util.collections.ConcurrentBitSet | litmus: `set(64)` ‖ `get(64)`, all outcomes | not run (no such method) | PASS: exhausted, 110 executions, `true` 109, `false` 1 | FAIL: exhausted, 126 executions, `true` 122, `false` 2, `AIOOBE` 2 | BUG-JMM-WEAK candidate (F1) |
| FindingBitSetScanDuringClearTest | org.apache.pulsar.common.util.collections.ConcurrentBitSet | custom: `set(64)`; `clear(64)` ‖ `nextSetBit(0)` (second scenario with `safeLength()` not reached) | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| FindingBitSetCloneTrimTest | org.apache.pulsar.common.util.collections.ConcurrentBitSet | custom: `clone()` ‖ `set(1)`; `get(1)` | FAIL | FAIL (tool gap 3) | FAIL (tool gap 3) | BUG-SC candidate (F3), from `classic` only |
| ConcurrentLongLongPairHashMapTest | org.apache.pulsar.common.util.collections.ConcurrentLongLongPairHashMap | custom: `get` during a rehashing `put`; `get` during an overwriting `put` | not run | PASS | FAIL (second scenario) | TOOL-GAP (gap 1) |
| ConcurrentLongHashMapTest | org.apache.pulsar.common.util.collections.ConcurrentLongHashMap | custom: `get` during an expanding `put`; `get` during a shrinking `remove` | PASS | FAIL | FAIL | TOOL-GAP (gap 4) |
| GrowableArrayBlockingQueueTest | org.apache.pulsar.common.util.collections.GrowableArrayBlockingQueue | custom, capacity 1: `offer(1)`; `poll` ‖ `offer(2)`; and the same with two operations per thread | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `ConcurrentBitSet.get(i)` can throw `ArrayIndexOutOfBoundsException` while a concurrent `set(j)` grows the bit set — BUG-JMM-WEAK (candidate)
- Test: `tests/FindingBitSetGetDuringGrowTest.kt`, log: `out/logs/FindingBitSetGetDuringGrowTest.jmm.log`;
  litmus with the complete outcome sets: `tests/BitSetGetDuringGrowLitmusTest.kt`,
  `out/logs/BitSetGetDuringGrowLitmusTest.{jmm,sc}.log`; model cross-check: `herd/BitSetGetGrow*.litmus`.
- Scenario and observed results (fresh `new ConcurrentBitSet()`: one word of capacity):

  | Thread 1 | Thread 2 |
  |---|---|
  | set(64): void | get(64): ArrayIndexOutOfBoundsException |

  The `jmm` report has no result table: the checker itself throws while it performs the out-of-bounds read
  and prints the failure as "Wow! You've caught a bug in Lincheck" (tool gap 2). The stack trace in that
  report ends at `java.util.BitSet.get(BitSet.java:631)` ← `ConcurrentBitSet.get(ConcurrentBitSet.java:53)`,
  and the last event of the reader in the graph is the read request of element 1 of a one-element array.
  The litmus, which maps the exception to a value, gives under JMM `{true=122, false=2, AIOOBE=2}` over all
  126 consistent executions and under SC `{true=109, false=1}` over all 110 (both `exhausted=true`).
- Explanation. `ConcurrentBitSet.get` runs the `BitSet` code before it validates the stamp
  (`ConcurrentBitSet.java:52-54`):
  `long stamp = rwLock.tryOptimisticRead(); boolean isSet = super.get(bitIndex); if (!rwLock.validate(stamp)) {…}`.
  `BitSet.get` (JDK 17.0.21, `BitSet.java:631-632`) is
  `return (wordIndex < wordsInUse) && ((words[wordIndex] & (1L << bitIndex)) != 0);` — a plain read of
  `wordsInUse`, then a plain read of `words`.
  The writer holds the write lock (`ConcurrentBitSet.java:67`) and grows the set with two plain writes:
  `words = Arrays.copyOf(words, request)` (`BitSet.ensureCapacity`, `BitSet.java:340`) and then
  `wordsInUse = wordsRequired` (`BitSet.expandTo`, `BitSet.java:356`).
  In the reported graph the reader's `T1:16` reads `wordsInUse = 2` from the writer's `T0:35`, its `T1:18`
  reads `words = long[]#5`, the constructor's one-element array (rf `Init`), not the writer's `long[]#6`
  (`T0:33`), and `T1:19` is the read of `long[]#5[1]`.
  The reader's first access (`T1:8`, the volatile read in `tryOptimisticRead`, `StampedLock.java:623`) even sees
  the lock held (rf `T0:21`, the lock-acquiring CAS), so the stamp is 0 and the result would be discarded —
  but the exception leaves `get` before `validate` is called.
  Pattern: message passing over plain accesses (the later store is seen, the earlier one is not); it needs the
  writer's two stores or the reader's two loads to be reordered. The lock's fences do not order them:
  `U.storeStoreFence()` (`StampedLock.java:477`) sits between the CAS and both stores, `U.loadFence()`
  (`StampedLock.java:639`) is inside `validate`.
  Under SC it cannot happen: `words` is written before and read after `wordsInUse`, and the array only grows.
- Model check: herd7 under JAM21 says `Sometimes` for the distilled pattern, with the reader's stamp taken before
  the lock (`herd/BitSetGetGrow.java.litmus`) and with the lock seen held as in the graph
  (`herd/BitSetGetGrowLockSeen.java.litmus`); the Arm model says `Sometimes` for the instruction sequences
  HotSpot emits (`herd/BitSetGetGrow-arm.litmus`, `herd/BitSetGetGrowLockSeen-arm.litmus`:
  `CASAL; DMB ISHST; STR; STR; STLR` ‖ `LDAR; LDR; CMP; B.NE; LDR`). This is not tool gap 1: the litmus tests
  contain the lock's `storeStoreFence`, and no fence stands between the two stores or between the two loads.
- Contract: class Javadoc, "A {@code BitSet} that is protected by a {@code StampedLock} to provide thread-safe
  access. The {@link #length()} method is not thread safe and is not overridden because StampedLock is not
  reentrant."; `BitSet.get`: "@throws IndexOutOfBoundsException if the specified index is negative".
  `StampedLock` Javadoc on optimistic mode: "Optimistic read sections should only read fields and hold them in
  local variables for later use after validation. Fields read while in optimistic read mode may be wildly
  inconsistent, so usage applies only when you are familiar enough with data representations to check
  consistency and/or repeatedly invoke method {@code validate()}."
- Hardware: not run (scout mode). As written it cannot show on x86 hardware (needs store-store or load-load
  reordering, or a JIT that swaps the two loads); the Arm architecture allows it.
- Upstream: not found. Issue #22360 "ConcurrentBitSet is not thread safe" (2024) was closed by PR #22361, which
  gave the class its present form (write lock for the mutators, optimistic read with a read-lock fallback for
  every read method); no issue or PR mentions exceptions from the optimistic section.
  The file is byte-identical on `master`, `branch-4.0`, `branch-3.3`, `branch-3.0` (2026-11-18).
- Verified: `jmm` FAIL, `sc` PASS, `classic` PASS on the custom scenario; exhaustive SC and JMM outcome sets
  (litmus); execution explained from the graph and the source lines; contract quoted; JAM21 and Arm cross-check.
  Not verified: no hardware or jcstress run; the `jmm` failure is printed as a checker-internal error, so the
  reading "the JVM would throw here" rests on the graph and on `classic` reporting a real
  `ArrayIndexOutOfBoundsException` for the same kind of read in F2; callers were not audited (the client's ack
  tracker sizes its bit sets before publishing them, `PersistentAcknowledgmentsGroupingTracker.java:340-360` at
  `v5.0.1`, so it does not grow them concurrently).
- Confidence: high that the JMM and Arm allow it and that the code has no defence; low to medium that it is
  hit in practice. A jcstress run on AArch64 would raise it.

### F2. `ConcurrentBitSet.nextSetBit` throws `ArrayIndexOutOfBoundsException` when a concurrent `clear` empties the highest word — BUG-SC (candidate)
- Test: `tests/FindingBitSetScanDuringClearTest.kt` (first scenario), log:
  `out/logs/FindingBitSetScanDuringClearTest.classic.log` (also `.sc.log`, `.jmm.log`).
- Scenario and observed results (`classic`):

  | Thread 1 | Thread 2 |
  |---|---|
  | set(64): void | |
  | clear(64): void | nextSetBit(0): ArrayIndexOutOfBoundsException |

  `java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2 at
  java.util.BitSet.nextSetBit(BitSet.java:730) at ConcurrentBitSet.nextSetBit(ConcurrentBitSet.java:118)`.
  `sc` and `jmm` stop at the same read (`long[]#6[2]`, after `wordsInUse` read 2, then 0, then 0) and print it
  as a checker-internal error (tool gap 2).
- Explanation. `ConcurrentBitSet.nextSetBit` calls `super.nextSetBit(fromIndex)` in optimistic mode
  (`ConcurrentBitSet.java:117-118`) and validates afterwards (line 119). `BitSet.nextSetBit` re-reads the plain
  field `wordsInUse` in its loop: `if (++u == wordsInUse) return -1; word = words[u];` (`BitSet.java:728-730`).
  `clear(64)` under the write lock zeroes word 1 (`BitSet.java:549`) and `recalculateWordsInUse` sets
  `wordsInUse = 0` (`BitSet.java:139`) while the reader is between two iterations: word 1 reads 0, `++u` is 2,
  2 never equals 0, and `words[2]` is out of bounds. A plain interleaving; no reordering is needed.
- Same shape, from reading only: `safeLength()` → `BitSet.length()` reads `words[wordsInUse - 1]` after testing
  `wordsInUse == 0` (`BitSet.java:858-864`, index −1; second scenario of the test, never reached);
  `previousSetBit` (calls `length()`); `toByteArray()` sizes its buffer in one pass over `words[n - 1]` and fills
  it in a second (`BitSet.java:304-311`, `BufferOverflowException`); `toString()` runs
  `do { … } while (++i != endOfRun)` (`BitSet.java:1202-1204`) about 2^32 times if a `clear` lands between its
  `nextSetBit(i)` and `nextClearBit(i)`.
- Contract: as in F1 (class Javadoc, `StampedLock` Javadoc); `BitSet.nextSetBit`: "@throws
  IndexOutOfBoundsException if the specified index is negative".
- Hardware: plain interleaving; not stress-tested.
- Upstream: not found (same searches as F1).
- Verified: `classic`, `sc`, `jmm` all FAIL on the custom scenario; `classic` trace explained line by line;
  contract quoted. Not verified: the variants listed "from reading"; callers
  (`ConcurrentOpenLongPairRangeSet` scans and clears its per-key bit sets; PR #22966 moved the managed cursor's
  use of it under a lock).
- Confidence: high.

### F3. `ConcurrentBitSet.clone()` stores into the shared `words` field without the write lock; a completed `set` is lost — BUG-SC (candidate)
- Test: `tests/FindingBitSetCloneTrimTest.kt`, log: `out/logs/FindingBitSetCloneTrimTest.classic.log`.
- Scenario and observed results (`classic`; fresh `new ConcurrentBitSet()`):

  | Thread 1 | Thread 2 |
  |---|---|
  | cloneBits(): void | set(1): void |
  | get(1): false | |

- Explanation. `ConcurrentBitSet.clone()` calls `super.clone()` in optimistic mode
  (`ConcurrentBitSet.java:395-396`) and, if the stamp is stale, again under the *read* lock (line 401).
  `BitSet.clone()` is not read-only: `if (! sizeIsSticky) trimToSize();` (`BitSet.java:1098-1099`) and
  `trimToSize` does `words = Arrays.copyOf(words, wordsInUse);` (`BitSet.java:1118`).
  Trace: thread 1 computes the trimmed copy (`Arrays.copyOf(LongArray#1, 0)`); thread 2 runs `set(1)` completely
  under the write lock and puts the bit into `LongArray#1` (`BitSet.java:452`); thread 1 stores the empty copy
  into `words`; `validate` fails, the retry under the read lock trims again to a one-word array of zeros;
  `get(1)` returns false after `set(1)` has returned.
  From reading, not observed: if the store lands between the writer's `ensureCapacity` and its
  `words[wordIndex] |= …`, the writer indexes the trimmed array and `set` throws.
  Precondition: the size is not sticky — a set made by the no-arg constructor, or any set that has grown once
  (`ensureCapacity` clears `sizeIsSticky`, `BitSet.java:341`) — and `wordsInUse != words.length`.
- Contract: class Javadoc as in F1; `clone()` Javadoc: "Returns the clone of the internal wrapped
  {@code BitSet}."; PR #22361: "modifications must use the write lock".
- Hardware: plain interleaving; not stress-tested.
- Upstream: not found.
- Verified: `classic` FAIL, trace explained from the source lines, contract quoted. Not verified: `sc` and `jmm`
  fail for another reason (tool gap 3) and say nothing about this execution; callers
  (`ConcurrentOpenLongPairRangeSet.cardinality` clones its bit sets, line 303).
- Confidence: high for the interleaving.

## Tool gaps and limitations met
1. Known (GUIDE §5), now with a concrete case: `jdk.internal.misc.Unsafe.loadFence()` and `storeStoreFence()` are
   not modelled, and JDK 17's `StampedLock` relies on both (`validate`, `StampedLock.java:639`; `writeLock`,
   `StampedLock.java:477`). Under `jmm` an optimistic reader can therefore consume a write made under the write
   lock and still validate. `ConcurrentLongLongPairHashMapTest`, second scenario:

   | Thread 1 | Thread 2 |
   |---|---|
   | put(1, 1): true | |
   | get(1): 1:2 | put(1, 2): true |
   | get(1): 2:2 | |

   Graph (`out/logs/ConcurrentLongLongPairHashMapTest.jmm.log`): the reader's stamp read and its `validate` read
   both take the state 512 written before thread 2's CAS (`T1:23`, 512 → 640); in between it reads
   `long[]#9[6] = 1` (old) and `long[]#9[7] = 2` from thread 2's plain write `T1:41`
   (`ConcurrentLongLongPairHashMap.java:416`); no fence event appears in the graph. `sc` PASS.
   herd7: JAM21 `Never` with the two fences (`herd/SeqlockTornReadFences.java.litmus`), `Sometimes` without
   (`herd/SeqlockTornReadNoFences.java.litmus`); Arm `Never` (`herd/SeqlockTornRead-arm.litmus`).
   Any structure that validates plain reads with a `StampedLock` can show this under `jmm` on JDK 17
   as soon as a torn read is visible in an operation's result.
2. New: an out-of-bounds array read under `sc` / `jmm`. The checker intercepts the read and fetches the
   element's initial value reflectively (`ArrayElementMemoryLocation.read`, `MemoryLocation.kt:301`), which
   throws inside the checker; the operation still ends with an `ArrayIndexOutOfBoundsException`, but the report
   is printed as "Wow! You've caught a bug in Lincheck" with no result table.
   `out/logs/FindingBitSetScanDuringClearTest.sc.log` against the `classic` log of the same class.
3. New: `Object.clone()` of a non-array object. The copy is unknown to the object tracker and the first field
   write to it (`result.words = words.clone()`, `BitSet.java:1103`) throws `NullPointerException` at
   `MemoryLocationKt.getFieldAccessMemoryLocation` (`MemoryLocation.kt:61`); `sc` and `jmm` fail in an execution
   in which `clone()` reads nothing written by the other thread. `out/logs/FindingBitSetCloneTrimTest.{sc,jmm}.log`.
4. New: fields of Java `record` classes. `IllegalStateException: Cannot get object offset of field keys`
   (`UnsafeHolder.kt:274`; `sun.misc.Unsafe.objectFieldOffset` refuses record classes) on the first read of a
   record component. `ConcurrentLongHashMap` 5.0.1 keeps its table in
   `private record Table<V>(long[] keys, V[] values, int capacity)` (`ConcurrentLongHashMap.java:298`), so `sc`
   and `jmm` fail in the single-threaded initial `put`; `classic` passes both scenarios.
   `out/logs/ConcurrentLongHashMapTest.sc.log`. The structure has no relaxed-memory verdict.
   (The `[WARN] Failed to get object field offset for field arg$1` lines of other logs are the same refusal
   for hidden lambda classes.)
5. A PASS log carries no exploration statistics: for `GrowableArrayBlockingQueueTest` (cap 1 500 per scenario,
   67 s) and the `sc` passes it is unknown whether the scenarios were exhausted. Only the litmus reports it.

No tool-gap reproducers were written (scout mode).

## Notes
- 10 `hunt-*` calls: fetch, one compile, seven `hunt-run-class`, one `hunt-run` (`classic` of
  `FindingBitSetGetDuringGrowTest`, which `hunt-run-class` skips when `sc` passes). herd7 on seven litmus files.
  The fetch call carried the JDK 21 prefix of the brief; compile and all runs used the default JDK 17.
- No random scenarios were run. Every PASS above is for the listed custom scenarios only.
- `ConcurrentLongLongPairHashMapTest`: the first scenario (reader of a present key while another key's `put`
  rehashes the table from capacity 2 to 4) passed under `jmm` before the second one failed; `classic` not run.
- `GrowableArrayBlockingQueueTest`: `peek` and `size` are declared but not used by the scenarios; `sc` and
  `classic` not run. From reading, the plain slots are ordered by the volatile `size`: a producer writes the slot
  before incrementing it (`GrowableArrayBlockingQueue.java:161-163`), a consumer reads it after seeing
  `size > 0` (lines 95-96), and a slot is reused only after the consumer's decrement has been read.
- Keys for the map scenarios were chosen with `notes/hash_buckets.py` (a Python copy of the two hash functions),
  so that each scenario forces the intended rehash, shrink and probe path.
- Candidate from reading, not run: `ConcurrentOpenLongPairRangeSet.size()` caches its result with a
  check-then-act on two volatile fields (`ConcurrentOpenLongPairRangeSet.java:321-334`); an add that sets
  `updatedAfterCachedForSize = true` between the count and line 332 leaves a stale size cached until the next
  update. `toString()` has the same shape. The class documents no more than "A Concurrent set".
- Upstream files fetched for comparison are in `out/upstream/`; JDK line numbers refer to
  `/usr/lib/jvm/openjdk-17/src.zip` (17.0.21).
