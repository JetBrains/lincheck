# LSPosed/LSPosed — github:LSPosed/LSPosed@df74d83eb03a44cc6ad268841ac2ada28d077c77

JDK 17. LSPosed is an Android framework (a Magisk module that loads into Zygote, a root daemon and a manager app).
It publishes no JVM artifact of its own code.
The pinned commit is still the head of `master` on 2026-12-12 (committed 2024-01-07).
The repository is not archived, but development has moved to the successor fork JingMatrix/LSPosed, now
JingMatrix/Vector.
Four upstream files are copied unmodified (equal sha1) under `java-src/`:
`core/.../org/lsposed/lspd/impl/LSPosedRemotePreferences.java`, `core/.../de/robv/android/xposed/XposedBridge.java`,
`daemon/.../org/lsposed/lspd/service/LSPInjectedModuleService.java` and `daemon/.../LSPModuleService.java`.
They were compiled with `bin/hunt-javac`, together with the Android stubs and the one fake listed under Notes.
12 `hunt-*` calls were used: 2 `hunt-javac`, 3 `hunt-compile` and 7 `hunt-run-class`. One of the run-class calls
crashed on a wrong class name (Notes). There was no `hunt-fetch`, no jcstress and no herd: all findings are plain
interleavings.

## Scope
The JVM code of the repository is 230 Java files (`upstream-files.txt`, no Kotlin). 104 of them are in `hiddenapi/`:
102 compile-only stubs of hidden Android APIs and a two-file bridge. The rest sits in `core` (50 files: the Xposed
API implementation loaded into every hooked process), `daemon` (21: the root daemon that serves modules, hooked
processes and the manager over Binder), `app` (49: the manager UI), `magisk-loader` (5) and `services` (1).
The survey grep of `GUIDE-RUN3.md` §2 matched 42 files: 16 in core, 13 in daemon, 12 in app and 1 in magisk-loader.
A second grep looked for threads, executors, handlers, `runOnUiThread` and `ThreadLocal` (24 files outside `hiddenapi`).
I checked every match (several app matches are only `notifyDataSetChanged` calls). Hooking itself (the hook registry, the callback snapshots, resource hooks) is native code
(`HookBridge`, `ResourcesHook`, LSPlant). Most Java coordination is `synchronized` around Android state, or a
`ConcurrentHashMap` used as a plain registry. Nothing uses relaxed accesses (`lazySet`, `VarHandle`, `Unsafe`,
`setRelease`): the grep for them matched only the Gson setters `setReleases` and `setReleaseAssets` of the manager's
repository model.

Two pieces implement their own coordination and can be built without an Android runtime. Both were tested, as
four structures:

- **Remote preferences** (the modern API's way to share preferences between a module app and the processes it
  hooks). This is the one cross-process replication protocol of the repository, with code on both sides:
  - `org.lsposed.lspd.impl.LSPosedRemotePreferences` (core): the hooked process's read-only copy of one group. It
    is a `ConcurrentHashMap`, filled by the constructor from the daemon's reply and changed by a `synchronized`
    binder callback (`onUpdate`, a `oneway` AIDL call).
  - `org.lsposed.lspd.service.LSPInjectedModuleService` (daemon): it answers `requestRemotePreferences` (a
    snapshot, then the callback is subscribed) and sends the changes (`onUpdateRemotePreferences`).
  - `org.lsposed.lspd.service.LSPModuleService.updateRemotePreferences` (daemon): the module app's commit. It
    stores the change in `ConfigManager`, then sends it.

  The client is tested against a fake daemon whose steps are atomic, so a failure can only come from the client.
  The daemon side is tested on the upstream `LSPInjectedModuleService` and `LSPModuleService`. It uses a fake
  `ConfigManager` that keeps upstream's in-memory preference cache (a `ConcurrentHashMap` per group, replaced
  through `compute`) but leaves out SQLite.
- `de.robv.android.xposed.XposedBridge.CopyOnWriteSortedSet` (core): the copy-on-write set of layout-hook callbacks
  (`XResources.hookLayout`/`unhookLayout`, read by `getLayout`). Writers hold the monitor and publish a new sorted
  array through a `volatile` field; readers take the array without a lock.

