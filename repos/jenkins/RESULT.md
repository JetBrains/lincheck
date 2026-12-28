# jenkinsci/jenkins — org.jenkins-ci.main:jenkins-core:2.594

JDK 21: the class files of jenkins-core 2.594 are version 65 (Java 21), so every script call ran with
`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`.
2.594 is the newest release on `https://repo.jenkins-ci.org/public/` (`<release>` of its `maven-metadata.xml`,
last updated 2026-12-09), fetched with its dependencies (`fetch-commands.txt`). Its tag `jenkins-2.594` is commit
`348ba99fc0820e84d093a5433da053b5951c2b51`. The four tested files are byte-identical in the 2.594 sources jar, at the
pinned commit `764d9c7561be6ccca17eb650cf465b0b2fa356ee` and on today's `master` (`b0ade03e0daf`), checked with
`raw.githubusercontent.com`; `AbstractLazyLoadRunMap`, `FingerprintMap` and `RingBufferLogHandler` are identical at the
pinned commit too. So every finding below is present on the default branch.
11 of the 18 `hunt-*` calls used (1 fetch, 2 compiles, 8 `hunt-run-class`); `hunt-herd` twice.

## Scope
Survey: the grep of `GUIDE-RUN3.md` §2 over the 1370 `.java` files of the jenkins-core sources jar. Top files:
`Jenkins` (75 hits), `UpdateCenter` (36), `Job` (29), `AbstractProject` (24), `Actionable` (23), `Queue` (21),
`Fingerprint` (20), `CopyOnWriteMap` (19), `Computer` (19), `Run` (18), `CopyOnWriteList` (16), `AtomicFileWriter` (15),
`RecentRuns` (14), `ProcessTree` (14), `ExtensionList` (14), then `ApiTokenStore`, `ListView`, `ClassFilterImpl`,
`AbstractLazyLoadRunMap`, `KeyedDataStorage`, `User`, `WorkspaceList`, `NodeProvisioner`, `AtmostOneTaskExecutor`,
`SequentialExecutionQueue`, `ConsistentHash` with 9–11. The relaxed-access grep of `GUIDE.md` §3a finds nothing
(its only hits are `getPlainText` of `Secret`): Jenkins core has no `lazySet`, `VarHandle`, `Unsafe` or field
updaters. Its own coordination is `synchronized`, `ReentrantLock`, `volatile` fields and JDK concurrent collections,
and every double-checked lazy initialisation found (`Actionable.getActions`, `ExtensionList.ensureLoaded`,
`HudsonPrivateSecurityRealm.secureRandom`, `ClassicPluginStrategy.getTransitiveDependencies`) reads a volatile field.
So the relaxed memory model has little to find here, and the structures were chosen for their own lock and
copy-on-write logic:

- `hudson.util.KeyedDataStorage` — the single-flight loading cache behind `FingerprintMap`: a `ConcurrentHashMap` of
  `SoftReference`s and `Loading` placeholders (`synchronized` + `wait`/`notifyAll`). Its Javadoc promises one data
  object per key. Tested through a subclass whose "disk" is a map (F1).
- `hudson.util.CopyOnWriteList` (hinted) — the copy-on-write list under `PersistedList`, `DescribableList` and
  `Jenkins.clouds`: a volatile list, `synchronized` writers, but `clear`/`replaceBy` without the lock (F2).
- `hudson.util.CopyOnWriteMap.Tree` (hinted) — the copy-on-write map of `Jenkins.items` and of the build index of
  `AbstractLazyLoadRunMap`: two volatile fields (`core`, `view`) published one after the other (F3; F4 is in JDK code).
- `jenkins.util.AtmostOneTaskExecutor` (hinted) — coalesces submissions into batches with two `CompletableFuture`s
  under one monitor. Tested with a manual base executor whose tasks run when a test thread asks.

