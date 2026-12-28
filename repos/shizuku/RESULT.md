# RikkaApps/Shizuku — github:RikkaApps/Shizuku@b844bc491f1790c72328e1a8e5b2349f8978f0ea (server) and its `api` submodule github:RikkaApps/Shizuku-API@a27f6e4151ba7b39965ca47edb2bf0aeed7102e5 (= dev.rikka.shizuku:api/aidl/shared 13.1.5)

JDK 17. Shizuku is an Android app and publishes no JVM artifact of its own code, so the tested file of the app is
copied unmodified from the pinned commit, which is still the head of `master` on 2026-12-12:
`server/src/main/java/rikka/shizuku/server/ApkChangedObservers.kt` (under `kotlin-src/`).
The app builds its server and manager from the `api` git submodule, pinned to RikkaApps/Shizuku-API@a27f6e41.
From it, `ClientManager.java`, `ClientRecord.java`, `ConfigManager.java`, `ConfigPackageEntry.java` and
`util/Logger.java` of `server-shared` (not published) are copied unmodified under `java-src/`.
The client library `rikka.shizuku.Shizuku` is published: the AARs `dev.rikka.shizuku:api`, `aidl` and `shared` 13.1.5
(2023-09-21, the newest release) were downloaded from Maven Central. Their `classes.jar` are in `lib/` and their
sources jars in `sources/`. `Shizuku.java` 13.1.5 is identical to the submodule commit. On Shizuku-API's `master`
(5ab1d6f8) only four `@param` lines of its Javadoc differ. `ClientManager.java` is identical on `master`.
Everything was compiled with one `hunt-javac` call, together with the Android stubs listed under Notes.
15 `hunt-*` calls were used: `hunt-javac`, two `hunt-compile`, eleven `hunt-run-class`, one `hunt-run`.
No `hunt-fetch`, no jcstress, no herd (all findings are plain interleavings). They started 32 test JVMs.

## Scope
The JVM code of the repository is 84 Kotlin/Java files (`upstream-files.txt`). They sit in `manager` (the Android
UI app), `server` (the privileged process started with `app_process`), `starter`, `shell` and `common`. The `api`
submodule adds 64 files outside its demo: the client library (`api`, `provider`), the AIDL interfaces, `rish`, and
`server-shared`, the base classes of the server. The survey grep of `GUIDE-RUN3.md` §2 matched 15 files of the
repository and 7 of the submodule. A second grep looked for threads, executors, `runBlocking`, `launch`,
`by lazy`, `@Synchronized`, `LruCache` and handlers. Most of the code is Android UI confined to the main thread,
or one-shot coroutines. The concurrency is in the server, where binder threads, Android's FileObserver thread and
the main handler share registries, and in the client library, where the app's threads meet the binder threads that
deliver the server's binder. Three structures implement their own coordination and can be built without an
Android runtime. All three were tested:

- `rikka.shizuku.server.ApkChangedObservers` (repository code): the registry of inotify watches on the APK folders
  of the apps that run user services. A `Collections.synchronizedMap` maps a folder to an `ApkChangedObserver`;
  each observer keeps its listeners in a plain `LinkedHashSet`. Binder threads call `start`/`stop` when a user
  service record is created or removed (`ShizukuUserServiceManager.java:70, 79`, under `UserServiceManager`'s
  monitor). The FileObserver thread calls `stop` and `start` again from a listener when an app is upgraded
  (`ShizukuUserServiceManager.java:64-65`), without that monitor. Tested with a stub `FileObserver` that only records
  `startWatching`/`stopWatching`.
- `rikka.shizuku.Shizuku`, the binder-received listeners (submodule, published client library; also used by the
  manager, `ShizukuManagerProvider.kt:59`). A plain static flag `binderReady` and listener lists under
  `synchronized (RECEIVED_LISTENERS)`. The listener is registered by an app thread; `bindApplication`, a `oneway`
  binder call from the server, marks the binder ready on a binder thread. Tested on the published jars with a
  stub `Handler` that queues posts until the test runs them.
- `rikka.shizuku.server.ClientManager` (submodule `server-shared`, compiled into the server): the list of attached
  client processes, a `Collections.synchronizedList`. It is searched on every API call (`findClient` from
  `Service.enforceCallingPermission`, `Service.java:113`, which every `transactRemote` passes, line 137). Binder
  threads add to it, and the death recipients of client processes remove from it. Tested with a fake
  `IShizukuApplication` whose binder runs its death recipients when the test kills the process.