Left out (reasons in the inventory): `ConfigManager` itself (SQLite, a `HandlerThread`, system services),
`XSharedPreferences` (java.nio `WatchService`, a watcher thread and a loader thread started inside the class,
Android service client), `XResources` (it extends `Resources` through a natively built superclass),
`LSPNotificationManager` (Android notifications), and the manager app's classes (Android UI, `PackageManager`,
OkHttp). Two of them carry a suspected race that was not tested: `XSharedPreferences`' watcher thread and
`LSPNotificationManager`'s id counter. The repository holds no vendored copy of a structure from the earlier runs
(JCTools, Agrona, Disruptor, ConcurrentLinkedHashMap).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.lsposed.lspd.impl.LSPosedRemotePreferences` (core) | cache (replicated read-only view) | `ConcurrentHashMap mMap`; the constructor calls `requestRemotePreferences(group, callback)` and then `putAll`s the reply (lines 50-55); the `oneway` callback `onUpdate` is `synchronized` on the Stub and applies deletes, then puts, then notifies listeners under `synchronized (mListeners)` (lines 26-48) | `tests/FindingRemotePrefsOpenOverwriteTest.kt` (F1) |
| `org.lsposed.lspd.service.LSPInjectedModuleService` (daemon) | registry (subscribers) | `ConcurrentHashMap` group → `ConcurrentHashMap.newKeySet()` of callbacks; `requestRemotePreferences` snapshots (line 41) before it subscribes (lines 43-44); `onUpdateRemotePreferences` walks the set (lines 79-90); death recipient removes | `tests/FindingDaemonPrefsLostUpdateTest.kt` (F2), `tests/FindingDaemonPrefsReorderTest.kt` |
| `org.lsposed.lspd.service.LSPModuleService` (daemon) | other (store, then notify) | `updateRemotePreferences`: `ConfigManager.updateModulePrefs` then `onUpdateRemotePreferences`, no common lock (lines 219-224); static `uidSet` (contains, then add, in `uidStarts`) and `Collections.synchronizedMap(WeakHashMap)` `serviceMap.computeIfAbsent` | `tests/FindingDaemonPrefsReorderTest.kt` (F3), `tests/FindingDaemonPrefsLostUpdateTest.kt`; `uidStarts`: no, its only effect is a duplicate `sendBinder` |
| `de.robv.android.xposed.XposedBridge.CopyOnWriteSortedSet` (core) | listeners (layout-hook callbacks) | `synchronized` `add`/`remove`/`clear` copy, sort and publish through `volatile Object[] elements`; `getSnapshot()` reads it without a lock (XposedBridge.java:334-384) | `tests/CopyOnWriteSortedSetTest.kt` |
| `org.lsposed.lspd.service.ConfigManager` (daemon) | cache | `ConcurrentHashMap`s `cachedScope`/`cachedModule`/`cachedConfig`; `synchronized` cache rebuilds on a `HandlerThread` with timestamps under `synchronized (cacheHandler)`; `getInstance()` is an unsynchronized lazy init (lines 321-337) | no: SQLite, `HandlerThread`, PackageService/UserService binders; `getInstance()` is first called on the main thread before the services are published (ServiceManager.java:138); its preference cache is reproduced in the fake |
| `de.robv.android.xposed.XSharedPreferences` (core) | cache + listeners | `synchronized (this)` with `wait()`/`notifyAll()` against a loader thread started per load (lines 314-371, 402-409); static `HashMap sWatcherKeyInstances` under its monitor; the watcher daemon thread reads `sWatcherKeyInstances.get(key)` and iterates `mListeners.keySet()` (plain `HashMap`) without any lock (lines 113-115), while `register`/`unregister` change them under the prefs' monitor | no: java.nio `WatchService`, threads started inside the class, `SELinuxHelper`/`ApplicationServiceClient`, `XmlUtils`. Suspected, not tested: ConcurrentModificationException or a missed listener on the watcher thread when a listener is (un)registered during a file event |
| `android.content.res.XResources` (core) | registry + cache | static `SparseArray`/`HashMap` registries, each under its own monitor; replacement bitmask set under a lock (lines 586-593) and read without one (lines 617, 621), documented "false positives are accepted"; layout callbacks in `CopyOnWriteSortedSet` | no: extends `Resources` through a natively built dummy superclass; a stale 0 bit only misses a replacement that is being set at the same time |
| `de.robv.android.xposed.XposedHelpers` additional fields (core) | map | static `WeakHashMap` → per-object `HashMap`, two-level `synchronized` (lines 1612-1680) | no: static state; every access under a monitor |
| `de.robv.android.xposed.XposedHelpers` member caches and `sMethodDepth` (core) | cache / registry | static `ConcurrentHashMap.computeIfAbsent` of `Optional<Member>` (lines 238, 460, 532, 713, 761); `HashMap` of `ThreadLocal<AtomicInteger>` under its monitor (lines 1810-1824) | no: delegation to `ConcurrentHashMap`; thread-local counters |
| `de.robv.android.xposed.XposedInit` (core) | lazy init | `AtomicBoolean resourceInit` CAS guards `hookResources` (line 73): a second caller returns before the first has finished; `loadedModules` `ConcurrentHashMap` put, then remove on failure | no: native resource hooks, Android |
| `de.robv.android.xposed.XposedBridge` (`initXResources`, callback sets) (core) | lazy init / listeners | `volatile dummyClassLoader` checked, then initialised without a lock (lines 84-130); `CopyOnWriteArraySet`s of load-package callbacks, added under their own monitor | no: native/Android, run once at start-up; delegation |
| `de.robv.android.xposed.callbacks.XCallback.Param` (core) | lazy init | `synchronized getExtra()` creates the `Bundle` once | no: evidently correct |
| `org.lsposed.lspd.impl.LSPosedContext` (core) | registry | static `ConcurrentHashMap.newKeySet()` of modules; `mRemotePrefs.computeIfAbsent` creates `LSPosedRemotePreferences` (lines 302-311) | no: delegation; what it creates is F1 |
| `org.lsposed.lspd.hooker.LoadedApkCreateCLHooker`, `org.lsposed.lspd.core.ApplicationServiceClient`, `org.lsposed.lspd.impl.utils.LSPosedDexParser` (core) | registry / lazy init / other | static `ConcurrentHashMap` key set of `LoadedApk`s; `synchronized static Init`; `synchronized` `close`/`visitDefinedClasses` over a native parser | no: Android hooks, binder, native code |
| `org.lsposed.lspd.service.LSPApplicationService` (daemon) | registry | static `ConcurrentHashMap` (uid, pid) → `ProcessInfo`; put in the constructor, `remove(key, value)` in `binderDied` | no: delegation; binder death |
| `org.lsposed.lspd.service.LSPNotificationManager` (daemon) | id generator | `notificationIds.computeIfAbsent(idKey, key -> previousNotificationId++)`: a static `ConcurrentHashMap` with a plain static `int` counter (line 221); static lazy `notificationManager` | no: Android notifications, `FakeContext`, resources. Suspected, not tested: two new keys in different bins increment the counter at once and get the same id; notifications with the same tag (same module, other user or channel) then replace each other |
| `org.lsposed.lspd.service.LogcatService.LogLRU` (daemon) | cache (LRU of log files) | `LinkedHashMap` with `synchronized removeEldestEntry`; puts under `synchronized (verboseLogs/moduleLogs)` | no: every access under the map's monitor; native logcat thread, files |
| `org.lsposed.lspd.service.BridgeService`, `ServiceManager.BinderProxy` (daemon) | lazy init | `synchronized static sendToBridge` on the main looper; `synchronized (this)` lazy `mReal` | no: binder, `Looper`, reflection on system singletons |
| `org.lsposed.lspd.service.PackageService.uninstallPackage`, `Dex2OatService` (daemon) | future / other | `CountDownLatch` + `boolean[]` written by an `IntentSender` callback; `synchronized onEvent` of a `FileObserver` | no: `PackageInstaller`, `FileObserver`, native dex2oat; the latch orders the write before the read |
| `org.lsposed.lspd.util.ParasiticManagerHooker` (magisk-loader) | cache | `synchronized static getManagerPkgInfo`; static `ConcurrentHashMap`s of saved `Bundle`s | no: Android activity hooks |
| `org.lsposed.manager.repo.RepoLoader` (app) | cache + listeners | `synchronized` loaders; plain `repoLoaded`, `onlineModules`, `latestVersion` read by the UI without a lock; `onlineModules.replace` on an OkHttp thread (line 278); `updateLatestVersion` sets `repoLoaded = true` and notifies before `onlineModules = modules` (lines 149-150) | no: needs the `App` application, `Resources`, OkHttp, Gson and files |
| `org.lsposed.manager.util.ModuleUtil`, `org.lsposed.manager.adapters.AppHelper` (app) | registry / cache | `synchronized` reload and getters around `PackageManager` results; plain `modulesLoaded`; `ConcurrentHashMap` listeners and labels | no: `PackageManager`, Android app |
| `org.lsposed.manager.adapters.ScopeAdapter`, fragments (app) | other | nested `synchronized` on temporary lists in a loading task, `runOnUiThread` | no: UI |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, `sc` only if `jmm` does not pass, and `classic` only if
`sc` does not pass either. Custom scenarios run 5000 invocations each. The finding tests raise the classic checker's
loop settings (`loopBound = 300`, `loopIterationsBeforeThreadSwitch = 100`, TG1). `CopyOnWriteSortedSetTest` runs
8 random scenarios × 1000 invocations (2 threads × 3 operations, 2 before, 1 after) plus one custom scenario.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingRemotePrefsOpenOverwriteTest | org.lsposed.lspd.impl.LSPosedRemotePreferences | init commit(0); open() ‖ commit(1); post read() | FAIL: read() = 0 | FAIL: 0 | FAIL: 0 | BUG-SC (F1) |
| org.lsposed.lspd.service.FindingDaemonPrefsLostUpdateTest | org.lsposed.lspd.service.LSPInjectedModuleService (+ LSPModuleService) | init commit(0); open() ‖ commit(1); post view() | FAIL: view() = 0 | FAIL: 0 | TIMEOUT (120 s) | BUG-SC (F2) |
| org.lsposed.lspd.service.FindingDaemonPrefsReorderTest | org.lsposed.lspd.service.LSPModuleService (+ LSPInjectedModuleService) | init commit(0), open(); commit(1) ‖ commit(2); post stored(), view() | FAIL: stored 1, view 2 | FAIL: stored 2, view 1 | FAIL: stored 2, view 1 | BUG-SC (F3) |
| CopyOnWriteSortedSetTest | de.robv.android.xposed.XposedBridge.CopyOnWriteSortedSet | add/remove(e ∈ 2..4), clear, snapshot, snapshotCopy | not run | not run | PASS (9 scenarios, 108 invocations, exhausted in 9 of 9) | NO-FINDING |

## Findings

All three findings break one promise. The LSPosed wiki page "Develop Xposed Modules Using Modern Xposed API"
compares the content-sharing APIs, and for "Remote Preferences" it marks "Change Listener" with ✅ (storage: "LSPosed
database"). Item 7 of the page says a module can "share SharedPreferences or blob file across your module and hooked
app". libxposed's `XposedInterface.getRemotePreferences` adds: "Gets remote preferences stored in Xposed framework.
Note that those are read-only in hooked apps." So a hooked process must end up with what the module app committed,
and must hear about later commits. In each finding, a hooked process keeps a value that differs from the daemon's
database until the next commit of that key, and no listener is called for the lost change.

### F1. `LSPosedRemotePreferences`' constructor copies the daemon's reply after the daemon has subscribed it: a change delivered in between is overwritten with the older value — BUG-SC
- Test: `tests/FindingRemotePrefsOpenOverwriteTest.kt` with the fake `AtomicFakeDaemon` (`tests/LsposedSupport.kt`).
  Logs: `out/logs/FindingRemotePrefsOpenOverwriteTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* commit(0): void | |
  | open(): void | commit(1): void |
  | *after:* read(): 0 | |

  Sequentially, `read()` returns 1 in either order.
