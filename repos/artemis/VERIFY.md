# Verification — apache/artemis (org.apache.artemis:artemis-commons:2.57.0, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `ConcurrentLongHashMap.get` returns `null` for a present key while another thread's `put` rehashes (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `Section.get`/`put`/`rehash` read line by line; bucket indices of keys 1–3 recomputed by hand (capacity 4: 0, 0→1, 0→2; capacity 8: 4, 0, 4→5); agent's classic trace matched to the source; `classic` re-run (FAIL, same result); B1/B3 shapes ruled out; Javadoc quoted; JIRA and GitHub searched; default branch diffed; BookKeeper fix read. |
| F2. `SizeAwareMetric` stays "over" with size 0 after a concurrent `addSize(1)` and `addSize(-1)` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `addSize`/`checkOver`/`checkUnder` read; both sequential orders recomputed; agent's classic trace matched to the source; `classic` re-run (FAIL, same result); new verifier test with the broker's callback wiring (`classic` FAIL: `over()` once, `under()` never, `full` stays true at size 0); contract looked for in the class, its callers (`PagingStoreImpl`, `PagingManagerImpl`), the user manual, the upstream tests and the class's history; JIRA and GitHub searched; default branch diffed. |

Upstream files read for this verification (GET from raw.githubusercontent.com) are kept in `verify-src/`.

## F1. `ConcurrentLongHashMap.get` returns `null` for a present key while another thread's `put` rehashes the table

**Source** (`sources/org/apache/activemq/artemis/utils/collections/ConcurrentLongHashMap.java`, identical to
apache/artemis main `f6ec4a8ad0`):

- `new ConcurrentLongHashMap<>(2, 1)`: one section, `perSectionCapacity = (int) (2 / 0.66f) = 3` (line 66),
  `alignToPowerOfTwo(3) = 4` (line 209), `resizeThreshold = (int) (4 * 0.66f) = 2` (line 214).
- Hashes (line 491–496, low 32 bits as `keyHash`): key 1 → slot 0 of 4 / slot 4 of 8, key 2 → 0 / 0, key 3 → 0 / 4.
  So `put(1)` uses slot 0, `put(2)` slot 1, `put(3)` slot 2; `usedBuckets` becomes 3 > 2 and `put` calls `rehash`
  under the write lock (lines 277, 330–332). `rehash` (446–466) inserts key 1 at 4, key 2 at 0, key 3 at 5 of the new
  arrays, swaps `keys`/`values` (461–462, plain) and then `CAPACITY_UPDATER.lazySet(this, 8)` (464).
- `get` (218–271) re-reads the volatile `capacity` at the top of *every* loop turn (226) and reduces the carried
  `bucket` with it (227). The rehash test at line 250 compares that per-turn local with `this.capacity`, so it only
  catches a rehash that happens inside one turn. A rehash that completes between two turns makes the next turn read
  8, continue with `bucket = 1` in the new table (empty), fail `validate` (233), take the read lock (244), re-read the
  same empty slot (246–247), pass the check 8 == 8 (250) and return `null` (258–260).
- The agent's explanation is correct in every line number. The classic trace
  (`out/logs/FindingLongHashMapGetDuringRehashTest.classic.log`) shows exactly this: iteration 1 reads
  `capacity ➜ 4`, `LongArray#1[0] ➜ 1`, `validate(768): true`; switch; `put(3, 3)` with `rehash()` and
  `capacity.lazySet(8)`; iteration 2 reads `capacity ➜ 8`, `signSafeMod(1, 8): 1`, `LongArray#2[1] ➜ 0`,
  `Array<Object>#2[1] ➜ null`, `validate(768): false`, `readLock()`, `capacity ➜ 8`, result `null`.
- The sibling `ConcurrentLongHashSet.contains` restarts from the hash on the lock fallback
  (`ConcurrentLongHashSet.java:220`), and so does BookKeeper's rewritten copy (bookkeeper master
  `ConcurrentLongHashMap.java:387`, `bucket = signSafeMod(keyHash, table.capacity())`).

**Contract.** `ConcurrentLongHashMap.java:30-36`: "Map from long to an Object. Provides similar methods as a
{@literal ConcurrentMap<long,Object>} with 2 differences: No boxing/unboxing from long -> Long; Open hash map with
linear probing, no node allocations to store the values". `java.util.Map.get`: "Returns the value to which the
specified key is mapped, or null if this map contains no mapping for the key." Key 2 is mapped before both
operations start and `put(3, 3)` does not touch it, so every linearization gives `get(2) = 2`. Nothing in the class
weakens `get` (the only "stale value won't hurt" comments are on `size()`/`isEmpty()`, lines 79 and 105).