`AbstractLazyLoadRunMap` (hinted) was not tested directly: storing a build calls `BuildReference.set` →
`ExtensionList.lookup(HolderFactory.class)` (`BuildReference.java:159-172`), which initialises the `Jenkins` class,
and loaded builds are held by `SoftReference`s. Its index is a `CopyOnWriteMap.Tree` and its own writers are
`synchronized`; how F3 reaches it is in F3. `hudson.model.Queue` (hinted) needs a running Jenkins. `OneShotEvent` and
`RingBufferLogHandler` (hinted) keep all their state under one monitor (inventory, and Notes for the latter).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| hudson.util.KeyedDataStorage | cache | `ConcurrentHashMap` of `SoftReference` or `Loading` placeholder; `putIfAbsent`/`replace` to claim a key; `Loading`: `synchronized` + `wait`/`notifyAll` | tests/KeyedDataStorageTest.kt, tests/FindingKeyedDataStorageDuplicateTest.kt (F1) |
| hudson.model.FingerprintMap | cache | subclass of KeyedDataStorage; `create` saves the new `Fingerprint`, `load` reads the fingerprint storage | no: its logic is KeyedDataStorage's (F1); load/create need Jenkins' FingerprintStorage |
| hudson.util.CopyOnWriteList | listeners, other (list) | volatile `List` field; `synchronized` copy-and-swap in add/addAll/remove; unlocked `clear`/`replaceBy` | tests/CopyOnWriteListTest.kt, tests/FindingCopyOnWriteListClearTest.kt (F2) |
| hudson.util.PersistedList, hudson.util.DescribableList (Jenkins.CloudList, …) | other (list) | delegate to CopyOnWriteList, then save the owner; `PersistedList.replace` is an unlocked read-copy-`replaceBy` | no: inherit F2; need `Saveable`/`Describable` owners |
| hudson.util.CopyOnWriteMap (Hash, Tree) | map | volatile `core` + volatile read-only `view`, written one after the other by `synchronized` writers | tests/CopyOnWriteMapTest.kt, tests/FindingCopyOnWriteMapViewTest.kt (F3, F4) |
| jenkins.model.lazy.AbstractLazyLoadRunMap (+ BuildReference, BuildReferenceMapAdapter) | map, lazy init | `CopyOnWriteMap.Tree` index; volatile `BuildReference.holder`; double-checked load under `synchronized (this)` | no: storing a build initialises the `Jenkins` class (`ExtensionList.lookup`) and uses soft references; its index is F3's map |
| jenkins.util.AtmostOneTaskExecutor | scheduler | `synchronized` `pending`/`inprogress` `CompletableFuture`s; next batch scheduled in a `finally` block | tests/AtmostOneTaskExecutorTest.kt |
| hudson.util.SequentialExecutionQueue | scheduler | `synchronized` `HashMap` of entries with a `queued` flag; resubmits in `finally` | no: the coalescing pattern of AtmostOneTaskExecutor, all state under one monitor (budget) |
| hudson.util.OneShotEvent | lock (latch) | `synchronized` + `wait`/`notifyAll` on a boolean | no: one monitor, nothing to race; `block(long)` is a timed wait (`GUIDE-RUN3.md` §6) |
| hudson.util.RingBufferLogHandler | buffer | `synchronized` ring array; the list view's `get`/`size` each `synchronized` | no: every access under one monitor; see Notes for the view after `clear()` |
| hudson.model.queue.Latch | lock (latch) | `synchronized` + `wait`/`notifyAll`, abort cause | no: package-private, one monitor |
| hudson.model.queue.FutureImpl | future | remoting's `AsyncFutureImpl` + `synchronized` executor set | no: `cancel` needs `Jenkins.get().getQueue()` |
| hudson.model.Queue | queue, scheduler | `ReentrantLock` + `Condition`, volatile `Snapshot`, `ConcurrentHashMap` | no: needs a running Jenkins (nodes, executors, persistence) |
| hudson.model.ResourceController | lock | `synchronized` + `wait`/`notifyAll` over a union of `ResourceList`s | no: one monitor; budget |
| hudson.slaves.WorkspaceList | lock | `synchronized` + `notifyAll`, `AtomicBoolean` lease release | no: works on remoting `FilePath`s; budget |
| hudson.slaves.NodeProvisioner | scheduler | `ReentrantLock`, `AtomicReference`, volatile fields | no: needs Jenkins, labels and clouds |
| hudson.model.Executor | state machine | `ReentrantReadWriteLock`; is a `Thread` | no: needs a `Computer` |
| hudson.model.Computer | state machine | `synchronized`, `wait`, volatile fields, `CopyOnWriteArrayList` | no: needs Jenkins nodes and channels |
| jenkins.model.queue.ItemDeletion | registry | `ReentrantReadWriteLock` over a `HashSet` | no: extension singleton (needs Jenkins); short locked sections |
| hudson.ExtensionList | registry, lazy init | volatile list, double-checked load under a global load lock | no: needs Jenkins and plugin loading; correct volatile DCL |
| hudson.model.Actionable | lazy init | volatile `CopyOnWriteArrayList`, double-checked under `synchronized (this)` | no: correct volatile DCL |
| hudson.util.ConsistentHash | map | immutable table rebuilt under `synchronized`, published through a volatile field | no: copy-on-write of an immutable object under one monitor |
| jenkins.model.dashboard.RecentRuns | cache | `ConcurrentSkipListMap` + `ConcurrentSkipListSet` changed together under a lock, read without it; `AtomicBoolean`; own seeder thread | no: needs `Job`/`Run` objects of a running Jenkins, starts a thread; over budget |
| jenkins.util.Timer | lazy init | static `synchronized` getter of a static executor | no: static singleton |
| jenkins.security.apitoken.ApiTokenStore | registry | `synchronized` methods | no: one monitor |
| hudson.model.User (AllUsers) | registry | static `ConcurrentHashMap` + `synchronized`, volatile fields | no: static state, needs Jenkins |
| hudson.util.CachingClassLoader, jenkins.util.ResourceBundleUtil, hudson.model.UserIdMapper | cache | `ConcurrentHashMap` | no: delegate to a JDK concurrent map |