- Explanation: `callback` is a field (`LSPosedRemotePreferences.java:26-48`), and the constructor hands it to the
  daemon in `service.requestRemotePreferences(group, callback)` (line 51). The daemon subscribes it before it
  replies (`LSPInjectedModuleService.java:43-44`, then line 51). Only then does the constructor run
  `mMap.putAll(reply map)` (line 53). From the moment of subscription, a commit of the module app on another daemon
  thread sends its change (`LSPModuleService.java:221` → `LSPInjectedModuleService.java:84`). The call is a
  `oneway` call (`IRemotePreferenceCallback.aidl:4`), so a binder thread of the hooked process runs `onUpdate`,
  which puts the new value (line 39). That can happen while the constructor's thread is still waiting for the reply
  or unparcelling it. Line 53 then writes the snapshot's older value over it. `onUpdate` is `synchronized` on the
  Stub, but the constructor does not take that monitor. The classic trace switches to thread 2 inside line 53's
  `putAll`, before the key is written: thread 2 stores 1 and runs `onUpdate` (puts `a=1`, no listeners yet), and
  thread 1 then puts `a=0`. The fake daemon does each request and each commit in one `synchronized` step, so the
  daemon side cannot lose the change in this test. A delete is lost the same way: the key comes back from the
  snapshot.