**Checker artefacts.** None: the failure is reproduced by the `classic` checker on real memory with one thread switch
between loop turns; the decisive reads are taken under the read lock, not an optimistic read (B1.5 does not apply);
the map is created in the test's constructor; no static mutable state is involved (`DeletedValue` is a constant).

**Evidence (no relaxed-memory model).** `classic` FAIL (agent and verifier re-run), `sc` and `jmm` FAIL with the same
result.

**Upstream.** Not found: Apache JIRA (`text ~ "ConcurrentLongHashMap"`, 15 issues) has ARTEMIS-1664 (NPE when
`capacity` was published before the arrays; fixed 2.5.0), ARTEMIS-1702 (`lazySet` of `capacity`), ARTEMIS-1494
(AIOOBE in `get`, closed Incomplete), none about the restart logic. GitHub PRs of apache/artemis mentioning the
class: none touch `get`. Identical on main and in 2.57.0, the latest release on Maven Central. The BookKeeper/Pulsar
copies of the same `get` were rewritten by apache/bookkeeper#4066 (merged 2024-04-28) and apache/pulsar#18390
(merged 2023-09-15), both motivated by `ArrayIndexOutOfBoundsException`; the rewrite also removes this failure.

**Severity: high** — `get`, a core operation, returns a wrong result (`null` for a present key). Whether a
production caller runs `get` concurrently with a growing `put` was not analysed (`JournalImpl.records` is accessed
inside its single `appendExecutor`, so the journal is probably not exposed).

## F2. `SizeAwareMetric` stays "over" with size 0 after a concurrent increase and decrease

**Source** (`sources/org/apache/activemq/artemis/utils/SizeAwareMetric.java`, identical to apache/artemis main):

- `addSize` (154–190): `currentSize = sizeUpdater.addAndGet(this, delta)` (172, atomic), then `checkOver` for a
  positive delta (184) or `checkUnder` for a negative one (186), both deciding from that private snapshot.
- `checkOver` (251–269): `isOverSize(currentSize)` (`currentSize >= maxSize`, 240) and
  `changeFlag(FREE, PENDING_OVER_SIZE)` (252), `over()` (255), `changeFlag(PENDING_OVER_SIZE, OVER_SIZE)` (257).
- `checkUnder` (203–233): `isUnderSize(currentSize)` (`currentSize < lowerMarkSize`, 236) and
  `changeFlag(OVER_SIZE, PENDING_FREE)` (204); only then `under()` (213) and `FREE` (215).
- With limit = lower mark = 1: T1 `addAndGet(1)` → 1, `isOverSize(1)` true, switch before the CAS at 252; T2
  `addAndGet(-1)` → 0, `isUnderSize(0)` true, CAS `OVER_SIZE → PENDING_FREE` fails (flag is `FREE`), `under()` skipped;
  T1 resumes, CAS `FREE → PENDING_OVER_SIZE` succeeds, `over()`, `OVER_SIZE`. Afterwards `isOver()` (`flag > FREE`,
  line 80) is `true` and `getSize()` (92) is 0. The agent's line numbers are right; the classic trace shows these
  exact events. All accesses are volatile or atomic: an interleaving bug.
- Sequential orders: add first → over, then 0 < 1 and flag `OVER_SIZE` → under → `FREE`; remove first → −1 (flag
  `FREE`, CAS fails harmlessly), then 0 (not ≥ 1) → `FREE`. Both end with `isOver() == false`.

**Contract.** The class has no Javadoc (the only Javadoc, on the no-argument constructor, says "To be used in a case
where we just measure elements"; same at the introducing commit `0966f2d7a0`, ARTEMIS-3720). I accept an evident
contract because the class's code and every caller make the invariant unmistakable — after the size falls below the
lower mark, the metric leaves the over state and fires `under()`; an `over()` is always followed by an `under()`:

- The class itself: the `PENDING_*` states and CAS transitions (lines 34, 142–144, 204–215, 252–257) exist only to
  make over/under transitions safe under concurrent `addSize` calls; `checkUnder` fires `under()` exactly when the size
  is below the lower mark and the state is over.
- `PagingStoreImpl.java` (main) lines 220–221 build each address's metric with lower mark = limit
  (`new SizeAwareMetric(maxSize, maxSize, maxMessages, maxMessages).setUnderCallback(this::underSized).setOverCallback(this::overSized)`),
  and lines 263–270 are the only writers of the address's `full` flag (`overSized() { full = true; }`,
  `underSized() { full = false; checkReleasedMemory(); }`). `isFull()` returns `full || pagingManager.isGlobalFull()`
  (1863); `BLOCK` blocks producers on `this.full` (1340–1341), `FAIL`/`DROP` reject or drop on `isFull()` (1461–1494),
  `PAGE` starts paging on `full` (1396). `PagingManagerImpl.java` lines 141–143 wire the global metric to `globalFull`
  the same way.
