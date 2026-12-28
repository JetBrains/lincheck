# cache2k/cache2k — verification (second run)

Artifact: `org.cache2k:cache2k-core:2.6.1.Final` (with `cache2k-api:2.6.1.Final`), JDK 17, Lincheck 64b0c39d.
2.6.1.Final is the newest release on Maven Central (`maven-metadata.xml`: `<release>2.6.1.Final</release>`).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. Two concurrent puts of new keys leave more entries than `entryCapacity` (agent: BUG-SC) | `BY-DESIGN` | Source of `insertNewEntry`/`AbstractEviction` read; `classic` re-run (FAIL, same interleaving); new real-thread stress test (overshoot of 1 seen); Javadoc, user guide and upstream tests read (GET); issues and `master` checked |
| F2. Default loop bound 50 reports the 64-slot rehash as a livelock (agent: LINCHECK-FALSE-POSITIVE) | `LINCHECK-FALSE-POSITIVE` (tool, L32) | Log lines of `out/logs/loopbound50/`; loop bound of the rehash in the source |
| Note: `StampedLock` optimistic reads no longer fail falsely under `jmm` | conclusion holds | L05 (`data/lincheck-issues.json`, status `fixed`, commit `a5c12aff`), contained in 64b0c39d (GitHub compare: `ahead_by=33 behind_by=0`); fence table in the kit's Lincheck sources; `StampedHashLitmusTest` log |
| `sc`/`jmm` TIMEOUTs of the cache-level tests | L26 | HUNT_RESULT lines and the last scenario reached in each log |

## F1. Two concurrent puts of new keys leave more entries in the cache than `entryCapacity`

**Verdict: BY-DESIGN.** The behaviour is real and the interleaving is exactly as the agent describes.
But the maintainers accept this overshoot: their own stress test allows the capacity plus one entry per writer
thread, and the user guide shows a cache above its capacity with no eviction running.
The overshoot found here stays within that tolerance on both counts.

### Source (re-derived)
- `HeapCache.put` (`HeapCache.java:889-905`) calls `lookupOrNewEntry` (line 891), which calls `insertNewEntry`
  (lines 1120-1123) on a miss.
- `insertNewEntry` (`HeapCache.java:1181-1197`): `eviction.evictEventuallyBeforeInsertOnSegment(hc)` (line 1184),
  then under the hash segment's `StampedLock` write lock `hash.insertWithinLock` (line 1188) and
  `eviction.submitWithoutTriggeringEviction(e)` (line 1190), whose boolean result is dropped.
- For capacity 1 there is a single `ClockProPlusEviction`, no `SegmentedEviction`
  (`EvictionFactory.java:121-123` returns 1 segment below capacity 1000; line 73).
  `evictEventuallyBeforeInsertOnSegment` → `evictEventually(1)` (`AbstractEviction.java:260`, `:265`), which decides
  under the eviction monitor (lines 284-286) with `fillEvictionChunk` → `isEvictionNeeded(1)` (line 305):
  `getSize() + spaceNeeded - evictionRunningCount > maxSize` (line 254), with `getSize() = hotSize + coldSize`
  (`ClockProPlusEviction.java:220-222`). Then it releases the monitor. Nothing reserves the room for the caller.
- `submitWithoutTriggeringEviction` (`AbstractEviction.java:137-148`) adds the entry to the list (line 141) and
  returns `isEvictionNeeded(1)` (line 146).
- Both threads lock different hash segments (keys 3 and 4, slots 3 and 4), so the segment lock does not serialise them.
- The extra entry stays until the next call of `evictEventually`. For a plain `HeapCache` that is the next insert of a
  new key. `EntryAction.java:1259` (`evictionHint`) is only on the `WiredCache` path, and no idle scan is configured.
  That next insert evicts up to two entries (lines 288-301, `loop = 1` without a weigher), so it corrects the overshoot.
- By reading, the overshoot is bounded by the number of inserts that are between their check and their submit at the
  same moment, so one entry per concurrent writer. Each insert that finds the size above the limit evicts.
  (This is a reading, not exhaustively shown.)

### Evidence without Lincheck's memory model
- `classic` re-run: `out/verify-logs/org.cache2k.core.FindingEvictionCapacityExceededTest.classic.log`, FAIL in 38 s,
  `present(): 2` (line 108). Same interleaving as the agent's log: T1 `getSize(): 0` → stores at
  `StampedHash.java:192` → switch after reading `segmentSize` at line 193; T2 `getSize(): 0`, inserts,
  `submitWithoutTriggeringEviction(Entry#2): true` with `getSize(): 1`; T1 submits, `getSize(): 2`.
