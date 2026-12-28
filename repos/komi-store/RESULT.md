# komi-store/komi-store — github:komi-store/komi-store@19eb74474f5f45a63cca45fc1dc9b8f7314687f0 (app sources, not published)

JDK 17. 51 upstream Kotlin files are compiled unmodified with `hunt-javac`, with
`HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -opt-in=kotlin.time.ExperimentalTime -Xplugin=./tools/kotlinc/lib/kotlinx-serialization-compiler-plugin.jar"`
(the plugin generates the `@Serializable` serializers of `HostToken` and the DTOs); the tests are compiled with
`HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -opt-in=kotlin.time.ExperimentalTime"`.
The pinned commit is still the head of `main` (checked 2026-12-12).
15 of the 18 `hunt-*` calls used (list under Notes).
Three candidates, all `BUG-SC`, shown by the `classic` checker only: `sc` and `jmm` ran out of the 120 s on every
finding (known L26), and the cache's `jmm` run broke on the wall clock (known, spotube G1).

## Scope
komi-store ("GitHub Store", package `zed.rainxch`) is a Kotlin Multiplatform app store for releases on GitHub,
Codeberg, Forgejo and Gitea: Android plus a desktop JVM build.
At the pinned commit it has 1251 Kotlin files (`upstream-files.txt`), 1178 of them outside test directories.
The survey grep of `GUIDE-RUN3.md` §2 matches 60 production files.
The top ones are `DefaultDownloadOrchestrator.kt` (30 matches), `DesktopDownloader.kt`, `CacheManager.kt`,
`AndroidDownloader.kt` (11 each), `UserSessionRepositoryImpl.kt` (10), `CachedRepositoriesDataSourceImpl.kt` (8),
`SearchRepositoryImpl.kt` and `DetailsViewModel.kt` (7), `ProxyManager.kt` and `DhizukuInstallerServiceImpl.kt` (6).
There is no lock-free code and no hand-written queue, buffer or pool.
The coordination is kotlinx.coroutines: `Mutex`, `MutableStateFlow` (`update {}` is a CAS loop), `Semaphore`,
`CompletableDeferred`, coroutines on `Dispatchers.IO`/`Default`, and a few `ConcurrentHashMap`s, `@Volatile` fields
and `AtomicBoolean`s. Most matches are one `Mutex` around one cache or one client swap. The classes with their own
multi-step logic are in the inventory. Not rows: the `Semaphore`-bounded network fan-outs (`async` + `withPermit` in
`MirrorLatencyProbeImpl`, `StarredRepositoryImpl`, `HomeRepositoryImpl`, `DeveloperProfileRepositoryImpl`,
`ExternalImportRepositoryImpl`, `SearchRepositoryImpl`), where the semaphore only bounds parallelism, and the
ViewModels' `MutableStateFlow` UI state.

Tested, all for check-then-act sequences that span more than one critical section (`GUIDE-RUN3.md` §2.3 c):
- **`HostTokenRepositoryImpl`**, the per-host access tokens (lazy load under two different mutexes);
- **`CacheManager`**, the two-level API cache (an in-memory map in front of a Room table);
- **`DefaultDownloadOrchestrator`**, the download queue and its pause (a state map and a job map, changed in
  separate locked blocks).

The fourth slot is unused: the remaining classes either guard everything with one mutex, or only risk a duplicate
network fetch, or need Android, files or the network (see the inventory).

How the classes are built (helpers in `tests/KomiSupport.kt`):
- **`HostTokenRepositoryImpl`: constructor bypassed.** Its `init` launches the first load on a real
  `Dispatchers.Default` coroutine (line 49), which no checker controls. The tests allocate the object with
  `Unsafe.allocateInstance` and set the fields the constructor sets (lines 38-45): `ksafe`, `rmwLock = Mutex()`,
  `cache = MutableStateFlow(emptyList())`, `loadOnce = Mutex()`, `json`. `loaded` stays `false`, the state before the
  init coroutine has run; a test thread calling `get` plays the part of that coroutine. `httpClient` (only for
  `validate`) and `initScope` stay `null`.