## Results
Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations, 1 before, 1 after. Finding tests: one
custom scenario, up to 10 000 invocations. `AtmostOneTaskExecutorTest`: three custom scenarios with a `check()` post
part, up to 3000 invocations. Checker timeout 120 s; each row is one `hunt-run-class` call (`jmm`, then `sc` if `jmm`
did not pass, then `classic` if `sc` did not pass).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| KeyedDataStorageTest | hudson.util.KeyedDataStorage | get, getOrCreate (keys 2, 3) | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| FindingKeyedDataStorageDuplicateTest | hudson.util.KeyedDataStorage | get(2) ‖ getOrCreate(2); get(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| CopyOnWriteListTest | hudson.util.CopyOnWriteList | add, remove, clear, replaceBy, snapshot | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingCopyOnWriteListClearTest | hudson.util.CopyOnWriteList | add(2); add(3) ‖ clear(); snapshot() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| CopyOnWriteMapTest | hudson.util.CopyOnWriteMap.Tree | put, remove, get, keys (keySet) | not run | PASS | FAIL | JMM-SPEC-ONLY (F4) |
| FindingCopyOnWriteMapViewTest | hudson.util.CopyOnWriteMap.Tree | put(2, 5) ‖ get(2), keys() | FAIL | FAIL | FAIL | BUG-SC (F3) |
| AtmostOneTaskExecutorTest | jenkins.util.AtmostOneTaskExecutor | submit, runOne; check (post) | not run | not run | PASS | NO-FINDING |

- `KeyedDataStorageTest`: `sc` and `jmm` found an invalid execution (scenario 6 of 8 under `jmm`) and timed out while
  minimizing it (`out/logs/KeyedDataStorageTest.{sc,jmm}.log`); `classic` minimized it to
  `getOrCreate(2): 1 ‖ get(2): null; get(2): 2`, F1 with the threads swapped.
- `CopyOnWriteListTest`: all three report `add(2) ‖ replaceBy(3); snapshot(): [2]`, the `replaceBy` form of F2.
- `CopyOnWriteMapTest`: `sc` passed (8 scenarios, 85 executions, all exhausted); none of its random scenarios has a
  reader that calls `get` and then `keys` while a put of a new key runs, which `FindingCopyOnWriteMapViewTest` adds.
- `AtmostOneTaskExecutorTest` (`jmm`): 3 scenarios, 104 executions, exploration exhausted in all 3. The first version
  was a WRONG-TEST (Notes).

## Findings

### F1. `KeyedDataStorage` keeps two data objects for one key after a `get` races with a `getOrCreate` — BUG-SC
- Test: `tests/FindingKeyedDataStorageDuplicateTest.kt`; logs: `out/logs/FindingKeyedDataStorageDuplicateTest.{classic,sc,jmm}.log`.
  The random test found it first (`out/logs/KeyedDataStorageTest.classic.log`). Plain-language write-up:
  `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers), on an empty storage whose key is not on disk:

  | Thread 1 | Thread 2 |
  |---|---|
  | get(2): null | getOrCreate(2): 1 |
  | *after:* get(2): 2 | |

  The numbers are object ids: the storage under test makes a new object on every `load` and `create`. `getOrCreate`
  returned object 1, so a later `get` must return object 1; it returns a second object 2.
- Explanation: `get(key, createIfNotExist, …)` (`KeyedDataStorage.java:129-185`). Thread 1 finds nothing (line 132),
  installs its placeholder `l` (line 153), `load` returns `null`, and it publishes `null` through the placeholder
  (`l.set(t)`, line 173). Thread 2's `getOrCreate` finds that placeholder, reads `null` (line 145), replaces it with
  its own (`core.replace(key, value, l)`, line 153), creates the object and caches it (`core.put(key, new
  SoftReference<>(t))`, line 178). Thread 1 then runs `core.remove(key)` (line 180), which removes whatever the key
  maps to, here Thread 2's cached object. The next `get` finds no entry and calls `load` again, which now finds the
  key on disk. The classic trace switches inside Thread 1's `core.remove` (it returns `SoftReference#1`, Thread 2's
  entry). An ordinary interleaving: a `ConcurrentHashMap` and monitors, no relaxed access involved.
