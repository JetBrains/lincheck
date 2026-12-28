# Verification — RikkaApps/Shizuku @ b844bc49 (+ `api` submodule RikkaApps/Shizuku-API @ a27f6e41 = dev.rikka.shizuku:api 13.1.5)

Verifier's re-check of the testing agent's five candidates and its tool gap TG1.
JDK 17. 7 `hunt-*` calls: one `hunt-compile` (only `tests/ToolGapLoopSwitchTest.kt`), six `hunt-run` (five `classic`
re-runs of the finding tests, one tool-gap reproducer). No jcstress, no herd: every candidate is a plain interleaving.
New logs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

Upstream state (GET only): Shizuku `master` is still `b844bc49` (2025-06-18), and `ApkChangedObservers.kt` there is
byte-identical to `kotlin-src/`. Shizuku-API `master` is `5ab1d6f8` (2026-11-19): `ClientManager.java` is identical to
`java-src/`, and `Shizuku.java` differs from the 13.1.5 sources jar only in four `@param` lines of Javadoc.
13.1.5 (2023-09-21) is still the newest `dev.rikka.shizuku:api` on Maven Central.
Context read at the pinned commits (fetched into `upstream/`, deleted afterwards): `ShizukuUserServiceManager.java`,
`ShizukuService.java`, `ShizukuManagerProvider.kt`, Shizuku-API `UserServiceManager.java`, `Service.java`,
`IShizukuApplication.aidl`; AOSP `FileObserver.java` (platform_frameworks_base `master`); JDK 17 `Collections.java`,
`LinkedHashSet.java`, `HashMap.java`, `ArrayList.java` (openjdk/jdk17u).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ApkChangedObservers.stop` walks the synchronized map without its lock: `ConcurrentModificationException` (BUG-SC) | **REAL-BUG** (BUG-SC, high), **merged with F2 and F3** | source lines 12-62 and all callers; JDK, LinkedHashSet and FileObserver docs; classic re-run FAIL (same CME trace); upstream |
| F2 `start`/`stop` are not atomic: a record created during a `stop` loses its listener (BUG-SC) | merged into F1 | classic re-run FAIL (`state() = ""`); trace read step by step; the bucket collision under the checker is not needed for the outcome |
| F3 plain `LinkedHashSet` of listeners: a listener or a `size` update is lost (BUG-SC) | merged into F1 | classic re-run FAIL (`p2:[]`); the lost `size` update does not depend on hash codes |
| F4 `Shizuku.addBinderReceivedListenerSticky` misses a concurrent `bindApplication`: listener never called (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 48-61, 214-316; Javadoc 215, 263-264; `oneway` in the AIDL; classic re-run FAIL (same trace); upstream |
| F5 `ClientManager.findClient` walks the synchronized client list without its lock (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 18, 40-84; JDK doc; `ArrayList.Itr.next` lines 966-976; callers in `Service.java`; classic re-run FAIL (CME); agent's sc trace (NPE) read; upstream |
| TG1 classic cannot replay interleavings in tests that iterate a `HashMap` | genuine, **L24 (part b)**, not new; the agent's cause (await-loop analysis) is wrong | reduced to `tests/ToolGapLoopSwitchTest.kt` (no Shizuku code), run: the forced switch at every 10th loop iteration hides the interleaving; with it raised to 100 the classic checker finds the agent's SetFixedOtherDir outcome |

**Why F1-F3 are one finding.** They have one cause and one fix: `ApkChangedObservers` and its observers are changed by
the binder threads and the FileObserver thread with no common lock. Their effects are the same: after a concurrent
`start`/`stop`, the registry's bookkeeping of a record's listener or of a folder's watch is wrong (a listener lost,
or a watch kept for an empty folder), and `stop` may throw. The CME is one more way to lose a listener: on the
FileObserver thread it skips the re-registration that follows `stop`. The agent's own proposed fix (`start` and
`stop` under the map's lock, `FixedApkObservers`) removes all three. `explanations/F1.md` and `stories/F1.json` now
describe the merged finding. The agent's `explanations/F2.md`, `F3.md` and `stories/F2.json`, `F3.json` are kept
as they were and are superseded by F1; they are not for publication.

## F1. ApkChangedObservers is changed by binder threads and the FileObserver thread without a common lock: a user service record's APK listener is lost, an emptied folder keeps its watch, or `stop` throws ConcurrentModificationException

**Source** (`kotlin-src/rikka/shizuku/server/ApkChangedObservers.kt`, identical to upstream). The registry is
`private val observers = Collections.synchronizedMap(HashMap<String, ApkChangedObserver>())` (line 12).
`start` (17-28): `File(apkPath).parent!!` (21), `observers.getOrPut(path) { ApkChangedObserver(path).apply {
startWatching() } }` (22-26) — the `MutableMap` extension, a `get` and then a `put`, not one locked step — then
`observer.addListener(listener)` (27). `stop` (31-45): `for ((path, observer) in observers)` (34) iterates the entry
set of the synchronized map, which locks single calls but not the iteration; `removeListener` (35); `hasListeners()`
(37) → `pathToRemove` (38); after the loop `observers.remove(path)?.stopWatching()` (42-44).
`ApkChangedObserver.listeners = mutableSetOf()` (50) is a plain `LinkedHashSet`, changed by `addListener` (53) and
`removeListener` (57); `hasListeners()` is `isNotEmpty()` (61); `onEvent` stops the watch and copies the set (72-73).

**Callers** (`ShizukuUserServiceManager.java` at the pinned commit). `onUserServiceRecordCreated` calls `start` (70)
and `onUserServiceRecordRemoved` calls `stop` (79); both are reached from `UserServiceManager` under
`synchronized (this)` (`UserServiceManager.java` 82, 125) or `synchronized (UserServiceManager.this)` (193), on binder
threads. The record's `ApkChangedListener.onApkChanged` runs on the FileObserver thread (AOSP `FileObserver.java`
166, one static `ObserverThread`, 181-186) and calls `record.removeSelf()` (61, which takes the monitor) or, on an
upgrade, `ApkChangedObservers.stop(this); ApkChangedObservers.start(newSourceDir, this)` (64-65) **without** the
monitor. So the FileObserver thread's `stop`/`start` run concurrently with a binder thread's `start` or `stop`.
The agent's explanation is right.

**The three shapes, each a classic interleaving on the original code** (verifier's re-runs, same results as the agent):

- `FindingApkObserversStopCmeTest`: init `start(2,2)`; `stop(2) ‖ start(3,3)`; classic FAIL in 20.8 s:
  `stop(2): ConcurrentModificationException`, post `state(): p2:[2] p3:[3]` (any order ends with `p3:[3]`).
  Trace: thread 1 creates the entry iterator (`modCount ➜ 5`), thread 2's `start(3,3)` puts `/data/app/p3`, thread 1's
  first `next()` throws at `HashMap$HashIterator.nextNode(HashMap.java:1597)`. On the FileObserver thread the exception
  is caught and logged (`FileObserver.java` 165-169), so `start(newSourceDir, this)` (65) never runs, and the
  remaining listeners of `ArrayList(listeners).forEach` (73) are skipped too; the old watch was already stopped (72).
  On a binder thread it leaves `onUserServiceRecordRemoved` before `apkChangedListeners.remove(record)` (80).
- `FindingApkObserversLostListenerTest`: init `start(2,2)`; `stop(2) ‖ start(2,3)`; classic FAIL in 32.1 s:
  `state(): ""` (either order ends with `p2:[3]`). Trace: thread 2's `getOrPut` returns the existing observer, its
  `addListener` creates the set entry and is switched out inside `LinkedHashMap.linkNodeLast` before `++size`
  (`HashMap.java:660`); thread 1 removes listener 2 (`size` 1 → 0, `HashMap.java:844`), `hasListeners()` reads 0,
  removes `/data/app/p2` and stops the watch (43); thread 2 then finishes its add on the orphan. In this trace both
  listeners share bucket 0 because identity hash codes are 0 under the checker, but the outcome does not need it:
  thread 2 paused anywhere between its `get` and its `++size` gives the same `""`, and the agent's
  `SetFixedLostListenerTest` (synchronized set) shows that form under classic.
- `FindingApkObserversListenerSetTest`: init `start(2,2), start(2,3)`; `stop(2) ‖ start(2,1)`; post `stop(3), stop(1),
  state()`; classic FAIL in 48.4 s: `state(): p2:[]` (any order ends with `""`). Trace: thread 2's `putVal` reads
  `size ➜ 2` and is switched out; thread 1's `removeNode` writes 1; thread 2 writes `size = 3`. The set holds two
  listeners with `size` 3, so after the last two `stop`s `hasListeners()` is still true and the folder keeps an
  observer with no listener and a running watch. `++size` and `--size` race whatever the buckets are.

Also shown by the agent (logs read, not re-run): `FindingApkObserversDuplicateTest` (`start(2,2) ‖ start(2,3)` →
`p2:[3]`, all three checkers; there through the bucket shared under the checker — in a real VM the first `add`s into
a fresh set can lose an entry through the two `resize()` calls or the insertion-order list, read, not run) and
`SetFixedDuplicateTest` (two `getOrPut`s both create an observer; classic FAIL).

**Checker artefacts.** None of addendum §B1 (no relaxed-memory reasoning: classic and sc fail). §B3: the registry is a
file-level static; every test instance clears it in its constructor (`ApkRegistry.reset`), and the traces start from
the state the init part builds. The stub `FileObserver` only records a volatile flag; the real one takes the
`ObserverThread`'s `mRealObservers` lock inside `startWatching` (`FileObserver.java` 133-139), which is held only
inside that call and cannot order the racing steps. Identity hash codes: discussed above; no outcome depends on them.

**Contract.** No Javadoc on the class. Evident contract of a listener registry: after `start(apk, l)` returns and
until `stop(l)`, `l` is registered for the folder; `stop` removes a listener, it does not throw. The code is shared by
design between binder threads and the FileObserver thread, and the libraries it builds on state the rules it breaks:
JDK 17 `Collections.java` 2609-2623, `synchronizedMap`: "It is imperative that the user manually synchronize on the
returned map when traversing any of its collection views via Iterator, Spliterator or Stream … Failure to follow this
advice may result in non-deterministic behavior."; `LinkedHashSet.java` 74-77: "Note that this implementation is not
synchronized. If multiple threads access a linked hash set concurrently, and at least one of the threads modifies the
set, it must be synchronized externally."; AOSP `FileObserver.java` 288-291, `onEvent`: "This method is invoked on a
special FileObserver thread. It runs independently of any threads, so take care to use appropriate synchronization!"

**Upstream.** Not reported: GitHub search in RikkaApps/Shizuku for `ApkChangedObservers` finds only #356 (Android 14
behaviour) and PR #2437 (comment typos); `ConcurrentModificationException`: 0 issues, 0 PRs. Unchanged on `master`.

**Severity: high.** A record's listener is lost (an update is lost: the record is not told when its app is upgraded or
uninstalled, and only that listener removes it on uninstall, lines 59-61, so a daemon user service can outlive its
app), an emptied folder keeps its inotify watch (a resource leak), and `stop` throws. No data of the user is
corrupted, so not critical.

## F4. Shizuku.addBinderReceivedListenerSticky loses a listener registered while bindApplication runs: it is never called although the binder is ready

**Source** (`sources/rikka/shizuku/Shizuku.java`, 13.1.5). `private static boolean binderReady = false;` (48), plain.
`addBinderReceivedListener(listener, sticky, handler)` (273-286): `if (sticky && binderReady)` posts/calls the
listener (274-282), then `synchronized (RECEIVED_LISTENERS) { RECEIVED_LISTENERS.add(...) }` (283-285).
`scheduleBinderReceivedListeners()` (301-316): under `synchronized (RECEIVED_LISTENERS)` posts every holder
(302-314), then `binderReady = true` **after** the monitor (315). `SHIZUKU_APPLICATION.bindApplication` stores the
server's data and calls it (52-61). `bindApplication` is `oneway` (`IShizukuApplication.aidl` line 5), and the server
calls it at the end of `attachApplication` (`ShizukuService.java` 249), so it runs on a binder thread of the app while
the app's own threads register listeners. A registration whose flag read precedes line 315 and whose `add` follows
the walk is seen by neither path.

**Evidence.** Verifier's classic re-run: FAIL in 14.5 s, `addSticky(): void ‖ bind(): void`, post
`deliveries(): 0` (either order gives 1). Trace (identical to the agent's): thread 2 enters the monitor and creates
the iterator of the empty list; thread 1 reads `binderReady ➜ false` and blocks on the monitor; thread 2 leaves it
and writes `binderReady = true`; thread 1 adds its holder. The window does not need the monitor contention: a flag read
before thread 2's whole `scheduleBinderReceivedListeners` and an `add` after it give the same result.

**Checker artefacts.** None (classic). The library's statics are reset per test instance through its own death
recipient (77-78: `binderReady = false`; `onBinderReceived(null, null)` returns at 126) and `RECEIVED_LISTENERS.clear()`.
The `Handler` stub only queues posts; nothing is posted in the failing run. The warning "Failed to get object field
offset for field arg$1" concerns the captured listener of a method reference and does not change the trace.

**Contract.** `Shizuku.java` 215 (and 234): "Add a listener that will be called when binder is received."; 263-264
(the sticky overload with a handler, the one tested; also 253-254): "Same to addBinderReceivedListener(…) but only
call the listener immediately if the binder is already received." A sticky listener is called at once or when the
binder is received; here it is called neither way.

**Upstream.** Not reported: Shizuku-API issues/PRs for `sticky`, `binderReady`: 0; `OnBinderReceivedListener`: #1
(closed, a provider set-up problem), #37 (desugaring), PR #429 (Javadoc `@param`); Shizuku issues #1988, #64:
unrelated. Same code on Shizuku-API `master`.

**Severity: high.** A notification is lost: the app is never told that Shizuku is ready until the binder is delivered
again (the listener stays in the list). The Shizuku manager relies on such a listener in
`ShizukuManagerProvider.call` (`ShizukuManagerProvider.kt` 37-63): it waits 5 s and then returns the reply without
the binder.

## F5. ClientManager.findClient walks the synchronized client list without its lock: an attached process is not found, or the lookup throws, while another process attaches or dies

**Source** (`java-src/rikka/shizuku/server/ClientManager.java`, identical to Shizuku-API `master`).
`clientRecords = Collections.synchronizedList(new ArrayList<>())` (18). `findClient` (40-47) iterates it with a
for-each (41) without `synchronized (clientRecords)`; `SynchronizedCollection.iterator()` returns the backing
`ArrayList.Itr`. The death recipient removes (`clientRecords.remove(clientRecord)`, 74) and `addClient` adds (82),
each under the list's mutex. In JDK 17 `ArrayList.Itr.next` (966-976) checks `modCount` (967), then `size` (969),
then reads `elementData[i]` (975), so a removal between the checks and the read returns `null` (NPE at line 42), a
removal before the check throws CME, and a removal between two `hasNext()` calls (`cursor != size`, 962) ends the
walk early with `null`. `findClients` (28-38) holds the manager's monitor, not the list's: same race (not tested).

**Evidence.** Verifier's classic re-run of `FindingClientManagerSkipsClientTest`: FAIL in 14.5 s, init `attach(2),
attach(3)`; `find(3): ConcurrentModificationException ‖ die(2)`; post `find(3): 3`. Trace: the second iteration's
`next()` is switched out in `checkForComodification` (`ArrayList.java:1013`), `die(2)` removes record 2, `modCount ➜ 3`,
CME. Agent's sc log (read): `find(3): NullPointerException` — `Array<Object>#3[1] ➜ null` after `c.remove(ClientRecord#1)`,
"Cannot read field "pid" because "<local27>" is null" at `ClientManager.java:42`. Agent's random `ClientManagerTest`:
`attach(3) ‖ find(2): ConcurrentModificationException` (classic). Callers: `Service.enforceCallingPermission` (113)
turns `null` into "Permission Denial: … is not an attached client" (119-125) unless `checkCallerPermission` passes
(`ShizukuService.java` 162-170: the manager, or no record and the Android permission); `transactRemote` calls it
first (137) and `findClient` again (145); `requireClient` throws "Not an attached client" (`ClientManager.java` 53-58).

