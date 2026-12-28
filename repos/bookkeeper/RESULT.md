# apache/bookkeeper — org.apache.bookkeeper:bookkeeper-common:4.18.2, org.apache.bookkeeper:bookkeeper-server:4.18.2

Second run, scout mode: custom scenarios only, JDK 17 (class files are version 61; JDK 21 not needed).
`bookkeeper-server` was fetched with `HUNT_INTRANSITIVE=1` (jar only; its classes under test need nothing beyond
Guava, which `bookkeeper-common` brought).
14 of the 18 allowed `hunt-*` calls: 2 fetch, 2 compile, 4 `hunt-run-class`, 3 explicit `classic`, 3 `jmm` re-runs
with a 300 s timeout after 120 s timeouts. No candidates.

## Scope
`bookkeeper-common` 4.18.2 has no structure with relaxed accesses: no `lazySet`/`putOrdered`/`VarHandle`/`Unsafe`
anywhere in its sources (grep over `sources/`). The relaxed-memory-relevant code of the project is the family of
open-addressing maps of `bookkeeper-server`, `org.apache.bookkeeper.util.collections`: every section is a
`StampedLock`; `get`/`contains` read the plain table slots in optimistic mode and return them when
`validate(stamp)` succeeds, all writers hold the write lock (GUIDE §3a, item 3: optimistic reads).
Four of the six maps were tested, chosen for different table layouts:

- `ConcurrentLongHashMap` — rewritten upstream in #4771 (May 2026, fix of #4684 "may throw an
  ArrayIndexOutOfBoundsException"): keys and values in two arrays bundled with the capacity in
  `private record Table<V>(long[] keys, V[] values, int capacity)` (`ConcurrentLongHashMap.java:320`), published
  through `private volatile Table<V> table` (line 324); `get` at lines 353–407.
- `ConcurrentOpenHashMap` — keys and values interleaved in one `volatile Object[] table`
  (`ConcurrentOpenHashMap.java:305`), separate `volatile int capacity` (line 307); `get` at lines 335–386.
- `ConcurrentLongLongHashMap` — the same layout in a `long[]`, plus in-place `addAndGet` and `compareAndSet`
  (`ConcurrentLongLongHashMap.java:536–652`); `get` at lines 423–473.
- `ConcurrentLongHashSet` — one `long[]` slot per item, `-1` empty, `-2` tombstone; `contains` at
  `ConcurrentLongHashSet.java:303–351`.

All four were built with one section, `expectedItems(1)`, `autoShrink(true)`, `mapIdleFactor(0.5f)`, so the
keys 1, 2, 3 (which all hash to slot 0 at capacity 4, `notes/hash_buckets.py`) grow the table 1 → 2 → 4 → 8 and a
remove can shrink it 8 → 4. Each class has three custom scenarios: (1) two optimistic readers of colliding keys
while a put/add of a third colliding key expands the table 4 → 8; (2) readers whose probe passes a tombstone while
a remove empties another slot and shrinks the table 8 → 4; (3) a write that reuses a tombstone (or, for
`ConcurrentLongLongHashMap`, an in-place `addAndGet`) against two reads. `ConcurrentOpenHashMapTest` was run first
with a heavier scenario 3 (two writes, `remove(1)` then `putIfAbsent(3, 30)`, in one thread); the other three
classes were given a one-write scenario 3 before their first run because that one timed out.

