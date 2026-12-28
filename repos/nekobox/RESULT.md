# MatsuriDayo/NekoBoxForAndroid — github:MatsuriDayo/NekoBoxForAndroid@5768494d8ae3c74a057bb6d46c0f8dc071b0d821 (app sources, not published)

JDK 17. kotlinx-coroutines-core-jvm 1.7.3 from the kit's Lincheck classpath (the app pins kotlinx-coroutines-android
1.6.4, `app/build.gradle.kts:45`). 15 of the 18 `hunt-*` calls used (list under Notes), no jcstress run.
Two structures tested, four candidates (three `BUG-SC`, one `BUG-JMM-WEAK`), two tool gaps (one with a reproducer).

## Scope
NekoBox is an Android VPN/proxy client. The proxy core is Go (sing-box, via gomobile `libcore`), shipped as a native
library; the JVM code is the app module: 186 Kotlin/Java files under `app/src/main/java` plus
`buildSrc/src/main/kotlin/Helpers.kt` (`upstream-files.txt`, downloaded with GET requests from
raw.githubusercontent.com at the pinned commit into `upstream/`, deleted at the end). The grep of `GUIDE-RUN3.md` §2
(`synchronized|Atomic|Volatile|Mutex|ConcurrentHashMap|actor|Channel|ReentrantLock|FileLock|GlobalScope|Executors`)
matched 21 production files; the inventory below lists every coordination point found in them and in their callers.

Chosen, because both are shared between threads that the app really runs at the same time and both can be run
without Android:

- `io.nekohasekai.sagernet.utils.PackageCache` (verbatim copy in `kotlin-src/`): the process-wide cache of installed
  apps. A coroutine on `Dispatchers.Default` loads it at process start (`SagerNet.kt:75-78`), a broadcast receiver
  reloads it on the main thread (`PackageCache.kt:30-33`, `Utils.kt:115-127`), and the Go core reads it from its own
  threads through `NativeInterface.packageNameByUid`/`uidByPackageName` (`NativeInterface.kt:50-68`). It uses an
  `AtomicBoolean` once-flag and a kotlinx `Mutex(true)` latch, which shows it is meant to be thread-safe.
- `io.nekohasekai.sagernet.bg.proto.TrafficLooper` (verbatim copy, with `TrafficUpdater`): the per-session traffic
  accounting. Each selector callback of the core runs `selectMain` in a new coroutine on `Dispatchers.Default`
  (`NativeInterface.kt:84-97`), concurrently with the looper's own coroutine.