- Real threads (`tests/VerifyEvictionCapacityStressTest.kt`, new; log
  `out/verify-logs/org.cache2k.core.VerifyEvictionCapacityStressTest.stress.log`): in each of 20,000 rounds T threads
  put one new key each, released by a barrier, and the main thread counts `cache.keys()` once all are idle.
  - 2 threads, capacity 1: `{1=19998, 2=2}`
  - 4 threads, capacity 1: `{1=20000}`
  - 8 threads, capacity 1: `{1=20000}`
  - 4 threads, capacity 10: `{4=1, 8=1, 10=19996, 11=2}` (4 and 8 are the first rounds, before the cache fills)

  So the overshoot happens on a real JVM, it lasts while the cache is idle, and it was never more than one entry.

### Contract
- Violated literally: `Cache2kBuilder.entryCapacity` (cache2k-api 2.6.1.Final, `Cache2kBuilder.java:359-361`,
  re-fetched from tag `v2.6.1.Final`): "The maximum number of entries hold by the cache. When the maximum size is
  reached, by inserting new entries, the cache eviction algorithm will remove one or more entries to keep the size
  within the configured limit." `Cache` class Javadoc (`Cache.java:60-62`): the cache "automatically controls the
  amount of entries in the cache to stay within configured resource limits".