Contract: each class says it "Provides similar methods as a `ConcurrentMap`"
(`ConcurrentLongHashMap.java:35`, `ConcurrentOpenHashMap.java:36`, `ConcurrentLongLongHashMap.java:37`;
`ConcurrentLongHashSet.java:33`: "as a ConcurrentSet<Long>"), i.e. linearizable single-key operations; `forEach`,
`keys`, `values`, `asMap`, `items` are documented as not thread-safe ("WARN: method forEach do not guarantee thread
safety, nor do the keys and values method", `ConcurrentLongHashMap.java:41` and the same in the others) and were
left out, as were `size`/`isEmpty`/`capacity` (statistics).

Left out:
- `ConcurrentLongLongPairHashMap` and `ConcurrentOpenHashSet` — the same algorithm as the tested maps
  (four-structure cap); the Pulsar copy of the pair map was tested in the first run.
- `bookkeeper-common` queues: `BatchedArrayBlockingQueue` and `GrowableBatchedArrayBlockingQueue` take one
  `ReentrantLock` in every method except `remainingCapacity()` (a plain read of `size`, a statistic), so they are
  linearizable against themselves by construction; `take`/`put`/timed `poll` are `Condition.await` based.
  `BlockingMpscQueue` extends JCTools' `MpscArrayQueue` (jctools-core 4.0.6) and adds only spin loops over
  `relaxedOffer`/`relaxedPoll`; see Notes for the first run's F1.
- `GrowableMpScArrayConsumerBlockingQueue` (named in the brief) is not in the released 4.18.2 jar (it exists at the
  `v4.18.2-rc0` tag and was removed from `master`; the released jar has `GrowableBatchedArrayBlockingQueue`).
- `RecyclableArrayList`, `Watchable` (Netty `Recycler`, thread-local pools, `synchronized`), `MemoryLimitController`
  (one `AtomicLong` plus `Condition`), `Lifecycle`/`AbstractLifecycleComponent` (no thread-safety contract),
  `SharedResourceManager` (`synchronized`, static singleton, scheduled executor), `SingleThreadExecutor`,
  `OrderedExecutor` (thread pools), `SkipListArena` (volatile/CAS only, needs a `ServerConfiguration`),
  `FileInfoBackingCache`, `SingleDirectoryDbLedgerStorage`, `WriteCache`/`ReadCache` (files, RocksDB, off-heap
  `ByteBuf`s).

## Results
Custom scenarios only (`randomScenarios = 0`), 2 threads, up to 3 000 invocations per scenario, checker timeout
120 s (300 s for the `jmm` re-runs, logs in `out/logs/jmm-300s/`).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ConcurrentLongHashMapTest | org.apache.bookkeeper.util.collections.ConcurrentLongHashMap | put, putIfAbsent, get, remove | PASS (52.8 s) | PASS (98.4 s) | TIMEOUT at 120 s in scenario 3 (1–2 passed); PASS at 300 s (70.5 s) | NO-FINDING |
| ConcurrentOpenHashMapTest | org.apache.bookkeeper.util.collections.ConcurrentOpenHashMap | put, putIfAbsent, get, remove | PASS (62.0 s) | TIMEOUT at 120 s in scenario 3 (1–2 passed) | TIMEOUT at 120 s and at 300 s, both in scenario 3 (1–2 passed) | NO-FINDING (scenario 3 unverified under sc/jmm) |
| ConcurrentLongLongHashMapTest | org.apache.bookkeeper.util.collections.ConcurrentLongLongHashMap | put, addAndGet, compareAndSet, get, remove | PASS (42.5 s) | PASS (118.4 s) | TIMEOUT at 120 s in scenario 3 (1–2 passed); PASS at 300 s (122.0 s) | NO-FINDING |
| ConcurrentLongHashSetTest | org.apache.bookkeeper.util.collections.ConcurrentLongHashSet | add, remove, contains | PASS (41.5 s) | not run (jmm passed) | PASS (109.4 s) | NO-FINDING |

"Scenario 3 (1–2 passed)": the log prints the header of every scenario before exploring it and stops at the first
failure, so a timeout after the third header means the first two scenarios passed.
The `classic` runs were started explicitly (`hunt-run … classic 120`), because an `sc`/`jmm` pass does not cover
real-time order (addendum B2); for `ConcurrentOpenHashMapTest` `hunt-run-class` ran it itself after `sc` timed out.
The timings vary with the machine's load: the same `ConcurrentLongHashMapTest.jmm` took more than 120 s in the first
run and 70.5 s in the second.

## Findings
None. No checker reported a failure.

The optimistic read path is a textbook sequence lock: the stamp is read (`tryOptimisticRead`, a volatile read of
the lock state), then the table reference (volatile), then plain slots, then `validate(stamp)` (load fence plus a
re-read of the state, JDK 17 `StampedLock.java:638–639`); writers set the lock state with a CAS followed by a
store-store fence before writing slots (`StampedLock.java:473–477`; the file was fetched from `openjdk/jdk17u` into
`out/upstream/jdk17/` because the local `src.zip` link is dangling).
Every `get`/`contains` derives bucket and probe mask from the array (or record) it read, not from the separate
`capacity` field (`ConcurrentOpenHashMap.java:340–342`, `ConcurrentLongLongHashMap.java:427–429`,
`ConcurrentLongHashSet.java:308–310`, the record in `ConcurrentLongHashMap.java:358–361`), which is what upstream
fixed in #4066 and #4771 for the out-of-bounds reads of #4316, #4318 and #4684; no scenario here produced an
exception or a wrong value, including the expand and shrink paths that those issues reported.

## Tool gaps and limitations met
1. Java `record` fields: `[WARN] Failed to get object field offset for field keys` (and `values`, `capacity`) at the
   start of every `ConcurrentLongHashMapTest` log under `sc` and `jmm`. In the first run the same record (Pulsar's
   copy of this map) crashed the event-structure checker on the first record read; with the current kit it is only
   a warning and the run completes. The record component reads are then presumably not modelled as events; that
   costs nothing here because the components are `final` and the record is published through a volatile field, but
   a weak behaviour on a record field would not be found.
2. `StampedLock` fences: the first run's false `jmm` failures of optimistic reads (Pulsar
   `ConcurrentLongLongPairHashMap`, `data/rejected-candidates.json`, Lincheck issue L05, fixed upstream in Lincheck)
   did not reappear: every scenario that finished under `jmm`, including the in-place value update read twice
   (`ConcurrentLongLongHashMapTest` scenario 3, the shape of the first run's false positive), passed.
3. TIMEOUT: `ConcurrentOpenHashMapTest` scenario 3 (one thread with two write-locked operations against two
   optimistic reads) does not finish under `sc` in 120 s or under `jmm` in 300 s; `classic` passes it.
   The `[WARN] Failed to get object field offset for field arg$1/arg$2` lines in the other logs are hidden lambda
   classes, as in the first run.

## Notes
- Pulsar-family maps (GUIDE-RUN2 §4): the first run's confirmed findings for Pulsar (F17, F60, F61) are all in
  `ConcurrentBitSet`, which BookKeeper does not have (grep over `sources/`); its Pulsar map entries were tool gaps
  (fences, records), see above. The BookKeeper copies tested here show no finding.
- Upstream: the four tested files are identical on `master` and in the 4.18.2 sources jar
  (`out/upstream/*.master.java`). Issue search for the four class names (GET) found only closed issues
  (#1606, #3705, #4316, #4318, #4684, #4777).
- `BlockingMpscQueue` inherits `offer(E)` and `poll()` unchanged from `org.jctools.queues.MpscArrayQueue` of
  jctools-core 4.0.6, whose `MpscArrayQueue.java` is identical to the 4.0.7 file of the first run
  (`out/upstream/jctools/MpscArrayQueue-4.0.6.java`, `diff` against `repos/jctools/sources`). So the first run's F1
  ("`MpscArrayQueue.offer` reports full after a completed poll made room", store buffering) is present in
  `BlockingMpscQueue.offer(E)` by inheritance. Not re-tested here: it is the dependency's code, and BookKeeper's own
  `put`, timed `offer`, `take` and timed `poll` retry `relaxedOffer`/`relaxedPoll` in a loop, so they are not
  affected.
- No random scenarios were run; every PASS above holds for the listed custom scenarios only.
- `notes/hash_buckets.py` is a Python copy of the maps' hash function, used to pick the colliding keys.
