# jenkinsci/jenkins — verification (org.jenkins-ci.main:jenkins-core:2.594, JDK 21)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `KeyedDataStorage` keeps two objects for one key after `get` races `getOrCreate` (BUG-SC) | REAL-BUG, BUG-SC, high | Source of `get(key, create, params)` and `Loading`; agent's classic trace; classic re-run FAIL; `FingerprintMap`, `Fingerprint` constructor, every caller of `get`/`getOrCreate`; Javadoc contract; issue #27695 and PR #27696 (diff, comments); master diff |
| F2 `CopyOnWriteList.clear`/`replaceBy` unlocked, a concurrent `add` undoes them (BUG-SC) | REAL-BUG, BUG-SC, high | Source; agent's classic trace; classic re-run FAIL; every `CopyOnWriteList`/`PersistedList` user of `replaceBy`/`clear`; class Javadoc; upstream search, PR #10997; master diff |
| F3 `CopyOnWriteMap.get` sees a new key that `keySet` misses (BUG-SC) | REAL-BUG, BUG-SC, medium | Source of `update` and every reader; agent's classic trace; classic re-run FAIL; new `replaceBy` variant, classic FAIL; Javadoc (`replaceBy` "Atomically replaces"); Jenkins readers (`Jenkins.items`, build index); upstream search; master diff |
| F4 `keySet()` returns `null` under `jmm` (JMM-SPEC-ONLY, JDK code) | SPEC-ONLY (JDK `Collections.UnmodifiableMap`, not Jenkins) | JDK 21 `Collections.java` read; new minimized test: jmm FAIL, sc PASS, classic PASS; both litmus files checked and re-run with `hunt-herd` |
| `AtmostOneTaskExecutorTest` (NO-FINDING) | NO-FINDING (not a candidate) | Fixed test only: jmm PASS, 3 scenarios, 104 executions, exhausted; source of `submit`/`maybeRun` read |

Tool gaps: the agent reported none, and I found none to re-check. The `[WARN] Failed to get object field offset for
field arg$1` in `AtmostOneTaskExecutorTest.jmm.log` concerns the final captured field of the test's own JDK 21 lambda;
the run explored and exhausted every scenario, so it changes no result. No log of this repository contains
`VerifyError` or `Failed to retransform`.

## F1. `KeyedDataStorage` keeps two data objects for one key after a `get()` races with a `getOrCreate()`

**Source** (`sources/hudson/util/KeyedDataStorage.java`). The cache `core` is a `ConcurrentHashMap` from key to a
`SoftReference` or a `Loading` placeholder (line 66). `get(key, createIfNotExist, params)` (129-185):
reads the entry (132); waits on another thread's placeholder and returns its value if non-null or if it only gets
(143-148); otherwise installs its own placeholder `l` with `putIfAbsent` or `replace(key, value, l)` (152-157);
loads, and creates if asked (159-166); publishes the result through `l.set(t)` in `finally` (173); and then updates
the map **unconditionally**: `core.put(key, new SoftReference<>(t))` or `core.remove(key)` (177-180).
The race, confirmed against the agent's classic trace and my re-run:
1. T1 `get`: entry absent (132), `putIfAbsent(key, L1)` (153), `load` → `null` (161), `L1.set(null)` (173).
2. T2 `getOrCreate`: reads L1 (132), `L1.get()` → `null` (145), wants to create, so `replace(key, L1, L2)` succeeds
   (153); `load` → `null`, `create` → object #1, written to "disk" (161-163); `L2.set(#1)` (173);
   `core.put(key, SoftReference(#1))` (178); returns #1.
3. T1 resumes: `core.remove(key)` (180) removes T2's `SoftReference(#1)` (the trace shows `core.remove("md5-2"):
   SoftReference#1`); returns `null`.
4. Later `get`: entry absent, `load` finds the key on disk and returns a new object #2.
The agent's explanation is right. No relaxed access is involved: `ConcurrentHashMap` operations and monitors.

**Contract.** `KeyedDataStorage.java:49-52`: "With such storage, care has to be taken to ensure that there's only one
data object in memory for any given key. That means load and create operation needs to be synchronized. This class
implements this logic". Lines 191-194 (`load`): "This ensures that there's only up to one data object for any key."
`FingerprintMap.java:40-41`: "This implementation makes sure that no two Fingerprint objects lie around for the same
hash code". The test uses the class as documented: `get` and `getOrCreate` of the same key from two threads.