- User guide 2.6.1.Final, §2.2 (https://cache2k.org/docs/latest/user-guide.html#using-a-cache): "The cache has a
  maximum capacity of 100 entries. When the limit is reached an entry is automatically removed that is not used very
  often. This is called eviction." Nothing about concurrency.
- What allows an overshoot:
  - The user guide, §13.4 "`toString()` Output" (https://cache2k.org/docs/latest/user-guide.html#tostring-output),
    gives as its example `Cache{database}(size=50003, capacity=50000, … evictionRunning=0, …)`. That is a cache 3
    entries above its capacity with no eviction running.
  - The maintainers' stress test `cache2k-core/src/test/java/org/cache2k/core/ChangeCapacityStressTest.java`
    (tag `v2.6.1.Final`, lines 86-88), with 4 writer threads (line 49), checks after `tst.run()` (line 84) only:
    `assertThat(getInternalCache().getTotalEntryCount()).as("cache meeting cap limit (flaky)")
    .isLessThanOrEqualTo(effectiveCapacity + threads)`. So the accepted bound is the capacity plus one entry per
    concurrent writer, at rest. That test also changes the capacity concurrently.
  - The internal Javadoc of `AbstractEviction` (`AbstractEviction.java:36-41`) explains the choice not to make
    inserting threads wait "to avoid overflowing the system".
  - The only explicit "approximate" wording is for the weight limit (`Cache2kBuilder.java:859-860`): "tries the best
    to keep the cache within its maximum weight limit, but eviction may kick in before or after reaching the limit".
- The brief's test: the overshoot lasts while the cache is idle (stronger), but it does not grow beyond one entry per
  concurrent writer. The maintainers' tolerance (`capacity + threads`, checked after the writers stop) covers both.
  So the outcome is within what upstream documents by example and asserts in its tests. BY-DESIGN.
- If the lead weighs the literal Javadoc sentence higher: REAL-BUG, BUG-SC, severity **low**. The capacity is
  exceeded by at most one entry per concurrent writer, the next insert corrects it, and no operation returns a wrong
  result.

### Upstream
- Issues searched (GET, `search/issues`): capacity, eviction size, exceed, entryCapacity, more entries, concurrent
  eviction, size limit. Not found. #104 ("strictEviction does not disable chunking") is single-threaded chunking.
  In it the maintainer writes "the assumption that eviction happens only when the cache reached its maximum capacity
  isn't working consistently".
- `master` (last commit `6cf589ea`, 2025-02-02): `HeapCache.insertNewEntry` (now lines 1210-1226) and
  `AbstractEviction.isEvictionNeeded`/`submitWithoutTriggeringEviction` are unchanged.

### Explanation and story
`explanations/F1.md`: the line numbers and values check out against `sources/` and the logs.
I added to the contract section the upstream tolerance and the user guide example, and the real-thread result to the
end. `stories/F1.json` is unchanged: the `--check-story` check gives `6 steps, 0 problem(s)`.

## F2. Default loop bound 50 reports the `StampedHash` rehash as a livelock

**Verdict: LINCHECK-FALSE-POSITIVE (tool), Lincheck defect L32.** The loop bound of 50 cuts a finite loop.
- The loop: `StampedHash.rehash` scans every slot of the old table, `for (i = 0; i < sl; i++)` (`StampedHash.java:345`).
  The table starts with `INITIAL_HASH_SIZE = 64` slots (line 42; `Math.max(INITIAL_HASH_SIZE, LOCK_SEGMENTS * 4)`,
  line 99). The loop ends after 64 iterations.
- The log `out/logs/loopbound50/org.cache2k.core.StampedHashTest.classic.log` shows:
  - line 19: `= The execution has hung =`
  - line 26: `| insert(2): <hung> | contains(0): true |`
  - line 46: `All unfinished threads are in livelock due to non-terminating loops`
  - line 312: `loop(51 iterations) at StampedHash.rehash(StampedHash.java:345)`

  The other thread has finished by then (the interleaving puts both `contains` before `insert(2)`).
- `sc`/`jmm` (`…sc.log:18`, `…jmm.log:18`): `IllegalStateException: Non-determinism found`, then "Reporting the first
  execution without execution trace" with the same hang. The trace replay failing is L29.
- L32 (`LINCHECK-OPEN-DEFECTS.md`: "A finite loop of more than 50 iterations is reported as a hang", default
  `loopBound = 50`) matches. With `loopBound = 1000`, `StampedHashTest.classic` passes all 8 scenarios
  (`out/logs/org.cache2k.core.StampedHashTest.classic.log`, PASS, 26 s).

## Note: `StampedLock` optimistic reads under `jmm` (GUIDE-ADDENDUM §B1.5)

The agent's conclusion holds.
- The false positives of §B1.5 were defect **L05**: "`VarHandle.storeStoreFence/loadLoadFence` and the `Unsafe` fences
  are not modelled". `data/lincheck-issues.json` gives its effect as "every `StampedLock` optimistic read on JDK 17
  validates a torn read". It has status **`fixed`**, fix `a5c12aff` ("Lincheck models `Unsafe` fences and
  `storeStoreFence`/`loadLoadFence`"). Because it is fixed, it is not in `LINCHECK-OPEN-DEFECTS.md`.
- 64b0c39d contains that commit: GitHub compare `a5c12aff...64b0c39d` gives `status=ahead ahead_by=33 behind_by=0`.
  The kit's `lincheck-libs/LINCHECK_COMMIT` is `64b0c39d…`.
- The kit's Lincheck sources model the fences.
  `lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:958-962` has `Unsafe` entries `fullFence`
  (VOLATILE), `storeFence`/`storeStoreFence` (RELEASE), and `loadFence`/`loadLoadFence` (ACQUIRE).
  Lines 885-889 have the same for `VarHandle`.
  JDK 17's `StampedLock.writeLock` uses `U.storeStoreFence()` (it appears in the trace,
  `loopbound50/…classic.log`, `StampedLock.writeLock(StampedLock.java:477)`), and `validate` uses `U.loadFence()`
  (`upstream/StampedLock17.java:477`, `:639`).
- `out/logs/org.cache2k.core.StampedHashLitmusTest.jmm.log`:
  - `headInsert JMM: exhausted=true completed=45`, `values={true=45}`. The reader can reach the new chain head with a
    stale `another` link and must then be sent to the read lock by `validate`; no execution returned `false`.
  - `firstInsert JMM: exhausted=true completed=44`, `values={true=43, false=1}` (both answers are linearizable).
  - `HUNT_RESULT … status=PASS`.
- So §B1.5 ("every `StampedLock` optimistic read fails falsely under `jmm` on JDK 17") is out of date for 64b0c39d.
  Fences still do not order plain accesses in every shape: L10 is open, and its effect lists "two plain reads
  separated by an acquire fence going backwards". So a `jmm` failure in a seqlock still needs a herd check.
- Limit: the `StampedHashTest.jmm` run (bounded, with the rehash) timed out (L26), so the rehash ‖ lookup shape has no
  exhaustive `jmm` result.

## `sc`/`jmm` timeouts: L26

Every `sc`/`jmm` run of a cache-level test ended `TIMEOUT` at 120 s:
- `HeapCacheTest.jmm` stopped in scenario 2/4 (log line 102).
- `FindingEvictionCapacityExceededTest.{sc,jmm}` and `EvictionCapacityTest.{sc,jmm}` stopped in their only scenario.
- `StampedHashTest.{sc,jmm}` stopped in scenario 3/8 (line 30).

`classic` ended the same budgets in 14-54 s (PASS or FAIL). L26: `StampedLock` is not a silent section and its CAS loops are
explored event by event, on top of the monitors of every cache operation. These are timeouts, not results.

## Not re-checked
The agent's tool gap T2 (a `jmm` hang during lazy retransformation of `kotlin.collections` classes,
`out/logs/first-version/…FindingEvictionCapacityExceededTest.jmm.log:101-102`, `:145`) is not a candidate. I did not
re-check it.

## Runs made (3 of 10 `hunt-*` calls)
1. `bin/hunt-compile repos/cache2k` (adds `tests/VerifyEvictionCapacityStressTest.kt`): compiled 7 files.
2. `HUNT_LOG_DIR=repos/cache2k/out/verify-logs bin/hunt-run repos/cache2k org.cache2k.core.FindingEvictionCapacityExceededTest classic 120`:
   FAIL, 38,215 ms.
3. `HUNT_LOG_DIR=repos/cache2k/out/verify-logs bin/hunt-run repos/cache2k org.cache2k.core.VerifyEvictionCapacityStressTest stress 300`:
   FAIL (overshoot seen), 25,588 ms.

GET requests: raw files at tag `v2.6.1.Final` and `master`, the cache2k.org user guide, GitHub issue search, issue
#104 and its comments, code search, commits/tags, the Lincheck compare, and Maven Central metadata.