- Contract: see above (wiki: Remote Preferences, "Change Listener ✅"; libxposed `getRemotePreferences`).
- Hardware: not needed, a plain interleaving.
- Upstream: not found. GitHub issue search in LSPosed/LSPosed for "remote preferences"/"RemotePreferences" finds
  #2778 and its fix #2794 (no listener calls at all in system_server: a different cause) and nothing else
  related. `master` is the pinned commit. The successor fork JingMatrix/Vector (master, pushed 2026-12-07) has the
  same order in `xposed/.../VectorRemotePreferences.kt:73-82` (`requestRemotePreferences(group, callback)`, then
  `map.putAll(initialMap)`).
- Confidence: high for the race. All three checkers fail with an explicit trace, and the class is the unmodified
  upstream file. The window opens at the daemon's subscription and closes when the app's thread runs line 53, after
  a reply transfer and an unparcel of the whole group. It needs a commit in the module app while a hooked process
  opens the group, typically at the start of that process. A fix: run lines 51-54 inside `synchronized (callback)`.
  An early `onUpdate` then waits and is applied after the snapshot.

### F2. `LSPInjectedModuleService.requestRemotePreferences` snapshots the group before it subscribes the hooked process: a commit in between is neither in the snapshot nor sent — BUG-SC
- Test: `tests/FindingDaemonPrefsLostUpdateTest.kt` (package `org.lsposed.lspd.service`), with
  `DaemonFixture`/`RecordingSubscriber` (`tests/DaemonSupport.kt`) and the `ConfigManager` fake.
  Logs: `out/logs/org.lsposed.lspd.service.FindingDaemonPrefsLostUpdateTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`classic` and `sc`; `jmm` timed out):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* commit(0): void | |
  | open(): void | commit(1): void |
  | *after:* view(): 0 | |

  `open()` is `requestRemotePreferences("g", subscriber)`. `commit(v)` is the upstream
  `LSPModuleService.updateRemotePreferences("g", {put: {a: v}})`. `view()` applies to the reply's map every change
  the subscriber was sent, in order. Sequentially it is 1 in either order.
- Explanation: `requestRemotePreferences` puts `ConfigManager.getModulePrefs(...)` into the reply at
  `LSPInjectedModuleService.java:41` and subscribes the callback at lines 43-44. A commit runs on another daemon
  binder thread. It installs a new map of the group (`LSPModuleService.java:220` → `ConfigManager.java:477-504`,
  `ConcurrentHashMap.compute`). It then calls `onUpdateRemotePreferences` (line 221), which sends the change to the
  callbacks in the group's set *at that moment* (lines 80-84). The classic trace: thread 1 takes the snapshot
  `{a=0}`, and `computeIfAbsent` creates the empty set (line 43). Thread 2 installs `{a=1}`, finds the empty set
  (line 80) and sends nothing (line 82). Thread 1 then adds the callback (line 44) and returns `{a=0}`. The
  subscriber applies the snapshot and every change in order, so the client side cannot lose anything here: the
  change is lost by the daemon. This is independent of F1 and needs only a commit inside the few statements
  between lines 41 and 44.
- Contract: as above.
- Hardware: not needed.
- Upstream: not found (same search as F1). JingMatrix/Vector `daemon/.../ipc/InjectedModuleService.kt:47-58` keeps
  the order: snapshot (lines 49-50), then subscribe (lines 52-56).
- Confidence: medium. `LSPInjectedModuleService` and `LSPModuleService` are the unmodified upstream files and
  the interleaving is explicit. The store is a fake: upstream's in-memory logic without SQLite. The window is short
  (lines 41-44) and needs a commit of the module app while a hooked process opens the group. A fix: subscribe
  before taking the snapshot. A change that is then both in the snapshot and sent is harmless once the client
  applies changes after the snapshot (F1's fix).

### F3. `LSPModuleService.updateRemotePreferences` stores and sends a commit without a lock: two concurrent commits can be stored in one order and sent in the other — BUG-SC
- Test: `tests/FindingDaemonPrefsReorderTest.kt` (package `org.lsposed.lspd.service`), with `tests/DaemonSupport.kt`.
  Logs: `out/logs/org.lsposed.lspd.service.FindingDaemonPrefsReorderTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* commit(0): void, open(): void | |
  | commit(1): void | commit(2): void |
  | *after:* stored(): 1 (classic) / 2 (sc, jmm); view(): 2 (classic) / 1 (sc, jmm) | |

  `stored()` is the daemon's value (what every process that opens the group from now on gets). `view()` is what
  the subscribed hooked process can know. Sequentially the two are equal: both 2, or both 1.