Left out (details in the inventory): the binder callback map and the service state machine (main thread plus AIDL
binder threads; about 30 Android/AIDL stubs and `Dispatchers.Main.immediate`), `ProxyInstance.looper` and the
selector callback's `data.proxy!!` (need the native core; both races are fixed in the fork hawkff/NekoBox, PR #114),
`DefaultNetworkListener` (an actor serialises all its state), `GuardedProcessPool` (real processes,
`withTimeoutOrNull`), listener lists (copied under `synchronized`, trivially correct), and UI-only atomics.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `io.nekohasekai.sagernet.utils.PackageCache` | cache | `AtomicBoolean` once-flag + kotlinx `Mutex(true)` latch + plain `lateinit` static maps swapped by reference + plain `HashMap` cleared and refilled in place | `tests/FindingPackageCacheEarlyReturnTest.kt`, `tests/FindingPackageCacheReloadTest.kt`, `tests/FindingPackageCacheMapPublicationTest.kt` |
| `io.nekohasekai.sagernet.bg.proto.TrafficLooper` | state machine | plain fields (`selectorNowId`, `selectorNowFakeTag`, items' `tag`/`ignore`) and plain `LinkedHashMap`s, written from `Dispatchers.Default` coroutines | `tests/FindingTrafficLooperLostSelectTest.kt` |
| `io.nekohasekai.sagernet.bg.proto.TrafficUpdater` | counter | plain fields, used by the looper coroutine; `tag`/`ignore` also written by `selectMain` | no: tested through `TrafficLooper` (F3) |
| `io.nekohasekai.sagernet.bg.BaseService.Binder` | registry | plain `LinkedHashMap` `callbackIdMap` written by binder threads (`BaseService.kt:100-116, 137-140`), read by the looper on `Dispatchers.Default`; `RemoteCallbackList`; kotlinx `Mutex` around `broadcast` | no: needs AIDL, `RemoteCallbackList` and `Dispatchers.Main.immediate` (about 30 Android stubs) |
| `io.nekohasekai.sagernet.bg.BaseService.Data` | state machine | plain fields, main thread | no: confined to the main thread |
| `io.nekohasekai.sagernet.bg.proto.ProxyInstance` | lazy init | plain `looper` field set in a `Dispatchers.Default` coroutine (`ProxyInstance.kt:52-55`), read in `close()` under `runBlocking` (`:60-63`) | no: needs the native box core; the launch/close race is fixed in fork hawkff/NekoBox PR #114 |
| `moe.matsuri.nb4a.NativeInterface` | other | callbacks from Go threads; `data.proxy!!` in a `Dispatchers.Default` coroutine (`NativeInterface.kt:91-92`) | no: needs `libcore`; the NPE race after stop is fixed in fork hawkff/NekoBox PR #114 |
| `io.nekohasekai.sagernet.utils.DefaultNetworkListener` | event bus | kotlinx `actor` on `Dispatchers.Unconfined` (`DefaultNetworkListener.kt:34`) serialises all state | no: the actor serialises everything; needs `ConnectivityManager` |
| `io.nekohasekai.sagernet.bg.GuardedProcessPool` | pool | coroutines + `Channel` + real `Process`es + `withTimeoutOrNull` | no: starts processes; a finite `withTimeoutOrNull` hangs the checkers (`GUIDE-RUN3.md` §6) |
| `io.nekohasekai.sagernet.database.GroupManager` | listeners | list copied under `synchronized` | no: trivially correct |
| `io.nekohasekai.sagernet.database.ProfileManager` | listeners | two lists copied under `synchronized` | no: trivially correct |
| `io.nekohasekai.sagernet.database.preference.RoomPreferenceDataStore` | listeners | set copied under `synchronized` | no: trivially correct |
| `io.nekohasekai.sagernet.group.GroupUpdater` | registry | `Collections.synchronizedSet`/`synchronizedMap`, `AtomicInteger` progress, fixed thread pool for DNS lookups | no: needs Room and the network |
| `io.nekohasekai.sagernet.bg.ServiceNotification` | other | kotlinx `Mutex` around a notification builder | no: Android notification API |
| `io.nekohasekai.sagernet.database.DataStore` | registry | `@Volatile serviceState`; plain static `vpnService`/`baseService` | no: single-reference publication of framework objects |
| `io.nekohasekai.sagernet.SagerNet` | other | plain static `underlyingNetwork`, read from core threads | no: single-reference write of a framework object |
| `io.nekohasekai.sagernet.ui.ConfigurationFragment` | counter | `AtomicInteger`, `ConcurrentHashMap.newKeySet()`, kotlinx `Mutex` (URL-test dialog) | no: UI |
| `io.nekohasekai.sagernet.ui.ScannerActivity` | counter | `AtomicBoolean`, `AtomicInteger` | no: UI |
| `io.nekohasekai.sagernet.ui.AssetsActivity` | counter | `AtomicInteger` | no: UI |
| `io.nekohasekai.sagernet.database.SagerDatabase` (also `PublicDatabase`, `moe.matsuri.nb4a.TempDatabase`) | scheduler | Room query executor `GlobalScope.launch { it.run() }` | no: Room |
| `moe.matsuri.nb4a.utils.JavaUtil` | lock | `FileChannel.tryLock` | no: file lock between processes |
| `moe.matsuri.nb4a.net.LocalResolverImpl` | future | `runBlocking` + `CancellationSignal` over Android `DnsResolver` callbacks | no: Android `DnsResolver` |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingPackageCacheEarlyReturnTest` | `io.nekohasekai.sagernet.utils.PackageCache` | `uidByPackageName("pkg.a")` ‖ `register()`; post `uidByPackageName` | FAIL (57 s) | FAIL (40 s) | FAIL (37 s) | BUG-SC (F1) |
| `FindingPackageCacheReloadTest` | `io.nekohasekai.sagernet.utils.PackageCache` | init `register()`; `reload()` via the receiver ‖ `packageNameByUid(10002)`; post `packageNameByUid` | FAIL (17 s; re-run 46 s) | FAIL (32 s) | FAIL (33 s) | BUG-SC (F2) |
| `FindingTrafficLooperLostSelectTest` | `io.nekohasekai.sagernet.bg.proto.TrafficLooper` | `selectMain(3)` ‖ `selectMain(4)`; post `selectMain(3)`+tag, `selectMain(4)`+tag | FAIL (6.4 s) | FAIL (7.3 s) | FAIL (8.7 s) | BUG-SC (F3) |
| `FindingPackageCacheMapPublicationTest` | `io.nekohasekai.sagernet.utils.PackageCache` | init `register()`; `reload()` via the receiver ‖ `uidByPackageName("pkg.b")`; post `uidByPackageName` | TIMEOUT (120 s; also `classicAtomicCollections`: TIMEOUT) | PASS (4 executions, exhausted) | FAIL (100 s) | BUG-JMM-WEAK (F4) |
| `ToolGapStaticMutexRestoreTest` | `kotlinx.coroutines.sync.Mutex` in a static field (no NekoBox code) | `unlock()` ‖ `runBlocking { withLock {} }`, 3 variants | FAIL (static variants) / PASS (fresh control) | not run | not run | TOOL-GAP (G2) |

## Findings

### F1. `PackageCache.awaitLoadSync()` returns before the cache is loaded when another thread is in `register()` — BUG-SC
- Test: `tests/FindingPackageCacheEarlyReturnTest.kt`; logs: `out/logs/FindingPackageCacheEarlyReturnTest.{classic,sc,jmm}.log`
  (earlier versions of the test: `*.run1-static-mutex.log`, `*.run2-fresh-mutex.log`, see Notes).
- Scenario and observed results (classic; `sc` and `jmm` report the same):
  ```
  | uidOfPkgA(): UninitializedPropertyAccessException #1 | register(): void |
  | uidOfPkgA(): 10002                                   |                  |
  #1: kotlin.UninitializedPropertyAccessException: lateinit property packageMap has not been initialized
  	at io.nekohasekai.sagernet.utils.PackageCache.getPackageMap(PackageCache.kt:21)
  	at io.nekohasekai.sagernet.utils.PackageCache.get(PackageCache.kt:68)
  ```
- Explanation: `awaitLoadSync()` checks `!registerd.get()` (`PackageCache.kt:74`), then calls `register()` and returns
  (`:75-76`), assuming `register()` loads the cache. But `register()` begins with
  `if (registerd.getAndSet(true)) return` (`:28`); when the start-up coroutine's `getAndSet` comes between the check
  and this thread's `getAndSet`, `register()` returns at once and `awaitLoadSync()` returns with `packageMap`
  unset. The latch wait (`:78-82`) is only taken when the flag was already true. Real path: in the `:bg` process
  (`AndroidManifest.xml:283-288`) the start-up coroutine (`SagerNet.kt:75-78`) against the core's callbacks
  (`NativeInterface.kt:51, 66`) or the configuration build (`ConfigBuilder.kt:485`, then `PackageCache[it]` at `:495`).
- Contract: nothing documented; the method is named `awaitLoadSync`, and the latch branch says `// just await`
  (`PackageCache.kt:80`). Evident contract: return only when the cache is loaded.
- Hardware: an interleaving bug; no memory-model effect needed.
- Upstream: not found (MatsuriDayo/NekoBoxForAndroid issues; fork hawkff/NekoBox PR #114 changes the latch to
  "always release, even if the first load throws" but its description does not mention this branch).
- Confidence: high for the interleaving (all three checkers, explained from the source); the window in the app is a
  few instructions wide at process start.

### F2. A package change empties `PackageCache.uidMap` while the core resolves a uid: "unknown uid" for an installed app — BUG-SC
- Test: `tests/FindingPackageCacheReloadTest.kt`; logs: `out/logs/FindingPackageCacheReloadTest.{classic,sc,jmm}.log`
  (with the first version of `tests/NekoBoxSupport.kt`) and
  `out/logs/rerun-final-support/FindingPackageCacheReloadTest.classic.log` (final version, same result).
- Scenario and observed results (all three checkers):
  ```
  | register(): void           |                                               |
  | packageChanged(): void     | packageOfUid10002(): IllegalStateException #1 |
  | packageOfUid10002(): pkg.a |                                               |
  #1: java.lang.IllegalStateException: unknown uid 10002
  ```
- Explanation: `reload()` stores the new `packageMap` (`PackageCache.kt:59`) and then runs `uidMap.clear()` (`:60`) and
  refills the plain `HashMap` in place (`:61-64`). The reader's `awaitLoadSync()` returns because `packageMap` is set
  (`:71`), and `packageNameByUid` reads `PackageCache.uidMap[uid]` (`NativeInterface.kt:57`) with no lock; after the
  clear and before the refill it gets `null` and throws `error("unknown uid $uid")` (`NativeInterface.kt:62`). The
  receiver runs `reload()` on the main thread (`Utils.kt:115-120`); the core calls `packageNameByUid` from its threads.
- Contract: nothing documented; evident from use: the core asks for the package of an installed app's uid.
- Hardware: an interleaving bug.
- Upstream: fixed in the fork hawkff/NekoBox, PR #114 (merged 2026-07-03): "build the uid map in a local and swap it
  by reference (no more half-cleared reads from the background reader)". Not fixed in MatsuriDayo/NekoBoxForAndroid at
  the tested commit; no issue found there.
- Confidence: high.

### F3. Two overlapping `TrafficLooper.selectMain` calls leave two profiles tagged `proxy` and lose a profile's own tag — BUG-SC
- Test: `tests/FindingTrafficLooperLostSelectTest.kt`; logs: `out/logs/FindingTrafficLooperLostSelectTest.{classic,sc,jmm}.log`.
- Scenario and observed results (all three checkers): profile 2 selected, profiles 3 and 4 with tags `tag3`, `tag4`.
  ```
  | select(3): void      | select(4): void |
  | reselect(3): proxy   |                 |
  | reselect(4): tag4    |                 |
  ```
  `reselect(id)` selects `id` and returns `selectorNowFakeTag`, the tag the looper saved as the profile's own.
- Explanation: `selectMain` reads `selectorNowId` (`TrafficLooper.kt:59`), restores the old item's tag and sets
  `ignore` (`:62-63`), saves the new item's tag in `selectorNowFakeTag` (`:75`), writes `selectorNowId` (`:76`) and
  gives the new item `TAG_PROXY` (`:78-79`): plain fields, no lock. Thread 2 (`selectMain(4)`) reads id 2 and pauses
  before `:75`; Thread 1's `selectMain(3)` runs whole, also with old id 2; Thread 2 then overwrites the saved `tag3`
  with `tag4`. Item 3 keeps `proxy` and is never ignored again; `updateAll` adds the `proxy` traffic to both items
  (`TrafficUpdater.kt:53-65`) and the loop counts both rates (`TrafficLooper.kt:142-146`). Callers: every selector
  callback starts a `Dispatchers.Default` coroutine (`NativeInterface.kt:91`, `Asyncs.kt:13-14`) that calls
  `selectMain` (`NativeInterface.kt:97`); the loop's first pass calls it too (`TrafficLooper.kt:124-126`).
- Contract: nothing documented; evident from the code: one selected profile carries `TAG_PROXY` and the others keep
  their own tags (restored at `:62`).
- Hardware: an interleaving bug.
- Upstream: not found. The fork's PR #114 makes the looper's start synchronous (a different race); its description
  does not mention `selectMain`.
- Confidence: medium: certain as an interleaving; in the app it needs two selections whose coroutines overlap (each
  first does a database lookup, `NativeInterface.kt:94`), and the effect is wrong traffic statistics.

### F4. `PackageCache.packageMap` is published with a plain write: a lookup during a package change can answer 0 — BUG-JMM-WEAK
- Test: `tests/FindingPackageCacheMapPublicationTest.kt`; logs: `out/logs/FindingPackageCacheMapPublicationTest.{classic,classicAtomicCollections,sc,jmm}.log`.
- Scenario and observed results (`jmm` only; `sc` PASS, `classic` TIMEOUT):
  ```
  | register(): void       |                |
  | packageChanged(): void | uidOfPkgB(): 0 |
  | uidOfPkgB(): 10003     |                |
  ```
- Explanation: `reload()` fills a new map and stores it in `packageMap` (`PackageCache.kt:59`), a plain static
  `lateinit var` (`:21`); the reader reads it with plain reads (`:71`, `:68`) and answers 0 for a missing entry
  (`NativeInterface.kt:67`). No happens-before edge, so the JMM lets the reader see the new map without its contents.
  The `jmm` execution reads slot 12 of the new table, the entry of `pkg.b` with hash and key, and `value` = `null`
  (`LinkedHashMap.java:445`). That exact execution is impossible on HotSpot: `HashMap.Node` has final fields, so its
  constructor ends with a barrier that orders `value`. The variant that hardware allows is the slot of the last entry
  still empty: the slot store in `HashMap.putVal` and the store of `packageMap` have no barrier in between in
  JIT-compiled code.
- Herd: `herd/PackageMapPublish.java.litmus` (JAM21): Sometimes. `herd/PackageMapPublish-compiled.litmus` (AArch64,
  two plain `STR`s against two address-dependent `LDR`s): Sometimes. `herd/PackageMapPublish-interp.litmus` (with the
  `DMB ISHST` of the template interpreter's void return in `afterNodeInsertion`): Never.
- Contract: nothing documented; evident from use, as for F2.
- Hardware: not reproducible on x86 (TSO keeps the two stores in order); no jcstress run (not a store-buffering shape).
  NekoBox runs on ART, not HotSpot; ART's code was not examined.
- Upstream: not found. The fork's fix of F2 swaps the uid map "by reference"; whether that reference is volatile was
  not checked.
- Confidence: low to medium: the outcome needs Arm, compiled code and a reader inside a few-instruction window; the
  `classic` runs did not finish, and the `sc` pass covered only 4 executions (small; plausible, since the reader's only reads
  of data that the writer changes are the two reads of `packageMap`, and under SC the map it sees is complete).

## Tool gaps and limitations met
- **G1 (known family, no new reproducer): `runBlocking` inside an operation breaks `sc` replay.** The first two
  versions of `FindingPackageCacheEarlyReturnTest` reached `awaitLoadSync()`'s `runBlocking { loaded.withLock {} }`
  (`PackageCache.kt:78-82`); `sc` stopped with `Expected to replay event with label [1, 165]
  Read^req(CombinedContext@155::element) but got Read^req(CombinedContext@238::element)` and "Wow! You've caught a bug
  in Lincheck" (`out/logs/FindingPackageCacheEarlyReturnTest.sc.run1-static-mutex.log`, `.sc.run2-fresh-mutex.log`).
  Same family as magisk's `ToolGapRunBlockingMinTest` and v2rayng's coroutine replay gap (`GUIDE-RUN3.md` §6). In the
  final version `sc` reaches the bug first.
- **G2 (with reproducer): the restore of static state between invocations leaves a static kotlinx `Mutex`
  inconsistent** (L20, partly fixed). The first version of the PackageCache support code reused the static
  `loaded = Mutex(true)` and relocked it with `tryLock()` in every test instance. Under `classic`, `register()` hung in
  `unlock()` and the waiter threw `IllegalStateException: unexpected: <TAKEN>` from `SemaphoreImpl.tryResumeAcquire`:
  the semaphore's queue indices were reset while cell 0 still held a `PERMIT` from an earlier invocation
  (`out/logs/FindingPackageCacheEarlyReturnTest.classic.run1-static-mutex.log`). Reduced without NekoBox code to
  `tests/ToolGapStaticMutexRestoreTest.kt`: the two static-Mutex variants fail under `classic` ("The execution has
  hung", `open(): <hung> | pass(): IllegalStateException`), the per-instance control passes (2000 invocations);
  `out/logs/ToolGapStaticMutexRestoreTest.classic.log`. The final NekoBox tests install a new `Mutex(true)` per
  invocation (see Notes).
- `classic` timed out (120 s) on `FindingPackageCacheMapPublicationTest`, with and without treating the
  non-concurrent `java.util` collections and the fake `PackageManager` as atomic. The second version of
  `FindingPackageCacheEarlyReturnTest` timed out too; with that guarantee and the threads swapped it fails in 57 s.
- No `VerifyError` and no `Failed to retransform classes in batch` in any log.

## Notes
- **Build.** `lib/local-src.jar` (`hunt-javac`) holds the verbatim copies in `kotlin-src/io/…`
  (`utils/PackageCache.kt`, `bg/proto/TrafficLooper.kt`, `bg/proto/TrafficUpdater.kt`, `aidl/SpeedDisplayData.kt`,
  `aidl/TrafficData.kt`; checked identical to upstream with `cmp`) and the stubs. Library code was not modified.
- **Stubs** (`java-src/`, `kotlin-src/stubs/`):
  - `android.Manifest` (`permission.INTERNET`), `android.annotation.SuppressLint`, `android.os.Parcelable` (empty),
    `kotlinx.parcelize.Parcelize`;
  - `android.content.Context` (`getPackageManager()`), `android.content.pm.PackageInfo` (`packageName`,
    `requestedPermissions`), `android.content.pm.ApplicationInfo` (`packageName`, `uid`, `loadLabel`);
  - `android.content.pm.PackageManager`: a fake with the AOSP flag constants and three apps, `android` (uid 1000, no
    permissions), `pkg.a` (10002) and `pkg.b` (10003) with `INTERNET`; it returns new lists on every call;
  - `libcore.BoxInstance`: `setV2rayStats` no-op, `queryStats` returns 0;
  - `io.nekohasekai.sagernet.ktx`: `app = Context(PackageManager())`; `listenForPackageChanges` stores the callback in
    `packageChangeCallback` (a test calls it as the main thread would in `onReceive`); `Logs` no-op;
    `runOnDefaultDispatcher` throws (not reached);
  - `moe.matsuri.nb4a.plugin.Plugins.isExe` returns false;
  - `io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback` (two methods);
  - `io.nekohasekai.sagernet.bg`: `BaseService.State`, `BaseService.Data` (`state = Stopped`, `proxy`,
    `notification`, `binder`), `BaseService.Binder` (`callbackIdMap`, no-op `broadcast`),
    `SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND = 2`, `ServiceNotification` (no-op);
  - `io.nekohasekai.sagernet.bg.proto.ProxyInstance(config, box)` with `isInitialized() = true`;
  - `io.nekohasekai.sagernet.fmt`: `TAG_PROXY = "proxy"`, `TAG_BYPASS = "bypass"`, `ConfigBuildResult` (fields copied
    from `ConfigBuilder.kt:44-60`);
  - `io.nekohasekai.sagernet.database`: `ProxyEntity(id, tx, rx)`, `DataStore` (`speedInterval = 1000`,
    `showDirectSpeed = true`, `profileTrafficStatistics = false`; upstream defaults to true, false skips the
    database write that `selectMain` starts on `Dispatchers.Default`, `TrafficLooper.kt:65-73`), `ProfileManager.updateProfile`
    no-op.
- **Test support** (`tests/NekoBoxSupport.kt`): every PackageCache test instance resets the `object`'s static state
  (the four `lateinit` fields to null by reflection, `uidMap` cleared, a new `registerd`, and a new `Mutex(true)` in
  the `static final` field `loaded` through `Unsafe.putObjectVolatile`). The PackageCache runs used
  `HUNT_JVM_ARGS="-XX:CompileCommand=quiet -XX:CompileCommand=exclude,io/nekohasekai/sagernet/utils/PackageCache*.* -XX:CompileCommand=dontinline,io/nekohasekai/sagernet/utils/PackageCache*.*"`
  so that no compiled code keeps an older latch as a constant; re-runs need the same. `uidByPackageName` and
  `packageNameByUid` are verbatim copies of the `NativeInterface` bodies (`NativeInterface.kt:50-68`).
  `startedSelectorLooper()` starts a `TrafficLooper` on a dispatcher that runs coroutines inline and never resumes
  `delay`, so the loop's first pass (`TrafficLooper.kt:102-132`) runs in the constructor and the loop then stays parked.
- **Test history.** `FindingPackageCacheEarlyReturnTest`: run 1 reused the static latch (G2; `classic` hang, `sc` G1,
  `jmm` returned 0, the spec-only first-load variant of F4); run 2 used a fresh latch (`classic` TIMEOUT, `sc` G1,
  `jmm` 0); run 3, the final one, adds the atomic guarantee and swaps the threads (all FAIL with the exception above).
  `FindingPackageCacheReloadTest`'s main logs were written with the run-1 support code; the latch is not waited on in
  its scenario, and the re-run with the final code fails the same way.
- **`hunt-*` calls (15 of 18):** `hunt-javac`; `hunt-compile` ×4; `hunt-run-class` TrafficLooper, Reload,
  EarlyReturn ×3, MapPublication (its `classic` was cut by the call's time limit); `hunt-run` MapPublication
  `classic`, MapPublication `classicAtomicCollections`, ToolGapStaticMutexRestore `classic`, Reload `classic` re-run
  (`HUNT_LOG_DIR=out/logs/rerun-final-support`). `hunt-herd` ×3 (free). No jcstress.
- `upstream/` (the downloaded sources and `AndroidManifest.xml`) was deleted at the end; `upstream-files.txt` stays.