**Checker artefacts.** None (classic). `DyingBinder` (test fake) runs the death recipients outside its own monitor, as
the binder driver runs them on a binder thread.

**Contract.** JDK 17 `Collections.java` 2435-2447, `synchronizedList`: "It is imperative that the user manually
synchronize on the returned list when traversing it via Iterator, Spliterator or Stream … Failure to follow this
advice may result in non-deterministic behavior." Evident contract of the registry: an attached client is found.

**Upstream.** Not reported: `findClient` in RikkaApps/Shizuku finds only the open PR #2537 (the sequential NPE of a
second `attachApplication`, which does not touch the iteration); `ConcurrentModificationException` in both repos: 0.

**Severity: high.** A core lookup returns a wrong result (`null` for an attached client) or throws, so a client's
Binder call fails at random when any other client process attaches or dies (read, not run: when the second lookup at
`Service.java` 145 returns `null`, `transactRemote` also skips reading the target flags of an API-13 client and
forwards a misparsed parcel).

## Tool gap TG1 — the classic checker's forced switch every 10 loop iterations (L24 b)

The agent reported that `SetFixedOtherDirTest.classic` passed with 908 "[WARN] Cannot reproduce the interleaving:
cannot walk along the given interleaving path in the interleaving tree" (`ModelCheckingStrategy.kt:373`) although the
outcome is SC-reachable, and suspected the await-loop pitfall of mall. Reduced to `tests/ToolGapLoopSwitchTest.kt`
(checks 1-5 contain no Shizuku code). Program: `writer()` does step A under `lock`, then step B under `inner`;
`reader()` scans an int table under `lock` (`while (i < table.size && table[i] == 0) i++`, index loaded in the first
block, so the await-loop analysis does not apply), reads A, then reads B under `inner`; `reader() = 1` (A without B)
is impossible sequentially and takes one context switch. One run (`out/verify-logs/ToolGapLoopSwitchTest.classic.log`,
64 s, FAIL = gap reproduced):