- Explanation: `updateRemotePreferences` runs `ConfigManager.updateModulePrefs(...)` (`LSPModuleService.java:220`)
  and then `onUpdateRemotePreferences(group, diff)` (line 221). Nothing holds a lock across the two lines. The
  stores are ordered by `ConcurrentHashMap.compute` on the group (`ConfigManager.java:477`). The sends are ordered
  by the moment each thread reaches `callback.onUpdate` (`LSPInjectedModuleService.java:84`), and the binder driver
  delivers `oneway` calls to one callback in that order. The classic trace: thread 2 stores 2, takes the callback
  from the set's iterator (line 82) and is preempted. Thread 1 stores 1 and sends 1. Thread 2 then sends 2. The
  daemon holds 1 and the hooked process 2.
  Concurrent commits come from a module app that calls libxposed's `RemotePreferences.Editor.commit()` from two
  threads (it makes the binder call in the calling thread), or a `commit()` next to an `apply()` (`apply()` uses one
  background thread). Two `apply()` calls alone are sent one after the other.
- Contract: as above. The daemon's database is the shared copy ("Storage Location: LSPosed database").
- Hardware: not needed.
- Upstream: not found (same search). Not checked in JingMatrix/Vector.
- Confidence: medium. The race is explicit in the unmodified `LSPModuleService`, but it needs two commits to the
  same group at once from the module app, which is uncommon usage. A fix: one lock per group around lines 220-221.