- The user manual states the behaviour these callbacks implement (`docs/user-manual/paging.adoc`, lines 188 and 190):
  "an address can also be configured to block producers from sending further messages when the address is full, thus
  preventing the memory being exhausted on the server. When memory is freed up on the server, producers will
  automatically unblock and be able to continue sending."
- Before ARTEMIS-3720 (parent `2b5a25a106`), `PagingStoreImpl.isFull()` was
  `maxSize > 0 && getAddressSize() >= maxSize || pagingManager.isGlobalFull()`: the metric replaced a predicate on the
  live size.
- The upstream tests assert the invariant after concurrent updates: `SizeAwareMetricTest.java:223-228`
  (`assertEquals(0, globalMetric.getSize()); … assertFalse(globalMetric.isOver());`), lines 457–464 (exactly as many
  `under` as `over` calls after concurrent decrements); `testMTOverAndUnder` (581–641) runs this very configuration
  with concurrent ±1 and checks that `over` and `under` alternate, but does not check the final flag.

The outcome is not a statistic (B4): `getSize()` is exact (0); what breaks is the over/under state machine and its
notification, the purpose of the class.

**Checker artefacts.** None: `classic` reproduces it with one thread switch; the metric is created in the test's
constructor; the static logger is SLF4J's stateless NOP logger, initialised outside the checker.

**Evidence (no relaxed-memory model).** `classic` FAIL (agent and verifier re-run). Verifier's test
`tests/VerifySizeAwareMetricCallbacksTest.kt` wires the callbacks like `PagingStoreImpl` (`full = true` / `false`,
plus call counters): `classic` FAIL with `state(): [0, true, true, 1, 0]` — size 0, `isOver()` true, `full` true,
one `over()` call, no `under()` call; the sequential orders give `[0, false, false, 1, 1]` and `[0, false, false, 0, 0]`.

**Upstream.** Not found: Apache JIRA `text ~ "SizeAwareMetric"` (7 issues; ARTEMIS-4187 is about `maxSize` vs.
`sizeEnabled`), `overSized`, and symptom searches ("remains blocked", "never unblock", "stays blocked", paging races)
show nothing about this race; GitHub PRs mentioning the class are ARTEMIS-3720/3850/4065/4187. Identical on main and in
2.57.0 (latest release).

**Severity: high** — the `under()` notification is lost: the metric stays over (`isOver()` true, `over()` without
`under()`) with size 0 until another decrease below the lower mark (or `setMax` on a settings change). Not
reproduced, inferred from `PagingStoreImpl`: the address stays `full`; with `BLOCK` (the default policy) and an empty
address there may be no further decrease, so producers could stay blocked indefinitely.

## Runs

Budget: 4 of 10 `hunt-*` calls; no jcstress, no herd (both candidates are interleaving bugs).

| # | Call | Result |
|---|---|---|
| 1 | `HUNT_LOG_DIR=repos/artemis/out/verify-logs bin/hunt-run repos/artemis FindingLongHashMapGetDuringRehashTest classic 120` | FAIL, `put(3, 3): null ‖ get(2): null` (3.8 s) |
| 2 | `HUNT_LOG_DIR=repos/artemis/out/verify-logs bin/hunt-run repos/artemis FindingSizeAwareMetricStuckOverTest classic 120` | FAIL, `add(): 1 ‖ remove(): 0`, then `isOver(): true`, `getSize(): 0` (3.0 s) |
| 3 | `bin/hunt-compile repos/artemis repos/artemis/tests/VerifySizeAwareMetricCallbacksTest.kt` | compiled |
| 4 | `HUNT_LOG_DIR=repos/artemis/out/verify-logs bin/hunt-run repos/artemis VerifySizeAwareMetricCallbacksTest classic 120` | FAIL, `state(): [0, true, true, 1, 0]` (8.6 s) |

Corrections made: `explanations/F1.md` (brief: the Javadoc says "similar methods as a ConcurrentMap", not "works like");
`explanations/F2.md` (new section *What the broker expects* with the callers' code, the user-manual sentence and the
verifier's callback result; brief mentions over/under); `stories/F2.json` (callbacks column, outcome). Both stories
pass `--check-story`.