**Test honesty.** `FakeDiskStorage` mirrors `FingerprintMap`: `create` saves before returning (as `new Fingerprint(...)`
does, `FingerprintMap.java:87`, `Fingerprint.java:865`), `load` makes a new object for a key on disk (as
`Fingerprint.load` does). The `SoftReference` could in principle be cleared by GC, but the trace shows the entry
being removed by T1's `core.remove`, not lost to GC.

**Who races in Jenkins.** `FingerprintMap` is the only subclass in jenkins-core (grep). Builds call `getOrCreate`
(`Fingerprinter.java:273`) and then `fp.addFor(build)` (328-329), which saves the object; `get` comes through
`Jenkins.getFingerprint`/`_getFingerprint` (`Jenkins.java:3332-3344`): the `/fingerprint/<md5>` page and the
fingerprint check of `DirectoryBrowserSupport.java:355`, `FingerprintAction.getFingerprints` (`Fingerprinter.java:463`)
and `FingerprintStorage.java:140`. The race needs a `get` of an MD5 that has no record yet while a build records it for
the first time. Then the build holds Fingerprint #1, the cache serves #2 loaded from the file, and each is changed and
saved on its own: a usage recorded through one copy can be overwritten by a save of the other.

**Severity: high.** The reproducer shows `get` returning a second object for a key whose object `getOrCreate` just
returned, and the cache entry of `getOrCreate` lost: a core operation returns a wrong object and a cache update is
lost. Lost fingerprint usage on disk follows only if both copies are later changed and saved, which the reproducer
does not show; I did not rate it critical for that reason.

**Upstream.** Issue #27695 (open, 2026-11-05) reports two other defects: an interrupted waiter starts a concurrent
`load`, and a failed `load` leaves a `null` placeholder in the map. The open, unmerged PR #27696 (only comment: a
review request on 2026-12-03) moves the map update into `finally` and replaces `core.put`/`core.remove` with
`core.replace(key, l, …)`/`core.remove(key, l)`. Its description lists that change as point 3, "Prevent evicting
newer entries … slow or delayed loaders cannot overwrite newer valid entries installed by other threads", which is
the mechanism of F1 in general terms. But neither the issue nor the PR's four tests describes or exercises the
`get`/`getOrCreate` interleaving, so the race is fixed by the PR along the way, not reported. `KeyedDataStorage.java`
on master `b0ade03e0daf` (2026-12-12) is byte-identical to the 2.594 sources.

## F2. `CopyOnWriteList.clear()` and `replaceBy()` do not take the lock, so a concurrent `add()` undoes them

**Source** (`sources/hudson/util/CopyOnWriteList.java`). `core` is volatile (55). `add` (69-73), `addAll` (75-79) and
`remove` (88-93) are `synchronized` and do read, copy, write. `replaceBy(CopyOnWriteList)` (124-126),
`replaceBy(Collection)` (131-133), `replaceBy(E...)` (138-140) and `clear()` (142-144) write `core` without the
monitor. A `clear` between `add`'s read (70) and write (72) is overwritten by the old list plus the new element.
My classic re-run switches exactly there (after `n.add(3)`, before `core = ArrayList#2`) and ends with `[2, 3]`;
the agent's random test shows `add(2) ‖ replaceBy(3)` ending with `[2]`. The explanation is right.

**Contract.** `CopyOnWriteList.java:46-50`: "List-like implementation that has copy-on-write semantics. This class is
suitable where highly concurrent access is needed, yet the write operation is relatively uncommon." `replaceBy`
(lines 122, 129, 136): "Completely replaces this list by the contents of the given list." After `add(2) ‖
replaceBy([3])` both returned, the list does not contain 3 at all. The other writers are `synchronized`, so the class
is meant for concurrent writers; nothing excludes `clear`/`replaceBy`. Supporting evidence of intent: the sibling
`CopyOnWriteMap.replaceBy`, documented "Atomically replaces", was made `synchronized` by PR #10997 (merged
2025-09-02). The contract is class-level, not per method; I still count it, because the outcome contradicts the
documented effect of `replaceBy` and no Javadoc limits `clear`/`replaceBy` to one thread.

