# xodus — verification of the second run

Library: `org.jetbrains.xodus:xodus-utils:2.0.1` (newest release on Maven Central; master has the same code in every
line quoted here), JDK 17. Verifier runs: 4 of the 10 `hunt-*` calls, no jcstress, `hunt-herd` 3 times (free).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `PersistentBitTreeLongSet` snapshot has the key but size 0 (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source lines and access modes; classic re-run FAIL; contract found in the maintainers' XD-259 and its regression test; does not depend on G1; upstream; explanation corrected, story checked |
| F2 `PersistentHashMap` concurrent `writeFinally` loses an update (BUG-SC) | **BY-DESIGN** | source; classic re-run FAIL (a real interleaving, hashes 2/3 consistent, so not G1); contract search: nothing documents concurrent writers, and every in-repo caller serialises writers or commits private clones |
| F3 `ConcurrentObjectCache.getObject` sees a default `value` (JMM-SPEC-ONLY) | **SPEC-ONLY** | jmm graph; herd re-run (JAM21 Sometimes, Arm Never); HotSpot constructor barriers checked in jdk17u; no contract anyway |
| G1 (tool gap) `hashCode()` of 1 becomes 0 | **LINCHECK-FALSE-POSITIVE** (tool), confirmed | Lincheck sources; new `tests/ToolGapHashCodeOneTest.kt` fails under jmm, sc and classic with no library code |

## F1. A `PersistentBitTreeLongSet` snapshot contains a key but reports size 0

**Source** (`sources/jetbrains/exodus/core/dataStructures/persistent/`), confirmed as the agent wrote it:
- `PersistentBitTreeLongSet.kt:224`: `internal class Root internal constructor(internal val map: Persistent23Tree<Entry>, internal var size: Int)`.
  `size` is a plain, mutable field. The tree root is `private volatile ... root` in `Persistent23Tree.java:29`.
- `PersistentBitTreeLongSet.kt:189-195`: `endWrite()` calls `mutableSet.endWrite()` (line 190), which ends in
  `Persistent23Tree.endWrite` (`Persistent23Tree.java:52` check, `:55` volatile store of the root). Only after that, line 194
  stores `baseSet.root.size = size` (plain), under `// TODO: consistent size update` (line 193).
- `PersistentBitTreeLongSet.kt:45`: `beginRead()` = `ImmutableSet(root.map.beginRead(), root.size, ...)`. Kotlin evaluates
  the arguments left to right, so it loads the root (volatile) and then the size (plain).
  `size()` and `isEmpty()` of the snapshot return that copy (lines 91-97). `contains` walks the tree (lines 66-69).
- So a reader between the stores at `Persistent23Tree.java:55` and `PersistentBitTreeLongSet.kt:194` gets the new tree
  and the old count. This is a plain interleaving. `PersistentBitTreeLongMap.java:45, 290-297` has the same code.

**Evidence.** `FindingBitTreeSnapshotSizeTest` (one writer in `nonParallelGroup = "writer"`, one reader, empty set):
`add(1): true || snapshot(): size=0 keys=[1]`. The classic trace runs `mutableSet.endWrite(): true` and
`Root#1.setSize(1)`, switches before `size = 1`, and runs the whole `snapshot()` in the gap. My re-run:
`HUNT_RESULT ... method=classic status=FAIL millis=4581` (`out/verify-logs/FindingBitTreeSnapshotSizeTest.classic.log`).
The agent's sc and jmm logs fail the same way. The test calls no `hashCode()`: the bit tree orders blocks with
`compareTo`, and the classic log has no `hashCode` line. So it does not depend on G1.
The random test `PersistentBitTreeLongSetTest` found the same thing with key 3.

**Contract.** The persistent classes and `PersistentLongSet` have no Javadoc. The maintainers' tracker states the
property:
- XD-259, "Persistent23Tree endWrite is not atomic after XD-254 fix" (Type Bug, Priority **Show-stopper**, fixed
  2013-03-13, https://youtrack.jetbrains.com/issue/XD-259). It quotes the code of that time,
  `if (root != tree.getStartingRoot()) return false; root = tree.getRoot(); size = tree.size; return true;`, and says:
  "Which doesn't preserve atomicity (two independant wirtes, can get inconsistent state)." Comment: "Persistent23TreeTest.testSizeAtomicity
  added proving it's not a theoretical issue."
- That test is on master: `utils/src/test/java/jetbrains/exodus/core/dataStructures/persistent/Persistent23TreeTest.java:486-536`
  (`// for XD-259`). It runs one writer thread and one reader thread and asserts
  `Assert.assertEquals("at reader iteration " + i, size, tree.size())` (line 522).
  `PersistentHashSetTest.java:196-232` asserts the same for the hash set.
- The other implementation of `PersistentLongSet`, `PersistentLong23TreeSet`, takes `size()` from the immutable root
  node (`PersistentLong23TreeSet.java:117-118` → `AbstractPersistent23Tree.java:43`). `PersistentBitTreeLongSet`
  (2017) puts the size back outside the root, and its own TODO says so.
The test keeps the protocol that the in-repo code and XD-259 imply: one writer, concurrent snapshot readers.

**Checker artefacts.** None. It is a classic failure, with no relayed visibility, no JDK internals and no fences.
The objects are created inside the scenario; the static state was warmed up before the run.

**Upstream.** Not reported. GitHub issues are disabled. YouTrack XD has no issue for `PersistentBitTreeLongSet` or
`PersistentBitTreeLongMap`. The PR search for `PersistentBitTree` finds 0 results. The code is unchanged on master
(lines 45 and 189-195 are identical). The only in-repo user, `UpdatableEntityIdSortedSetCachedInstanceIterable`,
writes private clones only, so Xodus itself does not hit it. `BlockSet` uses the map variant on clones as well.

**Severity: medium.** The snapshot's `size()` and `isEmpty()` are wrong (0 and `true` for a snapshot that holds a
key). That snapshot never corrects itself. `contains` and iteration are right, and so are later snapshots.

**Write-up.** `explanations/F1.md` corrected: the brief is now six sentences, and the contract section ("Why this is
a bug") is rewritten around XD-259 and its test. All line numbers checked against `sources/`.
`stories/F1.json`: values match the log, and `--check-story` reports 6 steps and 0 problems.

## F2. Two concurrent `writeFinally` writers of a `PersistentHashMap` both succeed

**Source**, confirmed: `PersistentHashSet.java:50-56`:

```java
boolean endWrite(MutablePersistentHashSet<K> tree) {
    if (root != tree.getStartingRoot()) {   // line 51, volatile read
        return false;
    }
    root = tree.getRoot();                  // line 54, volatile write
    return true;
}
```

It is a check and then a separate write, not a CAS. `writeFinally` (`PersistentEx.kt:82-91`) loops `beginWrite(); block(); endWrite()` until `true`.
`Persistent23Tree.java:51-57` is the same code. `PersistentLinkedHashMap.java:78-86` is also a check-then-act, with
"TODO: this is a relaxed condition".

**Evidence.** `FindingHashMapWritersTest`: `put(2,2) || put(3,3)`, then `get(2): null`, `get(3): 3`. In the classic
trace, thread 2 reads `root ➜ RootTableNode#1` equal to its starting root and switches before
`root = RootTableNode#2`. Thread 1 runs its whole `put(2, 2)`, and then thread 2 overwrites it. My re-run:
`HUNT_RESULT ... method=classic status=FAIL millis=3266` (`out/verify-logs/FindingHashMapWritersTest.classic.log`).
Not G1: the log shows `insert(Entry#2, 2, 0, …)`/`getKey(Entry#3, 2, 0)` and `insert(Entry#1, 3, 0, …)`/`getKey(Entry#4, 3, 0)`.
Insert and lookup use the same hash. The random test's failure (`put(2,3); remove(2): 3 || remove(2): 3`) uses key 2 only.
So the behaviour is real.

**Contract: are concurrent writers expected to retry, or does the caller serialise them?**
- The documentation says neither. The only text is "Try to merge changes into the base tree. @return true if merging
  succeeded" (`PersistentHashSet.java:114-118`, `Persistent23Tree.java:133-137`). No class Javadoc, no README or wiki
  page (wiki pages: Backup, Benchmarks, Database-Encryption, Entity-Stores, Environments, …) mentions the persistent
  structures.
- What the API suggests: `writeFinally` retries until `endWrite()` succeeds. In one thread a fresh
  `beginWrite()`…`endWrite()` can only fail if `block` itself commits to the same structure, and then the loop never
  ends. So the loop only makes sense for concurrent writers. But `writeFinally` has **no caller** in the repository
  (GitHub code search for `writeFinally`: only `PersistentEx.kt`). It was added in 2017 (d905ba22ed, "Kotlin extensions
  for persistent data structures") without one. The upstream `competingWritesTest`
  (`PersistentHashSetTest.java:80-110`) is single-threaded. It checks that a *stale* mutable tree is rejected, which is
  useful under serialised commits too.
- What the code base does (master, GitHub code search for `endWrite`):
  - `CaffeinePersistentCache.kt` shares one `PersistentHashMap` among threads (eviction listener, `addToIndex`) and runs
    every update inside `indexLock.withLock { … }`. Its `update` helper ignores `endWrite`'s result
    (lines 87, 219-246).
  - `BlockSet.Mutable.endWrite` throws `IllegalStateException("File set can't be updated")` when `endWrite` returns
    `false`. To it, `false` is an error, not a cue to retry.
  - `PersistentObjectCache.tryKey` (`PersistentObjectCache.java:93-125`) treats `false` as `logMapIsInconsistent()` and
    publishes private clones with its own `AtomicReference.compareAndSet`.
  - `ConcurrentStablePriorityQueue` says "no need to check endWrite() results since they commit cloned trees" and
    commits with its own CAS. `TransactionSet` uses clones and a CAS as well.
- History: `endWrite` has been this check-then-act since the first public commit (8741611b64, 2014), when `root` was
  not even volatile. It became volatile in 2016 (431daf110b, XD-501), for readers. XD-259 (2013) quotes this exact
  check-then-act code and objects only to the separate `size` store, not to racing writers.

Every user that has concurrent writers serialises them or commits clones under its own CAS. The one helper that would
need atomic commits is unused, and the documentation promises nothing. So the test runs writers concurrently in a way
the library never promised. **BY-DESIGN.** It is a borderline call. If the maintainers say `writeFinally` is meant for
concurrent writers, it becomes BUG-SC, critical (a committed update is silently lost). That would be a one-line fix: a
CAS on the root through an `AtomicReferenceFieldUpdater`.

**Upstream.** Not found. GitHub issues are disabled. The PR search for `endWrite` finds only the unrelated #317, and
YouTrack XD has nothing on concurrent writers. The code is unchanged on master.
`explanations/F2.md` and `stories/F2.json` are right about the facts, but they treat `endWrite` as a promised CAS.
I did not edit them.

## F3. `ConcurrentObjectCache.getObject` returns null for a cached key

**Source**, confirmed: `cacheObject` stores `new CacheEntry<>(key, x)` with a plain array store
(`ConcurrentObjectCache.java:73`, `:78`). `getObject` loads the slot plainly (line 122), checks `entry.key` (final,
line 143) and returns `entry.value` (non-final, line 145; returned at line 124). In the jmm graph of
`FindingObjectCacheDefaultValueTest`, T0:56 reads the slot = `CacheEntry#7` (rf T1:31). T0:58 reads its key `2`
(rf T1:28, final). T0:60 reads `value = null` with rf T1:27, the `Alloc` of `CacheEntry#7`. The `sc` run passes. This is
unsafe publication of a non-final field.

**Model check** (my re-runs of `bin/hunt-herd`):
- `herd/ObjectCacheEntryPublish.java.litmus`, JAM21: Sometimes.
- `herd/ObjectCacheEntryPublish.litmus`, Arm: Never. It has `STR val; DMB ISHST; STR slot` against a dependent load.
- `herd/ObjectCacheEntryPublish-nobarrier.litmus`: Sometimes.

The barrier is real. `CacheEntry`'s constructor writes a final field, and jdk17u emits a StoreStore barrier at its exit
in every tier: `templateTable_aarch64.cpp:2202-2206` (`membar(StoreStore)` at every `_return`),
`c1_GraphBuilder.cpp:1485-1492` (`need_mem_bar` when `wrote_final()`) and `parse1.cpp:1000-1004` (`MemBarRelease`
when `wrote_final()`). x86-TSO keeps stores in order. The litmus files match the source and `herd/README.md`.
**SPEC-ONLY.**

**Contract.** None. There is no Javadoc, a cache may always miss, and line 74 says the cache is lossy under
concurrency. So it would be BY-DESIGN even on hardware that showed it.

## G1. Lincheck defect: a `hashCode()` of 1 becomes 0 for objects created during the run

Confirmed from `./lincheck-src` (64b0c39d) and with a library-free reproducer.

**Root cause.** Two determinism hacks interfere.
1. Lincheck overwrites the identity hash of every new object with 1.
   `BaseObjectTracker` has `shouldOverwriteNewObjectsIdentityHashCode: Boolean = true`
   (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt:442-443`). Both checkers use it:
   `LocalObjectManager : BaseObjectTracker()` for classic (`modelchecking/ModelCheckingStrategy.kt:457`) and
   `EventStructureObjectTracker : BaseObjectTracker()` for sc/jmm (`eventstructure/EventStructureObjectTracker.kt:32-35`).
   After every constructor of analysed code, `ManagedStrategy.afterObjectConstructor` (`ManagedStrategy.kt:1513-1518`)
   calls `registerNewObject` (`ObjectTracker.kt:510-515`). That calls `overwriteIdentityHashCode`
   (lines 630-634), which writes `DETERMINISTIC_IDENTITY_HASHCODE = 1` (line 672) into the object header with
   `Unsafe.putInt`. Only tracked objects are affected: boxed primitives, `String`, `BigInteger` and `BigDecimal` are
   "immutable" and not tracked (`ObjectTracker.kt:540-543`, `common/src/main/org/jetbrains/lincheck/util/Types.kt:22-29`).
2. Lincheck guesses whether a `hashCode()` is identity-based by comparing values.
   `ConstantHashCodeTransformer` (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/ConstantHashCodeTransformer.kt:42-47`)
   sends every `hashCode()I` call in analysed code to `Injections.hashCodeDeterministic`
   (`bootstrap/src/sun/nio/ch/lincheck/Injections.java:1056-1068`). That method guesses: "if
   `obj.hashCode() == System.identityHashCode(obj)`, the class does not override `hashCode`", and in that case it
   returns `identityHashCodeDeterministic(obj)`. That is a stub that returns 0 for every non-null object (lines 1074-1078).
   The comment at line 1058 calls it "a dirty hack … works fine in practice". That holds while identity hashes are
   random 31-bit numbers. After step 1, every new object has identity hash 1. So every new tracked object whose own
   `hashCode()` returns 1 is misclassified, and it gets 0.

**Effect.** Two equal objects get different hashes in analysed code: one created during the run (`Entry(1)` → 0), the
other not created during the run or untracked (`Integer(1)` → 1). A hash structure then stores and looks up the same
key in different buckets. In `FindingHashMapLostUpdateTest.classic.log` the run is *sequential*:
`actualRoot.insert(Entry#2, 0, 0, …)` for key 1, and later `root.getKey(Entry#3, 1, 0): null`. So `get(1)` returns
`null` after `put(1, 1)`. The sequential specification runs without instrumentation and returns 1, so all three
checkers report "Invalid execution results". The same holds for any value computed from such a hash code. By the same
rule (not run): an empty `ArrayList` (`List.hashCode()` = 1) or a set `{1}` created in the test would hash to 0.

**Minimal reproducer.** `tests/ToolGapHashCodeOneTest.kt`, with no library code:

```kotlin
data class Key(val v: Int)   // hashCode() == v
@Operation fun hash(v: Int): Int = Key(v).hashCode()
// custom scenario: parallel { thread { hash(1) }; thread { hash(2) } }
```

Expected `hash(1): 1`, `hash(2): 2`. Observed under all three checkers: `hash(1): 0`, `hash(2): 2`
(`out/verify-logs/ToolGapHashCodeOneTest.{jmm,sc,classic}.log`).

**Fix suggestion** (not applied). Let `identityHashCodeDeterministic` return the overwritten header value for tracked
new objects instead of the 0 stub; then a misclassified 1 stays 1. Or detect an identity-based `hashCode()` by checking
whether the class overrides `Object.hashCode`. The defect is not in `LINCHECK-OPEN-DEFECTS.md`.

**Impact on this repository.** `FindingHashMapLostUpdateTest` is entirely this artefact, as the agent found. F1 and F2
do not depend on it. `ConcurrentObjectCacheTest` hashes cached `Integer`s, which are not tracked, so it is not
affected. `PersistentObjectCacheTest` was re-run by the agent with keys 2..4.

## Runs made by the verifier

| # | Command (from `.`) | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/xodus` (adds `ToolGapHashCodeOneTest.kt`) | compiled 11 files |
| 2 | `HUNT_LOG_DIR=repos/xodus/out/verify-logs bin/hunt-run repos/xodus FindingBitTreeSnapshotSizeTest classic 120` | FAIL, 4581 ms |
| 3 | `HUNT_LOG_DIR=repos/xodus/out/verify-logs bin/hunt-run repos/xodus FindingHashMapWritersTest classic 120` | FAIL, 3266 ms |
| 4 | `HUNT_LOG_DIR=repos/xodus/out/verify-logs bin/hunt-run-class repos/xodus ToolGapHashCodeOneTest 90` | jmm FAIL 2887 ms, sc FAIL 3597 ms, classic FAIL 3980 ms |
| – | `bin/hunt-herd` on the three `herd/ObjectCacheEntryPublish*` files | Sometimes / Never / Sometimes |

Upstream reads were GET only: raw.githubusercontent.com, `gh api -X GET` (code, commit and PR search) and the YouTrack
REST API (XD-254, XD-259, XD-270, XD-326, XD-501).