- **KSafe stub** (`kotlin-src/stubs/KSafe.kt`): KSafe 3.3.0 is an encrypted DataStore/file store that starts its own
  coroutines on `Dispatchers.Default`. The stub keeps the same `get(key, default)`/`put(key, value)` signatures
  (`suspend inline reified`, as KSafe.kt:159-180 of the sources jar) over a `synchronized` `HashMap`: every call is
  atomic, which is what the tested class assumes of KSafe. It is the only stub.
- **`CacheManager`** is built with its own constructor and `appScope = null` (no janitor coroutine), over
  `FakeCacheDao`, a `synchronized` `HashMap` with the DAO's semantics. Its rows expire at `Long.MAX_VALUE / 2`, so
  the wall clock (`now()`, line 43) never decides a branch.
- **`DefaultDownloadOrchestrator`** is built with its own constructor. Its `appScope` is
  `CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)`, so a launched job runs on the launching (or resuming)
  thread, under the checker; the app uses `Dispatchers.IO` (`SharedModule.kt:99`), discussed in F3.
  `Downloader` and `MultiSourceDownloader` are fakes over one `Transfers` registry: a transfer registers itself when
  its flow is collected and waits; `cancelDownload`/`discardPartial` complete a registered transfer with
  `IOException("Canceled")` and return whether one was registered, like the real downloaders
  (`DesktopDownloader.kt:550-560`), and count the calls. `getDownloadedFilePath` returns `null` and
  `reclaimOrphanedPartials` returns 0. The digest verifier, refetcher, notifier, install serializer and token store
  are no-ops; the installer and the installed-apps repository throw if called, and the tests never reach them
  (transfers never finish). The real `MultiSourceDownloaderImpl` delegates to the same `Downloader`
  (`MultiSourceDownloaderImpl.kt:29, 33`).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `zed.rainxch.core.data.services.DefaultDownloadOrchestrator` | state machine | `MutableStateFlow` map of downloads + plain `activeJobs` map, both under the kotlinx `Mutex` `stateMutex`, in separate critical sections; jobs launched on `appScope` (`Dispatchers.IO`) | `tests/FindingOrchestratorCancelTest.kt`, `tests/OrchestratorTest.kt` |