**Who races in Jenkins.** `Job.properties` is a plain `CopyOnWriteList` (`Job.java:264`): `doConfigSubmit`
(synchronized on the job, line 1584) runs `properties.clear()` and re-adds the properties (1605-1609), while
`addProperty` (701-705) does not lock the job, so it can resurrect the old properties next to the new ones.
`PersistedList`/`DescribableList` pass `replaceBy` and `clear` through (`PersistedList.java:94-95`, `176-177`):
`Jenkins.clouds` (`CloudSet.doReorder` → `replaceBy`, `CloudSet.java:287`, against `doDoCreate` → `add`, line 270,
which is synchronized only on the `CloudSet`), node properties (`Slave.java:209, 322`), list-view columns and filters
(`ListView.java:136, 141`), job triggers (`AbstractProject.java:1900`). `ExtensionListView`'s subclass throws on
`replaceBy`. (`CloudSet.doReorder` and `PersistedList.replace` are also unlocked read-copy-`replaceBy` sequences, a
client-level race that a `synchronized replaceBy` alone would not close.)

**Severity: high**: an update that returned (a `clear` or a whole `replaceBy`) is lost.

**Upstream.** Not found: GitHub issues and PRs mentioning `CopyOnWriteList` are about XStream deserialization and
type checks (#26917, #26918, #27677). Unchanged on master `b0ade03e0daf`.

## F3. `CopyOnWriteMap` publishes the map and its view in two steps: `get` finds a new key that `keySet()` misses

**Source** (`sources/hudson/util/CopyOnWriteMap.java`). Two volatile fields, `core` (56) and `view` (60, documented
"Read-only view of core", 57-59). Every writer is `synchronized` and ends in `update(m)`: `core = m; view =
createView();` (78-81); `Tree.createView` wraps `core` (270-271). `size`/`isEmpty`/`containsKey`/`containsValue`/`get`
read `core` (94-116); `keySet`/`values`/`entrySet` read `view` (154-172), and so do `Tree`'s navigation methods
(`lowerEntry` … from line 295). Between the two stores a reader gets the new map from `get` and the old one from the
view. My classic re-run reproduces the agent's trace: the switch is inside `createView()` after `core = TreeMap#1`
(line 79), and the reader returns `get(2): 5, keys(): []`.

**BY-DESIGN?** No. `keySet()` is designed to return a read-only view of `core`; it is stale here only because `update`
publishes the pair in two steps, not because a snapshot policy allows it. The outcome is not even sequentially
consistent: `get(2)` and `keys()` are in one thread, `get(2): 5` places the `put` before it, so a later `keys()` must
contain 2. The Javadoc promises no snapshot or weak consistency for the views. And `replaceBy` is documented
(`CopyOnWriteMap.java:84`) as "Atomically replaces the entire map by the copy of the specified map": my new
`FindingCopyOnWriteMapReplaceByTest` (`put(3, 4)`; `replaceBy({2=5}) ‖ get(2), keys()`) fails under classic with
`get(2): 5, keys(): [3]`: the reader sees the new map and the replaced one at once.

**Contract.** `CopyOnWriteMap.java:84` (above) and `47-51`: "Map that has copy-on-write semantics. This class is
suitable where highly concurrent access is needed, yet the write operation is relatively uncommon."

**Where in Jenkins.** `Jenkins.items` is a `CopyOnWriteMap.Tree` (`Jenkins.java:492`): `getItem` reads `core`
(`items.get`, 3054), `getItems` iterates `items.values()` (1805). The build index of every job is one
(`AbstractLazyLoadRunMap.java:97`): `getByNumber` reads `core` through `BuildReferenceMapAdapter.get` (139), while
`newestBuild()` (304-307) goes through the adapter's entry-set iterator, which iterates `core.entrySet()`, i.e. the
view (`BuildReferenceMapAdapter.java:284`).

**Severity: medium**: views and navigation queries return the previous map for the window between two adjacent
volatile stores; nothing is lost.

**Upstream.** Not found (issues and PRs mentioning `CopyOnWriteMap`; JENKINS-35203, open since 2016, asks to replace the
class for performance). The two-store update predates PR #10759 (2025), whose diff shows `core = m; view =
Collections.unmodifiableMap(core);`; PRs #10759 and #10997 put the build index on the class and added the navigation
methods that read `view`. Unchanged on master `b0ade03e0daf`.

## F4. `keySet()` of a `CopyOnWriteMap` returns `null` under `jmm` — JDK code, SPEC-ONLY

**Source.** `CopyOnWriteMap.keySet()` returns `view.keySet()` (155). For `Tree` the view is JDK 21's
`Collections.UnmodifiableNavigableMap`, whose inherited `UnmodifiableMap.keySet()` is (openjdk/jdk21u
`Collections.java:1676-1680`, the line numbers in the logs):
`if (keySet==null) keySet = unmodifiableSet(m.keySet()); return keySet;` — the racy single-check lazy initialisation
of an immutable wrapper, reading the plain field twice instead of once into a local. In my `jmm` run T1 builds the set
and stores it (1678); T2 reads it at 1677 (`rf` T1's store) and then reads `null` at 1679 (`rf` the allocation), and
`toString()` throws `NullPointerException`. This is per-location read-read coherence going backwards (CoRR).

**Evidence.** Verifier's minimized `FindingCopyOnWriteMapKeySetNullTest` (`keys() ‖ keys()` on a fresh map):
`jmm` FAIL, `sc` PASS (15 executions, exhausted), `classic` PASS (10000 invocations). herd: `herd/UnmodifiableMapKeySetCorr.java.litmus`
(plain `set` against two plain `get`s) JAM21 **Sometimes**; `herd/UnmodifiableMapKeySetCorr.litmus` (AArch64: `STR`
against `LDR; LDR`; no allocation barrier is relevant to a single-location coherence test) **Never**. Both re-run by me
with `bin/hunt-herd`. x86-TSO keeps per-location coherence as well, and HotSpot may merge the two loads but never
returns an older value for the second one. Addendum B1.2 classifies exactly this shape as `SPEC-ONLY`.

**Attribution.** JDK code (`java.util.Collections`), not Jenkins; the same idiom is in `UnmodifiableMap.entrySet()`
and `values()`. Not a bug in practice.

## Runs made by the verifier

7 of 10 `hunt-*` calls, all with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`, logs in `out/verify-logs/`:

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/jenkins` (adds the two verifier tests below) | 9 files compiled |
| 2 | `hunt-run FindingKeyedDataStorageDuplicateTest classic 120` | FAIL, 13.5 s: `get(2): null ‖ getOrCreate(2): 1; get(2): 2` |
| 3 | `hunt-run FindingCopyOnWriteListClearTest classic 120` | FAIL, 9.0 s: `add(2); add(3) ‖ clear(); snapshot(): [2, 3]` |
| 4 | `hunt-run FindingCopyOnWriteMapViewTest classic 120` | FAIL, 10.6 s: `put(2, 5) ‖ get(2): 5, keys(): []` |
| 5 | `hunt-run FindingCopyOnWriteMapReplaceByTest classic 120` (new) | FAIL, 6.0 s: `put(3, 4); replaceBy({2=5}) ‖ get(2): 5, keys(): [3]` |
| 6 | `hunt-run-class FindingCopyOnWriteMapKeySetNullTest 120` (new) | jmm FAIL 12.2 s (`keys(): [] ‖ keys(): NullPointerException`); sc PASS 19.3 s |
| 7 | `hunt-run FindingCopyOnWriteMapKeySetNullTest classic 120` | PASS, 43.5 s |

`hunt-herd` (free): both F4 litmus files. No `hunt-jcstress` run: no candidate is a store-buffering one.
Explanations corrected: `explanations/F2.md` (the `Job.properties` caller pair and the 2025 `CopyOnWriteMap.replaceBy`
fix replace an imprecise line range), `explanations/F3.md` (the `replaceBy` contract and the verifier's test).
`explanations/F1.md` and the three stories were checked line by line against `sources/` and the logs and left as they
are; `--check-story` reports 0 problems for each. One slip: I ran `java -version` of the JDK 21 install directly once
(no test code) to find its update release.