For `ApkChangedObservers`, two test-only copies (`tests/ApkObserversFixedCopies.kt`) separate the three causes:
`SetFixedApkObservers` removes the unlocked iteration and the plain listener set, and `FixedApkObservers` runs
`start` and `stop` under the map's lock (the proposed fix).

Left out (reasons in the inventory): `ShizukuConfigManager`, `UserServiceManager`, `ShizukuServiceConnections`,
`ShizukuSystemApis.getUsers`, `AppIconCache`, and the Android components. `ShizukuConfigManager` would need Gson,
`AtomicFile`, hidden system APIs and a handler thread, and its race heals itself with the next write.
`UserServiceManager` starts a real executor that runs `sh`. The other two registries repeat the patterns of F1/F2.
The repository holds no vendored copy of a structure from the earlier runs (JCTools, Agrona, Disruptor, CLHM).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `rikka.shizuku.server.ApkChangedObservers` + `ApkChangedObserver` (server, ApkChangedObservers.kt) | registry | `Collections.synchronizedMap(HashMap)` folder→observer; `getOrPut` (get, then put) in `start`; `stop` iterates the map without its lock, then removes emptied folders; per-observer listeners in a plain `LinkedHashSet`; callers: binder threads (under `UserServiceManager`'s monitor) and the FileObserver thread (no lock) | `tests/FindingApkObserversStopCmeTest.kt`, `FindingApkObserversLostListenerTest.kt`, `FindingApkObserversListenerSetTest.kt`, `FindingApkObserversDuplicateTest.kt`; copies: `SetFixedLostListenerTest.kt`, `SetFixedOtherDirTest.kt`, `SetFixedDuplicateTest.kt`, `FixedApkObserversTest.kt` |
| `rikka.shizuku.Shizuku` (binder-received/dead/permission listeners; submodule `api`, published) | listeners | plain static `binderReady` read outside the lock by `addBinderReceivedListener(…, sticky, …)`; lists under `synchronized (RECEIVED_LISTENERS)`; `scheduleBinderReceivedListeners` iterates under the lock and sets `binderReady = true` after it (Shizuku.java:273-316) | `tests/FindingStickyListenerLostTest.kt` |
| `rikka.shizuku.server.ClientManager` (submodule `server-shared`) | registry | `Collections.synchronizedList(ArrayList)`; `findClient` iterates without the list's lock (lines 40-47); `findClients` holds the manager's monitor, not the list's (lines 28-38); death recipient removes (line 74) | `tests/ClientManagerTest.kt`, `tests/FindingClientManagerSkipsClientTest.kt` |
| `rikka.shizuku.server.ShizukuConfigManager` (server) | cache (write-behind config file) | `synchronized (this)` for `find`/`update`/`remove`; `scheduleWriteLocked` posts a runnable to the worker `Handler` that serialises `config` with Gson under `synchronized (ATOMIC_FILE)` only; `find` returns the live `PackageEntry`, whose `flags` callers read outside the lock | no: needs Gson, `android.util.AtomicFile`, `PackageManagerApis`/`UserManagerApis`/`PermissionManagerApis` in the constructor and the worker `HandlerThread`. A write that runs during an `update` can see a half-updated list (or throw, caught at line 86), but that `update` posts a new write (`hasCallbacks` is false while the runnable runs). An `update` that finds the write still queued is ordered before it by the `MessageQueue` monitor. Low value |
| `rikka.shizuku.server.UserServiceManager` (submodule `server-shared`) | registry + scheduler | `synchronized (this)` around add/remove/attach; `synchronizedMap`s of records; `removeUserServicesForPackage` walks a per-package `synchronizedList` and drops it without the monitor (lines 278-287); `Executors.newSingleThreadExecutor()` runs `sh` to start a service | no: the field initialiser starts a real executor and `addUserService` runs `Runtime.exec("sh")` on it; needs `Bundle`, `ComponentName`, `PackageManagerApis`, `Binder.getCallingUid`, `RemoteCallbackList`. Suspected, not tested: a record created while a permission revoke runs `removeUserServicesForPackage` can land in the list being dropped, and later revokes then miss it |
| `rikka.shizuku.server.UserServiceRecord` (submodule) | state machine | plain `starting`, `service`, `daemon`, set under `UserServiceManager`'s monitor; the start-timeout runnable on the main handler reads `starting` and calls `removeSelf` (which takes the monitor) | no: Android `RemoteCallbackList`/`Handler`; the action of the timeout runs under the monitor |
| `rikka.shizuku.ShizukuServiceConnections` (submodule `api`) | registry | static `Collections.synchronizedMap(HashMap)`: get-then-put in `get`, unlocked iteration in `remove` (lines 16-37) | no: same two patterns as F2/F1; static, needs `UserServiceArgs` and binder callbacks |
| `rikka.shizuku.Shizuku` (static `binder`, `service`, `serverUid`, …) | other (publication) | plain statics written by `onBinderReceived`/`bindApplication` on binder threads, read by any thread (`pingBinder`, `getUid`, …) | no: budget; a reader that sees the binder uses it through Binder IPC; listed for completeness |
| `rikka.shizuku.ShizukuRemoteProcess` (`CACHE`) | registry | static `Collections.synchronizedSet(ArraySet)`, add/remove only | no: delegation |
| `rikka.shizuku.ShizukuServiceConnection` | listeners | plain `HashSet` of connections; callbacks posted to the main handler | no: confined to the main thread by `MAIN_HANDLER.post` |
| `rikka.shizuku.server.BinderSender.ProcessObserver` / `UidObserver` (server) | registry | static `ArrayList` of pids/uids, check-then-add inside `synchronized (PID_LIST/UID_LIST)`; `sendBinder` outside | no: every list access under one monitor; static; ActivityManager callbacks |
| `rikka.shizuku.server.ShizukuService.attachApplication` (server) | other (check-then-act) | `findClient(uid, pid) == null` outside `synchronized (this)`, then `addClient` (lines 211-214) | no: two concurrent attaches of one process add two records, harmless (`findClient` returns the first); the second attach's NPE is sequential and has an open upstream PR (#2537) |
| `rikka.shizuku.server.ShizukuService` (`ClientRecord.allowed`) | other (flag) | plain `boolean` written by `updateFlagsForUid`/`dispatchPermissionConfirmationResult`, read by `enforceCallingPermission`/`checkSelfPermission` on other binder threads | no: one flag between two independent binder calls; no message-passing shape found |
| `rikka.shizuku.server.ShizukuUserServiceManager` (server) | registry | plain `ArrayMap` record→listener, touched only from `onUserServiceRecordCreated`/`Removed`, both under `UserServiceManager`'s monitor | no: one monitor; its listeners' races are F1-F3 |
| `rikka.shizuku.server.ktx.HandlerKt` (server) | lazy init | Kotlin `by lazy` (synchronized) for `mainHandler`/`workerHandler`; `lazy(NONE)` `workerThread`, read only inside `workerHandler`'s initialiser | no: delegates to `kotlin.Lazy` |
| `moe.shizuku.manager.utils.ShizukuSystemApis.getUsers` (manager) | cache | `synchronized (users)` clear-and-refill, but returns the internal list, which `getUserInfo` and `AuthorizationManager` iterate outside the lock | no: Kotlin `object` whose initialiser installs a hidden-API binder hook; needs the Shizuku binder; same pattern as F1/F5 |
| `moe.shizuku.manager.utils.AppIconCache` (manager) | cache | `androidx.collection.LruCache` + plain `mutableMapOf` of `AppIconLoader`s written from a fixed pool of `max(1, cpus/2)` threads | no: Android (`Context`, `Bitmap`, `AppIconLoader`); worst case an extra loader per icon size |
| `moe.shizuku.manager.ShizukuManagerProvider.call` (manager) | future | `CountDownLatch(1)` + captured `var reply`, written by a sticky binder-received listener on the worker handler, read after `await(5 s)` | no: Android `ContentProvider`; it relies on the sticky listener of F4 |
| `moe.shizuku.manager.authorization.RequestPermissionActivity`, `receiver.BootCompleteReceiver` (manager) | future | `CountDownLatch` around a binder/coroutine callback | no: Android components |
| `moe.shizuku.manager.home.HomeViewModel`, `management.AppsViewModel` (manager) | other | `viewModelScope.launch(Dispatchers.IO)` + `LiveData.postValue` | no: AndroidX; delegation |
| `moe.shizuku.manager.adb.AdbPairingService`, `AdbMdns`, `AdbClient` (manager) | other | `GlobalScope.launch(Dispatchers.IO)`, `NsdManager` callbacks, sockets | no: Android services, network |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, `sc` only if `jmm` fails, and `classic` only if `sc`
fails as well. Custom scenarios: 5000 invocations. `ClientManagerTest`: 8 random scenarios × 1000 invocations,
2 threads × 2 operations, 2 before, 1 after. `state()` prints the registry as `p<folder>:[listeners]`; a `!` would
mark an observer that stopped watching (none of the reported states has one).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingApkObserversStopCmeTest | rikka.shizuku.server.ApkChangedObservers | init start(2,2); stop(2) ‖ start(3,3); post state() | FAIL: stop throws ConcurrentModificationException, state `p2:[2] p3:[3]` | FAIL: state `""` | FAIL: state `""` | BUG-SC (F1; the sc/jmm outcome is F2's other-folder form) |
| FindingApkObserversLostListenerTest | rikka.shizuku.server.ApkChangedObservers | init start(2,2); stop(2) ‖ start(2,3); post state() | FAIL: `""` | FAIL: `""` | FAIL: `p2:[]` | BUG-SC (F2) |
| SetFixedLostListenerTest | test-only copy `SetFixedApkObservers` | as above | FAIL: `""` | FAIL: `""` | FAIL: `""` | BUG-SC (F2 with the other two races removed) |
| SetFixedOtherDirTest | test-only copy `SetFixedApkObservers` | init start(2,2); stop(2) ‖ start(3,3); post state() | PASS, with 908 "Cannot reproduce the interleaving" warnings (TG1) | FAIL: `""` | FAIL: `""` | BUG-SC (F2, other-folder form); the classic PASS is not evidence (TG1) |
| SetFixedDuplicateTest | test-only copy `SetFixedApkObservers` | start(2,2) ‖ start(2,3); post state() | FAIL: `p2:[3]` | FAIL: `p2:[3]` | FAIL: `p2:[3]` | BUG-SC (F2, two starts: getOrPut) |
| FindingApkObserversListenerSetTest | rikka.shizuku.server.ApkChangedObserver | init start(2,2), start(2,3); stop(2) ‖ start(2,1); post stop(3), stop(1), state() | FAIL: `p2:[]` | FAIL: `p2:[]` | FAIL: `p2:[]` | BUG-SC (F3) |
| FindingApkObserversDuplicateTest | rikka.shizuku.server.ApkChangedObserver | start(2,2) ‖ start(2,3); post state() | FAIL: `p2:[3]` | FAIL: `p2:[3]` | FAIL: `p2:[3]` | BUG-SC (F3, lost add) |
| FixedApkObserversTest | test-only copy `FixedApkObservers` (the proposed fix) | the four scenarios of the Finding tests above | TIMEOUT, with 139 "Cannot reproduce the interleaving" warnings (TG1) | not run | PASS (exhausted, 4 scenarios, 9 executions) | NO-FINDING (control) |
| FindingStickyListenerLostTest | rikka.shizuku.Shizuku | addSticky() ‖ bind(); post deliveries() | FAIL: 0 | FAIL: 0 | FAIL: 0 | BUG-SC (F4) |
| ClientManagerTest | rikka.shizuku.server.ClientManager | attach/die/find(pid ∈ {2,3}) | FAIL: attach(3) ‖ find(2) → ConcurrentModificationException | FAIL: same | FAIL: same scenario, find(2) → NoSuchElementException | BUG-SC (F5) |
| FindingClientManagerSkipsClientTest | rikka.shizuku.server.ClientManager | init attach(2), attach(3); find(3) ‖ die(2); post find(3) | FAIL: find(3) → ConcurrentModificationException | FAIL: find(3) → NullPointerException | FAIL: find(3) → NullPointerException | BUG-SC (F5) |

## Findings

One fix removes F1, F2 and F3 together: run the bodies of `start` and `stop` under the map's lock, which then also
guards the listener sets. That is the test-only copy `FixedApkObservers`. Its `jmm` run passes the four scenarios.
Its `classic` run timed out (TG1).

### F1. `ApkChangedObservers.stop` walks the synchronized map without its lock: a concurrent `start` makes it throw ConcurrentModificationException and stop halfway — BUG-SC
- Test: `tests/FindingApkObserversStopCmeTest.kt`. Logs: `out/logs/FindingApkObserversStopCmeTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (`classic`):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* start(2, 2): void | |
  | stop(2): ConcurrentModificationException | start(3, 3): void |
  | *after:* state(): `p2:[2] p3:[3]` | |

  Any order of the two calls leaves `p3:[3]`. `sc` and `jmm` fail the same scenario with another outcome, `""`.
  That is F2's other-folder form: their first failing execution is not the CME.
- Explanation: `stop` iterates `observers` with Kotlin's `for ((path, observer) in observers)`
  (ApkChangedObservers.kt:34). The map is `Collections.synchronizedMap(HashMap())` (line 12), which locks each call
  but not an iteration. In the classic trace, thread 1 creates the entry-set iterator, which records the map's
  `modCount`. Thread 2's `start` then puts `/data/app/p3` (`getOrPut`, line 22). Thread 1's first `next()` sees the
  changed `modCount` and throws (`HashMap$HashIterator.nextNode`, HashMap.java:1597 in JDK 17). `stop` has removed
  nothing: listener 2 stays registered and `/data/app/p2` keeps its watch.
  Callers: the FileObserver thread runs `stop(this)` and then `start(newSourceDir, this)` when an app is upgraded
  (ShizukuUserServiceManager.java:64-65). Binder threads run `start` (line 70) and `stop` (line 79) under
  `UserServiceManager`'s monitor (UserServiceManager.java:82, 125, 193), which the FileObserver thread does not take.
  On the FileObserver thread, FileObserver catches and logs the exception (FileObserver.java:165-169, AOSP), so
  `start(newSourceDir, this)` never runs. The record stops getting APK events, because `onEvent` already stopped
  the old observer (ApkChangedObservers.kt:72). On a binder thread, the exception leaves
  `onUserServiceRecordRemoved` before `apkChangedListeners.remove(record)` (ShizukuUserServiceManager.java:80).
- Contract: the JDK, `Collections.synchronizedMap` (Collections.java:2609-2623, JDK 17): "It is imperative that the
  user manually synchronize on the returned map when traversing any of its collection views via Iterator, Spliterator
  or Stream … Failure to follow this advice may result in non-deterministic behavior." The registry is shared
  between threads by design. AOSP FileObserver.java:288-291 on `onEvent`: "This method is invoked on a special
  FileObserver thread. It runs independently of any threads, so take care to use appropriate synchronization!"
- Hardware: not needed, a plain interleaving.
- Upstream: not found. GitHub issue search for ConcurrentModificationException in RikkaApps/Shizuku: 0 results;
  for ApkChangedObservers: #356 (Android 14 behaviour) and PR #2437 (comment typos), both unrelated. The file is
  identical on `master` = the pinned commit.
- Confidence: high. A real interleaving under `classic`, and the documented JDK rule is broken. Practical impact
  is medium: it needs an app upgrade (FileObserver thread) at the same moment as a user service being created or
  removed for another app (binder thread).

### F2. `ApkChangedObservers.start`/`stop` are not atomic: a user service record created during a `stop` (or another `start`) loses its APK listener — BUG-SC
- Tests: `tests/FindingApkObserversLostListenerTest.kt` (upstream code); `tests/SetFixedLostListenerTest.kt`,
  `SetFixedOtherDirTest.kt`, `SetFixedDuplicateTest.kt` (the copy without the unlocked iteration and the plain set);
  control `tests/FixedApkObserversTest.kt`. Logs: `out/logs/<test>.{classic,sc,jmm}.log`.
  Write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`FindingApkObserversLostListenerTest`, classic and sc; jmm ends with `p2:[]`):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* start(2, 2): void | |
  | stop(2): void | start(2, 3): void |
  | *after:* state(): `""` | |

  In either order of the two calls, listener 3 stays registered: `p2:[3]`.
- Explanation: `start` is three steps: look up (`get`), insert a new observer if none (`put`, both in `getOrPut`,
  line 22), then `addListener` (line 27). `stop` removes the listener (line 35), and if the observer is then empty
  (`hasListeners()`, line 37) it later removes the folder and stops the watch (lines 42-43). Nothing keeps another
  thread out between these steps. Same folder: thread 2's `getOrPut` returns the existing observer. Thread 1
  removes listener 2, finds the set empty and marks the folder. Thread 2 adds listener 3. Thread 1 removes the
  folder and calls `stopWatching()`. Listener 3 sits on an observer that is stopped and in no registry. This is
  `SetFixedLostListenerTest`'s classic trace. The upstream trace pauses thread 2 inside its `add` instead.
  Two more shapes fail on the copy as well. In `SetFixedOtherDirTest` (sc, jmm), `start` puts a new folder's
  observer before it adds the listener, so a concurrent `stop` of an unrelated listener finds it empty and removes
  it. In `SetFixedDuplicateTest` (all three checkers), two `getOrPut` calls for one folder both see no observer, and
  the second `put` replaces the first. The first listener then stays on an orphan, which FileObserver stops serving
  once it is garbage-collected (FileObserver.java:48-50). With `start`/`stop` atomic (`FixedApkObservers`), the
  scenarios pass under `jmm`. Effect in Shizuku: the new record is not told when its app is upgraded or uninstalled.
  On uninstall, the listener is what removes the record (`record.removeSelf()`, ShizukuUserServiceManager.java:59-61).
  Nothing else does, except a permission revoke (`removeUserServicesForPackage`, ShizukuService.java:418), so a
  daemon user service can outlive its app.
- Contract: no documentation on the class. The evident contract of a listener registry: after `start(apk, l)`
  returns, and until `stop(l)`, `l` is registered for that folder. The map is wrapped in
  `Collections.synchronizedMap`, and the callers run on binder threads and the FileObserver thread, so concurrent
  use is intended. Confidence on the contract: medium-high.
- Hardware: not needed, plain interleavings.
- Upstream: not found (see F1).
- Confidence: high that the interleavings are real (classic on the upstream code and on the copy). The window is
  narrow: a record of the same app must be created during the FileObserver thread's `stop`, or two `start` calls
  must hit one folder at once (the FileObserver thread re-registering after an upgrade while the restarted app binds
  a new user service).

### F3. `ApkChangedObserver`'s listener set is a plain `LinkedHashSet` changed by several threads: a listener is lost, or an empty observer is never removed — BUG-SC
- Tests: `tests/FindingApkObserversListenerSetTest.kt`, `tests/FindingApkObserversDuplicateTest.kt`.
  Write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (`FindingApkObserversListenerSetTest`, the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* start(2, 2): void; start(2, 3): void | |
  | stop(2): void | start(2, 1): void |
  | *after:* stop(3): void; stop(1): void; state(): `p2:[]` | |

  After all listeners were stopped, any order leaves an empty registry, `""`.
- Explanation: `listeners = mutableSetOf()` (ApkChangedObservers.kt:50) is a `LinkedHashSet`. `addListener` (line
  53) and `removeListener` (line 57) change it from any thread, without a lock. In the classic trace, thread 2's
  `add` reads the set's `size` (2) and is paused. Thread 1's `remove` writes `size` 1. Thread 2 writes `size` 3: one
  update is lost. `hasListeners()` (`isNotEmpty()`, line 61) then stays true after the last two listeners are removed.
  The folder is never removed, and its observer keeps its watch with no listener (`p2:[]`). In
  `FindingApkObserversDuplicateTest`, two `add` calls on one set lose one of the two listeners (`p2:[3]`). Under the
  checker, identity hash codes are constant, so the two listeners also share a bucket. The `size` counter and the
  insertion-order list of `LinkedHashMap` are shared by all buckets, so these updates race in a real VM as well.
  `onEvent` copies the set (`ArrayList(listeners)`, line 73) on the FileObserver thread, so it races with these
  writes too (not tested).
- Contract: as F2: a registry used from several threads (FileObserver.java:288-291 asks for synchronisation in
  `onEvent`). `LinkedHashSet` itself is documented as not synchronized.
- Hardware: not needed, plain interleavings.
- Upstream: not found.
- Confidence: high for the race (all three checkers; the `size` lost update needs no hash collision). The impact
  is low: a leaked watch, or a lost listener as in F2.

### F4. `Shizuku.addBinderReceivedListenerSticky` loses the listener when the binder arrives at the same time: it is never called — BUG-SC
- Test: `tests/FindingStickyListenerLostTest.kt`. Logs: `out/logs/FindingStickyListenerLostTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | addSticky(): void | bind(): void |
  | *after:* deliveries(): 0 | |

  `addSticky()` is `Shizuku.addBinderReceivedListenerSticky(listener, handler)`. `bind()` is the server's
  `bindApplication` call on the app's `IShizukuApplication`. `deliveries()` runs what the handler received and
  counts the listener's calls. In either order of the two calls, the listener is called once.
- Explanation: `addBinderReceivedListener` reads the plain static `binderReady` (Shizuku.java:274) before it takes
  the `RECEIVED_LISTENERS` monitor to add the listener (lines 283-285). `scheduleBinderReceivedListeners` posts the
  listeners it finds under that monitor (lines 302-314) and sets `binderReady = true` only after releasing it
  (line 315). Classic trace: thread 2 holds the monitor and walks the (empty) list. Thread 1 reads
  `binderReady == false` and blocks on the monitor. Thread 2 leaves the monitor and sets the flag. Thread 1 adds its
  listener, too late for the walk and too early for the flag. No one calls it until the binder is delivered again
  (Shizuku restarts). `bindApplication` is `oneway` (IShizukuApplication.aidl:5), so it runs on a binder thread of
  the app while the app's main thread registers listeners at startup. The manager does the same in
  `ShizukuManagerProvider.call` (lines 37-63): it registers a sticky listener and waits 5 s on a latch, then returns
  a reply without the binder.
- Contract: Shizuku.java:215, "Add a listener that will be called when binder is received", and lines 253-254 for
  the sticky variant, "Same to addBinderReceivedListener(OnBinderReceivedListener) but only call the listener
  immediately if the binder is already received". A sticky listener is called either at once or when the binder is
  received; here it is called neither way.
- Hardware: not needed, a plain interleaving. The flag is also a plain field, but the SC interleaving already gives
  the outcome.
- Upstream: not found. GitHub issue search in RikkaApps/Shizuku-API for `addBinderReceivedListenerSticky`: 0 results;
  for `OnBinderReceivedListener`: three unrelated items (#1 is about Sui). Shizuku.java last changed on 2023-07-10;
  the race is the same on Shizuku-API `master` (5ab1d6f8).
- Confidence: high. The window is the startup of an app that registers its listener while the binder is being
  delivered.

### F5. `ClientManager.findClient` walks the synchronized client list without its lock: an attached client is not found (CME, NPE, or null) when another client attaches or dies — BUG-SC
- Tests: `tests/FindingClientManagerSkipsClientTest.kt`, `tests/ClientManagerTest.kt`.
  Logs: `out/logs/FindingClientManagerSkipsClientTest.{classic,sc,jmm}.log`, `out/logs/ClientManagerTest.*.log`.
  Write-up: `explanations/F5.md`, `stories/F5.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* attach(2): true; attach(3): true | |
  | find(3): ConcurrentModificationException (classic) / NullPointerException (sc, jmm) | die(2): void |
  | *after:* find(3): 3 | |

  Process 3 is attached all the time, so `find(3)` must return 3. The random test found the same with
  `attach(3) ‖ find(2)` on an empty list: classic and sc report ConcurrentModificationException.
- Explanation: `findClient` iterates `clientRecords` (ClientManager.java:41) without taking the list's lock. The
  death recipient of a client removes it with the list's `remove` (line 74). `addClient` adds with `add` (line 82).
  sc trace: thread 1's iterator has returned record 2. Its second `next()` passes the `modCount` check and reads
  `size` 2. Thread 2's death recipient removes record 2: `ArrayList` shifts record 3 to slot 0 and clears slot 1.
  Thread 1 then reads slot 1, gets `null`, and line 42 throws NullPointerException. Classic finds the change at the
  `modCount` check instead (ArrayList.java:1013). By the same steps, the walk can also end early and return
  `null` (cursor = size after the removal). Every `transactRemote`, the call through which Shizuku apps reach system
  services, checks the caller with `findClient` (Service.java:113, 137). So does `requireClient` (ClientManager.java:
  53-58, "Not an attached client"). A client's call therefore fails spuriously when any other client process
  attaches or dies at that moment. `findClients` (lines 28-38) holds the manager's monitor, not the list's, so it
  races in the same way (not tested).
- Contract: the JDK, `Collections.synchronizedList` (Collections.java:2435-2447, JDK 17): "It is imperative that the
  user manually synchronize on the returned list when traversing it via Iterator … Failure to follow this advice may
  result in non-deterministic behavior." The evident contract of the registry: an attached client is found.
- Hardware: not needed, a plain interleaving.
- Upstream: not found. Issue search for `findClient` in RikkaApps/Shizuku finds only the open PR #2537 (the
  sequential NPE of a second `attachApplication`), which does not touch the iteration. ClientManager.java is
  identical on Shizuku-API `master`.
- Confidence: high (all three checkers; the code path is on every API call). Impact: spurious failures of client
  calls, not a permission bypass. A `null` result is turned into a denial.

## Tool gaps and limitations met
- **TG1: the classic checker cannot replay interleavings in the copies' tests.** `SetFixedOtherDirTest.classic`
  printed 908 "[WARN] Cannot reproduce the interleaving: cannot walk along the given interleaving path in the
  interleaving tree" and then passed. Yet its outcome `""` is reachable by the interleaving above, and `sc`/`jmm`
  report it. `FixedApkObserversTest.classic` printed 139 such warnings and timed out at 120 s.
  `SetFixedLostListenerTest.classic` printed 14 and still failed. The tests on the upstream class printed none.
  The tests with warnings all walk a `HashMap` in `stop()`, whose iterator scans the bucket array in a bounded loop
  (`loop(14 iterations) at HashMap.HashIterator.nextNode(HashMap.java:1601)` in a classic trace). This is probably
  the await-loop pitfall of `GUIDE-RUN3.md` §6 (mall, `ToolGapAwaitLoopTest`). It was not reduced further (budget).
  Effect: a false PASS and a TIMEOUT under `classic`. No finding rests on these two classic results.
- Identity hash codes are constant (0) under the checker (`newNode(0, …)` in the traces), so all listeners of a
  set share one bucket. F3's `size` lost update does not depend on it.
- `[WARN] Failed to get object field offset for field arg$1` in the `FindingStickyListenerLostTest` logs (the
  captured listener of a method reference, `listener::onBinderReceived`). No visible effect: all three checkers
  report the same execution.
- `ClientManagerTest.jmm` reports NoSuchElementException. `hasNext()` reads the new `size` (1), and `next()` then
  reads the old one (0): two plain reads of one field go backwards. JAM21 allows this, but no hardware does
  (addendum B1.2, SPEC-ONLY). It is not a candidate: the same scenario fails under `sc` and `classic` with
  ConcurrentModificationException (F5).

## Notes
- Stubs under `java-src/` (none of them is a class whose behaviour the races depend on):
  `android.os.FileObserver` (records `startWatching`/`stopWatching` in a volatile flag, exposed as `isWatchingStub()`;
  no inotify, no thread); `android.os.Handler` (`post` queues under the handler's monitor, as `MessageQueue` does;
  `runPendingStub()` runs the queue in the calling thread); `android.os.Looper` (one main looper; no test thread is
  a looper thread); `android.os.Binder` (local binder: `transact` calls `onTransact`, `linkToDeath` is a no-op),
  `IBinder`, `IInterface`, `Bundle` (a map), `Parcel`/`ParcelFileDescriptor` (unused members throw),
  `Parcelable`, `RemoteException`; `android.util.Log` (drops messages), `ArraySet`; `android.text.TextUtils`;
  `android.content.ComponentName`, `ServiceConnection`, `Intent`, `pm.PackageManager` (constants);
  `androidx.annotation.NonNull/Nullable/CallSuper/RestrictTo`.
- Test fakes (`tests/ShizukuSupport.kt`): `DyingBinder`, a `Binder` that keeps the death recipients under its own
  monitor and runs them once in `die()` (refusing `linkToDeath` afterwards, like a dead binder);
  `FakeClientApp`; `EmptyConfigManager`; `TestApkListener`.
- Static state: `ApkChangedObservers`' map is a file-level static, and `Shizuku`'s listeners and flag are statics.
  Every test instance resets them in its constructor: `observers.clear()`, and for `Shizuku` the library's own death
  recipient (which clears `binderReady`) and `RECEIVED_LISTENERS.clear()`. The references are read once by
  reflection, outside the scenarios. The test-only copies are instances. The control test passing on the fixed copy
  with the same harness shows that the failures do not come from the harness.
- The `jmm` failures of this repository are all reachable under sequential consistency (each class also fails
  `sc`). No relaxed-memory candidate, so no herd7 or jcstress run.
- `FindingApkObserversDuplicateTest`'s header comment was rewritten after its run (same number of lines, no code
  change) to say that the checkers reach the outcome through the listener set (F3) rather than through `getOrPut`.
  `SetFixedDuplicateTest` shows the `getOrPut` path.
- `upstream/` (the sparse clone and the submodule clone) and `upstream-dl/` (the AARs) were deleted.
  `coordinates.txt` holds the commits and the AAR URLs.