- Contract: `KeyedDataStorage.java:49-52`: "With such storage, care has to be taken to ensure that there's only one
  data object in memory for any given key. That means load and create operation needs to be synchronized. This class
  implements this logic"; `load` Javadoc, lines 191-194: "KeyedDataStorage class serializes the requests so that no two
  threads call the load(String) method with the same parameter concurrently. This ensures that there's only up to one
  data object for any key." `FingerprintMap.java:40-41`: "This implementation makes sure that no two Fingerprint
  objects lie around for the same hash code". In Jenkins the second object is a real copy:
  `FingerprintMap.create` builds a `new Fingerprint(...)` (line 87), whose constructor saves it at once
  (`Fingerprint.java:865`), so the next `load` reads it back as a second `Fingerprint`. Builds call `getOrCreate`
  (`Fingerprinter.java:273`); `get` comes through `Jenkins._getFingerprint` (`Jenkins.java:3342-3343`), e.g.
  `Fingerprinter.java:463` and `FingerprintStorage.java:140`.
- Hardware: not needed; an interleaving.
- Upstream: related, not this interleaving. Issue #27695 and the open, unmerged PR #27696 (2026-11-05, by
  Rauneet-coder) report two other defects of the class (an interrupted waiter starts a second `load`; a failed `load`
  leaves a `null` placeholder for ever). PR #27696 also replaces the unconditional `core.put`/`core.remove` with
  `core.replace(key, l, …)`/`core.remove(key, l)` "ensuring slow or delayed loaders cannot overwrite newer valid
  entries", which would close this race too. Not on `master` (`b0ade03e0daf`, file unchanged).