## Tool gaps and limitations met
- **TG1: the classic checker cannot replay interleavings when operations walk `HashMap`s** (the known open part of
  L24 (b); shizuku TG1; the loop pitfalls of `GUIDE-RUN3.md` §6). The first run of
  `FindingRemotePrefsOpenOverwriteTest` used the default loop settings. Its `classic` printed 1833 "[WARN] Cannot
  reproduce the interleaving: cannot walk along the given interleaving path in the interleaving tree" and timed out
  at 120 s. `jmm` and `sc` failed with `read() = 0`, as in the final run. The operations copy and iterate
  `HashMap`s of 16 buckets (`new HashMap(map)`, `putAll`), so a loop passes 10 iterations. With
  `loopIterationsBeforeThreadSwitch = 100` and `loopBound = 300`, the re-run's `classic` failed in 16 s with no
  warning. The first run's logs were overwritten by the re-run. Not reduced to a new reproducer: it is a known open
  defect.
- `jmm` of `FindingDaemonPrefsLostUpdateTest` timed out at 120 s (slow exploration of the event-structure checker,
  L26). An earlier version of the same test failed under `jmm` in 89 s with the same outcome (Notes). In that
  version the commit operation called `ConfigManager.updateModulePrefs` and `onUpdateRemotePreferences` itself
  instead of the upstream `LSPModuleService.updateRemotePreferences`. `sc` and `classic` fail, so the verdict does
  not depend on `jmm`.
- "[WARN] Failed to get object field offset for field arg$1" in the daemon tests' logs. It is the lambda that
  captures `groupCallbacks` and `callback` (`LSPInjectedModuleService.java:46`), as in shizuku. No visible effect.
- `CopyOnWriteSortedSetTest.jmm` explored few executions per scenario (108 in total, at least 4 per scenario,
  exhausted everywhere). That is expected: every operation is one monitor section or one volatile read.