| `zed.rainxch.core.data.cache.CacheManager` | cache | plain `HashMap` under a kotlinx `Mutex` in front of a Room table; a read copies the row into memory in a second critical section; janitor coroutine | `tests/FindingCacheInvalidateTest.kt`, `tests/CacheManagerTest.kt` |
| `zed.rainxch.core.data.repository.HostTokenRepositoryImpl` | lazy init | `@Volatile loaded` flag + two kotlinx `Mutex`es (`loadOnce` for `get`, `rmwLock` for `set`/`delete`) over a `MutableStateFlow` copy of a KSafe value | `tests/FindingHostTokenDeleteTest.kt`, `tests/HostTokenRepositoryTest.kt` |
| `zed.rainxch.core.data.services.DesktopDownloader` | registry | `ConcurrentHashMap`s of calls, ids by file name and cancel requests; per-name kotlinx `Mutex` (`computeIfAbsent`); `synchronized` lazy HTTP client | no: OkHttp calls and part files inside every critical section; its register-late window is part of F3 |
| `zed.rainxch.core.data.services.AndroidDownloader` | registry | as `DesktopDownloader` | no: Android runtime, files, network |
| `zed.rainxch.core.data.services.DefaultSystemInstallSerializer` | lock | single-slot gate: `MutableStateFlow<String?>` claimed by `compareAndSet`, waited on with `first { it == null }` inside `withTimeoutOrNull`, force-claimed on timeout | no: the finite `withTimeoutOrNull` starts kotlinx's `DefaultExecutor`, which hangs every checker (`GUIDE-RUN3.md` §6); the rest are single StateFlow operations |
| `zed.rainxch.core.data.network.ProxyManager` | registry | `object`; per-scope `MutableStateFlow`s, `AtomicReference` mirror, `seedMutex` + `@Volatile seedJob` double-checked start, plain `mirrorCollectorJob` check-then-launch | no: static state survives executions; `startMirrorCollector` is called once, from Koin setup (`SharedModule.kt:214`) |
| `zed.rainxch.core.data.repository.UserSessionRepositoryImpl` | state machine | session-expiry debounce entirely under one kotlinx `Mutex`; `@Volatile` last-known session | no: one lock around all of it; decisions on `Clock.System.now()` |
| `zed.rainxch.home.data.data_source.impl.CachedRepositoriesDataSourceImpl` | cache | two in-memory maps, read and filled under one kotlinx `Mutex` (`cacheMutex`), fetch outside it | no: nothing removes entries, so a race only causes a duplicate network fetch |
| `zed.rainxch.search.data.repository.SearchRepositoryImpl` | cache | result cache under a kotlinx `Mutex`; `Semaphore`-bounded verification fan-out | no: nothing removes entries, so a race only causes a duplicate fetch; network |
| `zed.rainxch.details.data.repository.TranslationRepositoryImpl` | cache | translation cache with expiry and size eviction, each step under a kotlinx `Mutex` | no: a race only causes a duplicate translation request; network |
| `zed.rainxch.core.data.network.GitHubClientProvider` | lazy init | `@Volatile` client swapped under a kotlinx `Mutex` when the proxy changes | no: one lock; needs Ktor client engines |
| `zed.rainxch.core.data.network.TranslationClientProvider` | lazy init | as `GitHubClientProvider` | no: as `GitHubClientProvider` |
| `zed.rainxch.core.data.network.BackendApiClient` | lazy init | as `GitHubClientProvider` | no: as `GitHubClientProvider` |
| `zed.rainxch.core.data.network.ForgejoClientRegistry` | registry | per-host clients, `getOrPut` under a kotlinx `Mutex` | no: one lock around the whole check-then-act |
| `zed.rainxch.auth.data.network.GitHubAuthApi` | lazy init | two `@Volatile` HTTP clients | no: a race only builds a client twice |
| `zed.rainxch.core.data.data_source.impl.DefaultTokenStore` | lazy init | one-time migration behind a `CompletableDeferred` barrier and `migrationLock` (`Mutex`) | no: migration runs once at start; DataStore/KSafe I/O |
| `zed.rainxch.core.data.repository.ProxyRepositoryImpl` | lazy init | as `DefaultTokenStore` | no: as `DefaultTokenStore` |
| `zed.rainxch.core.data.repository.AnnouncementsCacheStoreImpl` | lazy init | as `DefaultTokenStore` | no: as `DefaultTokenStore` |
| `zed.rainxch.core.data.repository.TweaksRepositoryImpl` | other | settings read-modify-write under one kotlinx `Mutex` (`rmwLock`) | no: one lock around each read-modify-write |
| `zed.rainxch.core.data.repository.InstalledAppsRepositoryImpl` | lock | `checkAllForUpdates`: `if (checkAllMutex.isLocked) { withLock {} ; return }` joins a run in flight, else runs under the lock (lines 390-397) | no: the `isLocked` check-then-act can at most start one extra check; Room DAO and network |
| `zed.rainxch.core.presentation.components.markdown.MarkdownImageTransformer` | cache | companion `probeMutex` around image-size probes | no: one lock; network |
| `zed.rainxch.core.data.services.shizuku.ShizukuServiceManager` | lazy init | `bindMutex` + `@Volatile` binder | no: Android binder service |
| `zed.rainxch.core.data.services.dhizuku.DhizukuServiceManager` | lazy init | as `ShizukuServiceManager` | no: Android binder service |
| `zed.rainxch.core.data.services.installer.SilentInstallerDispatcher` | other | `@Volatile` installer choice | no: Android; single-field writes |
| `zed.rainxch.githubstore.A11yCrashGuard` | other | `object`; `AtomicBoolean` warn-once flags | no: `compareAndSet` once per flag, nothing to race |
| `zed.rainxch.core.data.services.dhizuku.DhizukuInstallerServiceImpl` | future | `CountDownLatch(1)` + `AtomicInteger` result set by the PackageInstaller status receiver, timed `await` | no: Android binder service; JDK latch used as documented |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingHostTokenDeleteTest` | `zed.rainxch.core.data.repository.HostTokenRepositoryImpl` | KSafe holds h2.org, nothing loaded; `get(h3), get(h2) ‖ delete(h2)` and `get(h3) ‖ delete(h2), get(h2)`; 5000 invocations each | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| `HostTokenRepositoryTest` | same | random `get`/`delete` over h2/h3, 8 scenarios × 400, 2 threads × 2 operations | TIMEOUT (in scenario 3 of 8, no failure before) | not run | not run | NO-FINDING (incomplete) |
| `FindingCacheInvalidateTest` | `zed.rainxch.core.data.cache.CacheManager` | table holds k2; `get(k2), get(k2) ‖ invalidate(k2)` and `get(k2) ‖ invalidate(k2), get(k2)`; 5000 invocations each | FAIL | TIMEOUT (replay errors: G1) | FAIL: replay error (G1), not evidence | BUG-SC (F2) |
| `CacheManagerTest` | same | random `get`/`getStale`/`invalidate`/`clearAll` over k2/k3, 8 × 400, 2 threads × 2 operations | PASS (3200 invocations, exhausted in 0 of 8) | not run | not run | NO-FINDING (no scenario reads a key after an overlapping get could restore it) |
| `FindingOrchestratorCancelTest` | `zed.rainxch.core.data.services.DefaultDownloadOrchestrator` | `enqueue(), state() ‖ cancel()` and `enqueue() ‖ cancel(), state()`; 5000 invocations each | FAIL | TIMEOUT (first version) | TIMEOUT (first version) | BUG-SC (F3) |
| `OrchestratorTest` | same | random `enqueue`/`cancel`/`resume`/`state`, 6 × 300, 2 threads × 2 operations, 1 before | TIMEOUT (in scenario 1 of 6, no failure before) | not run | not run | NO-FINDING (incomplete) |

`sc`/`jmm` were run only for the finding tests: they already ran out of time on those small custom scenarios.

## Findings

### F1. `HostTokenRepositoryImpl`: a token deleted during the first load comes back — BUG-SC
- Test: `tests/FindingHostTokenDeleteTest.kt`; logs: `out/logs/FindingHostTokenDeleteTest.{classic,sc,jmm}.log`.
- Scenario and observed results (`classic`, 17 s):
  ```
  | get(3): null     | delete(2): void |
  | get(2): t2 [1,1] |                 |
  ```
  `[1,1]`: T2's `delete` had finished when T1's `get(2)` started.
- Explanation: `get` runs the lazy load under `loadOnce` (`ensureLoaded`, HostTokenRepositoryImpl.kt:144-150), `set`
  and `delete` run it under `rmwLock` (`ensureLoadedLocked` at lines 68 and 85). Both pass the `loaded` check
  (line 153), read the same KSafe value (line 154) and publish it with `cache.value = list` (line 162). The delete
  then persists `[]` and sets `cache = []` (lines 170, 177); the `get`'s load publishes the old list after that and
  sets `loaded = true` (line 163), so nothing reloads. Plain interleaving; `loaded` is `@Volatile` and `cache` is a
  `MutableStateFlow`, so no relaxed-memory reasoning is involved.
- Effect: `HostTokenInterceptor` reads the token for every https request (`HostTokenInterceptor.kt:31`) and keeps
  sending the deleted token until the app restarts, while KSafe holds the right list. The same race makes a `set`
  vanish from memory. The window is the first load after the repository is created (a Koin singleton whose `init`
  starts the load, line 49).
- Contract: PR #1063 (which added the interceptor): "It reads the token on every request, so adding, replacing or
  deleting a token takes effect without a restart."
- Hardware: not needed (interleaving bug).
- Upstream: not found (issues and PRs searched for token/delete/restart). The pinned commit is the head of `main`;
  open PR #1274 (a refactor) changes this file but keeps the two locks.
- Confidence: high that the class is wrong; the window in the app is narrow (startup). The Access Tokens screen lists
  tokens only after a load, so a `delete` from it usually comes after the load.

### F2. `CacheManager`: a `get` that overlaps an `invalidate` puts the invalidated value back — BUG-SC
- Test: `tests/FindingCacheInvalidateTest.kt`; logs: `out/logs/FindingCacheInvalidateTest.{classic,sc,jmm}.log`.
- Scenario and observed results (`classic`, 40 s):
  ```
  | get(2): v2       | invalidate(2): void |
  | get(2): v2 [1,1] |                     |
  ```
- Explanation: `get` misses memory (CacheManager.kt:48), reads the row (line 69) and stores it in memory in a second
  critical section (lines 70-73), with no check. An `invalidate` in between removes nothing from memory and
  deletes the row (lines 146-147). The `get` then stores the stale row, and later `get`s return it from memory
  while the row's own `expiresAt` lies ahead (line 51): up to 6 hours for releases and stats (lines 171, 175).
  The class's other memory updates do check (`if (memoryCache[key] == cached)`, lines 58, 64, 82). `clearAll`
  (lines 150-153) has the same window (by reading).
- Effect: `DetailsRepositoryImpl.refreshRepository` invalidates a repository's id, stats, latest release and
  release list after a refresh (`DetailsRepositoryImpl.kt:240-243`). A read of one of those keys in flight at that
  moment restores the old value, and the details page shows it until it expires or the app restarts.
- Contract: no KDoc. PR #548 (the mutex) says the map is hit "concurrently from their respective ViewModel scopes";
  PR #1023: "The cache is invalidated solely by `refreshRepository`, whose only caller is the refresh gesture."
- Hardware: not needed (interleaving bug).
- Upstream: not found. Open PR #1274 rewrites `get` but still stores the row read from disk unconditionally.
- Confidence: high for the class; medium for how often a read overlaps a refresh in the app.

### F3. `DefaultDownloadOrchestrator`: a pause during the enqueue of the same download is lost — BUG-SC
- Test: `tests/FindingOrchestratorCancelTest.kt`; logs: `out/logs/FindingOrchestratorCancelTest.classic.log`, and
  `out/logs/run1-enqueue-returns-id/` (`sc`/`jmm` TIMEOUT and a false `classic` failure of the first version).
- Scenario and observed results (`classic`, 75 s):
  ```
  | enqueue(): true                    | cancel(): true |
  | state(): Paused/transferring [1,1] |                |
  ```
  `cancel(): true` means `cancel` found the download and called `cancelDownload`, so the `enqueue` came first;
  a look after it must then see `Paused/idle`.
- Explanation: `enqueue` publishes the download (DefaultDownloadOrchestrator.kt:118), launches its job
  (lines 123-142) and records the job in `activeJobs` only in a later locked block (lines 143-145). A `cancel` in
  between gets no job (line 671), and `cancelDownload` (line 679) finds no transfer: the real downloaders register
  one only when it starts (`DesktopDownloader.kt:169-171`) and return `false` otherwise (lines 552-553). `cancel`
  writes `Paused` (lines 707-712); the job registers its transfer and goes on.
- Effect: the user pressed Pause (the card, the details page, or the notification's action,
  `DownloadCancelReceiver.kt:62`) but the download continues. On `Dispatchers.IO` the job can also start after the
  pause and overwrite `Paused` with `Downloading` (lines 200-206). An `AlwaysInstall` download then installs
  (lines 375, 452).
- Contract: PR #1021: "Pause replaces cancel", "queued shows pause", "a paused transfer renders as its own PAUSED
  state"; the comment at line 704: "The network call is only cut by cancelDownload above, so wait for the job after
  it, not before."
- Hardware: not needed (interleaving bug).
- Upstream: not found. Open PR #1274 still records the job in a separate locked block after the launch.
- Confidence: high for the class (the test uses `Dispatchers.Unconfined`; the window between lines 118 and 144
  exists on any dispatcher); medium for how often a user hits it (the window is short, right after the download
  appears).

## Tool gaps and limitations met
- **Wall clock captured in a lambda breaks `sc`/`jmm` replay** (known: spotube, `GUIDE-RUN3.md` §6 "The clock"):
  `CacheManager.get` reads `Clock.System.now()` (line 43) and stores it in the suspend lambda it passes to `readRow`
  (`$currentTime`); the replay sees another value ("Expected to replay event … Write(@33::$currentTime, …)").
  `FindingCacheInvalidateTest.jmm` ends in FAIL and `.sc` in TIMEOUT with these errors. Not fixable without changing
  the library; no new reproducer.
- **`sc`/`jmm` too slow on Mutex/StateFlow/JSON code** (known: L26, partly fixed): every finding test timed out
  under both. The first HostToken version (two tokens; `out/logs/run1-two-tokens/`) got an `sc` "execution has hung"
  report with the thread inside Lincheck's `Injections.lock` (from `StateFlowImpl.updateState`), not evidence.
- Pitfall of the tests, not of Lincheck: a Kotlin `suspend` function declared as `Unit` whose last statement is a
  suspend call returned that call's result. The first `enqueue` operation (`suspend fun enqueue() { orchestrator.enqueue(spec()) }`)
  returned the orchestrator's random id, so no sequential run matched (`out/logs/run1-enqueue-returns-id/`, a false
  `classic` failure). The operations now return constants.

## Notes
- Wrong tests fixed: (1) the id leak above, in `FindingOrchestratorCancelTest` and `OrchestratorTest`;
  (2) `OrchestratorTest.resume` had the same shape (`resume` → `restart` → `enqueue`, lines 726, 759). Its first run
  (`out/logs/run1-resume-returns-id/`) found an "invalid interleaving" and ran out of time while minimizing; that
  report is probably the leak and is not used. The fixed test (constant result, minimization off) timed out in
  scenario 1 without a failure.
- Library versions differ from the app's where the kit's Kotlin 2.2 needs it: kotlinx-serialization-json 1.9.0
  (app 1.11.0), ktor-client-core 3.2.3 (app 3.6.0; only compile-time types of the untested `validate`). kermit 2.0.8
  and room-common 2.8.4 are the app's. None of them takes part in the races.
- Files: `kotlin-src/` holds the 51 upstream files (unmodified, with their package directories: the three classes,
  their domain models, interfaces and helpers) and the stub `kotlin-src/stubs/KSafe.kt`. The KSafe sources jar was
  read from `upstream-dl/` (not committed).
- The `classic` reports rely on real-time order (`[1,1]`): Lincheck's classic checker verifies it with
  happens-before clocks. Each finding test also has a second scenario that needs no real-time order (the reading
  thread is the one that deleted/invalidated/paused); the first scenario failed first, so the second was not reached.
- Coroutines: all operations are `suspend`; Lincheck adds `+ cancel` variants to random scenarios and allows no post
  part, so the random tests use `operationsAfter = 0`.
- `hunt-*` calls (15): `hunt-fetch`; `hunt-javac`; `hunt-compile`; `hunt-run-class FindingHostTokenDeleteTest`
  (first version); `hunt-compile`; `hunt-run-class FindingHostTokenDeleteTest`; `hunt-run-class
  FindingCacheInvalidateTest`; `hunt-run-class FindingOrchestratorCancelTest` (first version); `hunt-compile`;
  `hunt-run FindingOrchestratorCancelTest classic`; `hunt-run HostTokenRepositoryTest classic`; `hunt-run
  CacheManagerTest classic`; `hunt-run OrchestratorTest classic` (first version); `hunt-compile`; `hunt-run
  OrchestratorTest classic`. No `hunt-herd`, no `hunt-jcstress` (no relaxed-memory candidate).