| Check | Outcome | "Cannot reproduce" warnings |
|---|---|---|
| 1 scan of 16 slots in the lock | **PASS**: 3000 invocations, exploration not exhausted | 1074 |
| 2 same, `loopIterationsBeforeThreadSwitch = 100` | FAIL in 0.5 s: `reader(): 1`, writer switched out after A, reader runs whole | 0 |
| 3 scan of 8 slots in the lock | FAIL in 0.4 s | 0 |
| 4 scan of 16 slots before the lock | FAIL in 0.4 s | 0 |
| 5 `ArrayList(map.entries)` of a `synchronizedMap(HashMap)` under its lock (the JDK bucket walk) | **PASS**: 3000 invocations, not exhausted | 0 |
| 6 the agent's `SetFixedOtherDirTest` scenario, `loopIterationsBeforeThreadSwitch = 100` | FAIL in 15.3 s: `state(): ""`, the one-switch interleaving (thread 2 after its `put`, thread 1's whole `stop`) | 0 |

**What Lincheck does wrong.** `BoundedLoopDetector.computeLoopDecision` returns `SWITCH_THREAD` at every 10th
iteration of any loop (`LoopDetector.kt:262`, default `loopIterationsBeforeThreadSwitch = 10`,
`LincheckSettings.kt:845`); `processLoopDetectorDecision` then switches to another thread whenever one is available
(`ManagedStrategy.kt` 2582-2586), and the thread-choice node offers only the other threads. So no explored execution
lets a thread finish a loop of 10 or more iterations while another runnable thread stays paused: here the paused
writer always takes `inner` before the reader can read B. The classic checker reports "No failure found" for an
outcome one switch away. This is the open part of catalogued defect **L24 (b)** ("a forced loop switch in the parallel
part", `the experimental run`; clojure `RangeTest`, hystrix F89), not a new defect and not a regression.
The "Cannot reproduce the interleaving" warnings are a second symptom of the same forced switch in some programs
(1074 in check 1, none once the switch is raised), not the cause of the miss: check 5, the JDK `HashMap` walk itself,
misses the outcome with no warning at all. In a deterministic program they mean the classic checker's interleaving
tree disagrees with its own replay and truncates interleavings; their exact mechanism was not isolated.
It is **not** penpot's identity-hash gap (`repos/penpot/tests/ToolGapIdentityHashTest.kt`, objects hashed before the
run are looked up with hash 0 during it): check 1 hashes nothing, check 5's keys are `String`s with value hash codes,
and the agent's copies hash no object outside the run. Nor is it mall's await-loop gap (that loop shape is not flagged
here, and raising only `loopIterationsBeforeThreadSwitch` removes the miss).