- Confidence: high. The contract is explicit and the race needs no misuse.

### F2. `CopyOnWriteList.clear()` and `replaceBy()` do not take the lock, so a concurrent `add` undoes them — BUG-SC
- Tests: `tests/FindingCopyOnWriteListClearTest.kt` (logs `out/logs/FindingCopyOnWriteListClearTest.{classic,sc,jmm}.log`)
  and the random `tests/CopyOnWriteListTest.kt` (`replaceBy`). Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* add(2): void | |
  | add(3): void | clear(): void |
  | *after:* snapshot(): [2, 3] | |

  Clear-then-add gives `[3]`, add-then-clear `[]`. The random test (all three checkers):
  `add(2) ‖ replaceBy(3); snapshot(): [2]`.
- Explanation: the list is the volatile field `core` (`CopyOnWriteList.java:55`). `add` is `synchronized` and does
  `n = new ArrayList<>(core); n.add(e); core = n;` (lines 69-73); `addAll` and `remove` likewise (75-93). `clear()`
  (`this.core = new ArrayList<>()`, lines 142-144) and the `replaceBy` methods (124-140) write `core` without the
  monitor. A `clear` between `add`'s read (line 70) and write (line 72) is overwritten by a copy of the old list. The
  classic trace switches exactly there.
- Contract: "List-like implementation that has copy-on-write semantics. This class is suitable where highly concurrent
  access is needed, yet the write operation is relatively uncommon" (`CopyOnWriteList.java:46-50`). The other writers
  are `synchronized`, so the class is meant for concurrent writers; nothing says `clear`/`replaceBy` are excluded.
  `PersistedList.replaceBy` and `clear` delegate directly (`PersistedList.java:94-95`, `176-177`), so `Jenkins.clouds`
  and every `DescribableList` inherit the race.
- Hardware: not needed; an interleaving.
- Upstream: not found (GitHub issues and PRs, issues.jenkins.io full-text search for `CopyOnWriteList`). The methods
  have been unsynchronized since the class was written; unchanged on `master`.
- Confidence: high that the behaviour is real; medium-high that it breaks a contract the maintainers accept (the
  thread-safety promise is "highly concurrent access", not a per-method statement).