## Notes
- Stubs under `java-src/` (no tested race depends on their behaviour):
  - `android.os`: `Binder` (local binder; `linkToDeath` is a no-op, as for a local object; `getCallingUid()`
    returns 0), `IBinder`, `IInterface`, `RemoteException`, `Bundle` (a `HashMap` with `containsKey`,
    `putSerializable`, `getSerializable`, `putBinder`, `size`), `ParcelFileDescriptor`, and `Build` (constants).
  - `android.util`: `Log` (drops messages), `ArraySet` and `ArrayMap` (a `HashSet` and a `HashMap`; the code only
    adds to them, iterates them and passes them on).
  - `android.content`: `SharedPreferences` (the interface), `IContentProvider`, `AttributionSource`; `res.Resources`
    and `res.TypedArray`; `android.app.ActivityThread`.
  - `androidx.annotation.Nullable`/`NonNull`.
  - The AIDL interfaces `IRemotePreferenceCallback`, `ILSPInjectedModuleService` and libxposed's
    `IXposedService`/`IXposedScopeCallback`. Their `Stub`s are local binders, so a call runs in the calling thread.
    For the `oneway` `onUpdate`, the calling thread plays the hooked process's binder thread that runs the
    transaction.
  - The models `Module`, `PreLoadedApk` and `Application` (fields only). `org.lsposed.daemon.BuildConfig`,
    `PackageService` and `LSPModuleService.FILES_DIR` are constants.
  - Compile-only stubs that throw if called: `ConfigFileManager`, `ActivityManagerService`, `LSPNotificationManager`,
    `LSPosedBridge`, `LSPosedHookCallback`, `HookBridge`, `ResourcesHook`, `XC_MethodHook`, `XC_LoadPackage`,
    `XC_InitPackageResources`, `XposedHelpers`, `XposedInit`, libxposed's `XposedInterface`. Only
    `XposedBridge.<clinit>`, which uses JDK classes alone, runs in `CopyOnWriteSortedSetTest`.
- The one fake with behaviour: `org.lsposed.lspd.service.ConfigManager`. Its `updateModulePrefs` (upstream lines
  475-505), `getModulePrefs` (515-518) and `deleteModulePrefs` (509-512) keep the upstream in-memory logic: a
  `ConcurrentHashMap` per (module, user), and `compute` on the group that installs a fresh `HashMap` copy. SQLite,
  the transaction and the size check are left out, and `fetchModuleConfig` returns an empty map. The key is a string
  `module:user` instead of `android.util.Pair`. Every test instance gets its own manager (`resetForTest()` in
  `DaemonFixture`'s constructor). Upstream's `getInstance()` is a lazily created singleton.
- Test fakes: `AtomicFakeDaemon` (`tests/LsposedSupport.kt`) is the client test's daemon. Its request and commit
  are each one `synchronized` step, and it copies maps into `Bundle`s as parcelling would. `RecordingSubscriber`
  and `DaemonFixture` (`tests/DaemonSupport.kt`) drive the daemon tests.
- Runs: `FindingRemotePrefsOpenOverwriteTest` ran twice. The first run used the default loop settings: `jmm` FAIL,
  `sc` FAIL, `classic` TIMEOUT (TG1). The second ran with the raised settings. `FindingDaemonPrefsLostUpdateTest`
  was first run under its simple name and crashed with ClassNotFoundException: it lives in package
  `org.lsposed.lspd.service`. Those three logs are `out/logs/FindingDaemonPrefsLostUpdateTest.*.log`. Its next run
  (FQN) used an earlier version whose `commit` replicated `LSPModuleService.java:220-221` by hand: `jmm` FAIL (89 s),
  `sc` FAIL, `classic` FAIL, all with `view() = 0`. Then `LSPModuleService.java` was compiled in, the test switched
  to the upstream method, and the final run gave the table above. The earlier run's logs were overwritten. The
  second `hunt-javac` only added files: the classes the first two tests use were rebuilt from the same sources, and
  `Bundle` gained `putBinder`.
- Not reported: `LSPosedRemotePreferences.onUpdate` applies a change one key at a time, so a concurrent `getAll()`
  or two reads can see half of a commit. libxposed's own `RemotePreferences` replaces its map at once, but no
  documentation promises a reader of the hooked side an atomic view, so this was not tested.
- `upstream/` (the sparse clone) was deleted after the work; `upstream-files.txt` lists the JVM files of the commit.