Effect on this repository: `SetFixedOtherDirTest.classic` (PASS) and `FixedApkObserversTest.classic` (TIMEOUT) are
not evidence; no verdict rests on them.

## Runs

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/shizuku tests/ToolGapLoopSwitchTest.kt` | compiled |
| 2 | `hunt-run ToolGapLoopSwitchTest classic 400` | FAIL (gap reproduced; table above), 64.1 s |
| 3 | `hunt-run FindingApkObserversStopCmeTest classic 120` | FAIL: `stop(2): ConcurrentModificationException`, `p2:[2] p3:[3]`, 20.8 s |
| 4 | `hunt-run FindingApkObserversLostListenerTest classic 120` | FAIL: `state(): ""`, 32.1 s |
| 5 | `hunt-run FindingApkObserversListenerSetTest classic 120` | FAIL: `state(): p2:[]`, 48.4 s |
| 6 | `hunt-run FindingStickyListenerLostTest classic 120` | FAIL: `deliveries(): 0`, 14.5 s |
| 7 | `hunt-run FindingClientManagerSkipsClientTest classic 120` | FAIL: `find(3): ConcurrentModificationException`, 14.5 s |

All with `HUNT_LOG_DIR=repos/shizuku/out/verify-logs`. No "Cannot reproduce the interleaving" warning in runs 3-7.