### F3. `CopyOnWriteMap`: a reader finds a new key with `get` and then misses it in `keySet()` — BUG-SC
- Test: `tests/FindingCopyOnWriteMapViewTest.kt`; logs: `out/logs/FindingCopyOnWriteMapViewTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (all three checkers), on an empty `CopyOnWriteMap.Tree`:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 5): null | get(2): 5 |
  | | keys(): [] |

- Explanation: `update(m)` writes `core = m` and then `view = createView()` (`CopyOnWriteMap.java:78-81`), two
  volatile fields (lines 56, 60). `get` reads `core` (114-115), `keySet`/`values`/`entrySet` read `view` (154-172),
  and so do the navigation methods of `Tree`. Between the two writes a reader sees the new `core` and the old `view`;
  the classic trace switches inside `createView()`, after `core` was stored.
- Contract: "Map that has copy-on-write semantics. This class is suitable where highly concurrent access is needed"
  (`CopyOnWriteMap.java:47-51`); `replaceBy` is documented as "Atomically replaces the entire map" (line 84). Nothing
  says the views may lag behind `get`. In Jenkins: `Jenkins.items` is a `CopyOnWriteMap.Tree` (`Jenkins.java:492`), and
  so is the build index of every job (`AbstractLazyLoadRunMap.java:97`), where `getByNumber(n)` reads `core`
  (`BuildReferenceMapAdapter.java:139`) and `newestBuild()` (lines 304-305; `LazyBuildMixIn.getLastBuild()`) reads the
  entry set, i.e. `view` (`BuildReferenceMapAdapter.java:284`).
- Hardware: not needed; an interleaving.
- Upstream: not found (same searches as F2, plus `CopyOnWriteMap`; JENKINS-35203 asks to replace the class for
  performance). The two-field `update` is unchanged on `master`.
- Confidence: high that the behaviour is real; medium that it matters: the window is two adjacent volatile stores
  inside a writer, and the effect is a transiently stale view, not lost data.

### F4. `keySet()` of `CopyOnWriteMap` returns `null` under `jmm` — JMM-SPEC-ONLY (JDK code)
- Test: `tests/CopyOnWriteMapTest.kt`; logs: `out/logs/CopyOnWriteMapTest.jmm.log` (FAIL), `out/logs/CopyOnWriteMapTest.sc.log` (PASS).
- Scenario and results (`jmm` only):

  | Thread 1 | Thread 2 |
  |---|---|
  | keys(): [] | keys(): NullPointerException |

- Explanation: both threads call `keySet()` on the shared view, i.e. JDK 21's `Collections.UnmodifiableMap.keySet()`:
  `if (keySet==null) keySet = unmodifiableSet(m.keySet()); return keySet;` (`Collections.java:1677-1679`, frames in
  the log). Thread 1 stores the set into the plain field; Thread 2's first read (line 1677) sees it and its second
  read (line 1679) sees the initial `null`. Two plain reads of one location going backwards (CoRR), not Jenkins code.
- Model check: `herd/UnmodifiableMapKeySetCorr.java.litmus` (JAM21): **Sometimes**;
  `herd/UnmodifiableMapKeySetCorr.litmus` (AArch64, two `LDR`s against one `STR`): **Never**. x86 keeps per-location
  coherence too. Allowed by the letter of the JMM, by no hardware (addendum B1.2).
- Contract: none violated in practice. Upstream: not reported (JDK behaviour). Confidence: high for the classification.

## Tool gaps and limitations met
- No new tool gap. `hunt-run-class` printed no `VerifyError` and no `Failed to retransform` in any log.
- `KeyedDataStorageTest`: under `sc` and `jmm` the minimization of the failure found took longer than the 120 s
  checker timeout (`ConcurrentHashMap`-heavy code, 1000 invocations per candidate scenario); the minimized custom
  scenario of `FindingKeyedDataStorageDuplicateTest` runs in about 20 s under each checker.
- `AtmostOneTaskExecutorTest`: `[WARN] Failed to get object field offset for field arg$1` for the task lambda that
  captures the test instance (as in L16); the run still explored and exhausted every scenario.

## Notes
- WRONG-TEST, fixed: the first `AtmostOneTaskExecutorTest` returned `runOne()`'s "a batch was queued" flag and the
  number of batches `check()` drained. Both depend on whether the running batch has reached its `finally` block
  (AtmostOneTaskExecutor.java:111-116), which no sequential run can show, so all three checkers reported
  `submit(): 1 ‖ submit(): 0, runOne(): false ‖ runOne(): true` (logs kept as
  `out/logs/AtmostOneTaskExecutorTest.*.wrongtest-v1.log`). The fixed test returns nothing from `runOne()` and checks
  only the contract: every future completes, with the result of a run that started after the `submit()`.
- Seen in the source, not tested: the list view of `RingBufferLogHandler` says "the size should only ever grow, up to
  the ring buffer max, so get(int) should never throw AIOOBE" (`RingBufferLogHandler.java:109-112`), but `clear()`
  (lines 84-87) sets `size` back to 0. A `get(i)` with `i` from an earlier `size()` then computes a negative index
  (line 102) and throws `ArrayIndexOutOfBoundsException` (an `AbstractList` iterator turns it into
  `NoSuchElementException`). Each call is `synchronized`; the race is between two calls of the client.
- `upstream-dl/` (the 2.594 sources jar and the files read at the pinned commit) was deleted after use.
- No structure here is a copy of a structure tested in the earlier runs.
