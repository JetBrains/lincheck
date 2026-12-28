# komi-store/komi-store — verification of the third run

Verifier of the third run. Repository checked through the GitHub API: `komi-store/komi-store` is the canonical name
(no redirect), default branch `main`, whose head is still the pinned commit `19eb7447` (committed 2026-10-25;
`pushed_at` 2026-12-10 comes from other branches and pull requests).
All three candidates are plain interleaving bugs of app classes, shown by the `classic` checker only (`sc`/`jmm`
time out, L26, and the cache's runs break on the wall clock, spotube G1).
I re-ran the agent's three finding tests under `classic` (all FAIL with the agent's results) and added
`tests/VerifyOwnThreadTest.kt`, which checks each finding without relying on real-time order (all three fail;
for F1 through a post part, because its own-thread scenario ran out of time, as the agent's first version did).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `HostTokenRepositoryImpl`: a token deleted while the first load runs comes back in memory (BUG-SC) | **REAL-BUG** (BUG-SC, low: latent in the app) | Source lines 34-183 and the classic trace; classic re-run FAIL; new post-part test FAIL (no real-time order); own-thread variant TIMEOUT; the bypassed constructor and the KSafe stub against KSafe 3.3.0's sources; every caller of `set`/`delete`/`get` and the DI wiring upstream; PR #1063's quote; upstream issues, PRs, open PR #1274 |
| F2. `CacheManager`: a get overlapping an invalidate of the same key puts the invalidated value back (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 45-153 and the classic trace; classic re-run FAIL; new own-thread test FAIL (no real-time order); the fake DAO against `CacheDao`; the callers of `invalidate`/`clearAll` and the details refresh path upstream; PR #548/#1023 quotes; upstream, open PR #1274 |
| F3. `DefaultDownloadOrchestrator`: a pause during the enqueue of the same download cancels no job (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 76-147 and 670-721 and the classic trace; classic re-run FAIL; new own-thread test FAIL with a second variant; `Dispatchers.Unconfined` against the app's `Dispatchers.IO`; the fake downloaders against `DesktopDownloader`/`AndroidDownloader`; every caller of `enqueue`/`cancel` and their dispatchers upstream; PR #1021's quotes; upstream, open PRs #1274, #1288, #952 |
| Tool gap: wall clock in `CacheManager.get` breaks `sc`/`jmm` replay | genuine, known (spotube G1, `pitfall:clock`) | logs only, no re-run |
| Tool gap: `sc`/`jmm` time out on Mutex/StateFlow/JSON code | genuine, known (L26) | logs only, no re-run |

None of the three shows a shape of addendum §B1 or §B3 that matters: all evidence is from `classic`, every object
under test is created per invocation in the test's constructor, the only static objects are stateless fakes and
the field offsets of `HostTokens`, and the races are between separate critical sections of the class itself.
The agent's pitfall (a `Unit` suspend operation whose last call is a suspend call passes that call's value through)
does not touch the final tests: `get` and `cancel` return values they compute, `enqueue` returns `true`, `delete`
and `invalidate` end in calls that return `Unit` themselves (`delete` inside `withLock`; `FakeCacheDao.delete` has
a block body), and the reports show `void`. My new tests return explicit values from every operation.

## F1. `HostTokenRepositoryImpl`: a token deleted while the first load runs comes back in memory

**Verdict: REAL-BUG, BUG-SC, severity low (latent in the app; high if reached).**

**Source** (`kotlin-src/zed/rainxch/core/data/repository/HostTokenRepositoryImpl.kt`, unmodified upstream file).
`get` loads through `ensureLoaded` (lines 144-150) under the `Mutex` `loadOnce`; `set` and `delete` call
`ensureLoadedLocked` directly under the other `Mutex`, `rmwLock` (lines 67-68, 84-85). `ensureLoadedLocked`
(lines 152-164) checks the `@Volatile` flag `loaded` (153), reads KSafe (154), decodes (155-161), publishes with
`cache.value = list` (162) and sets `loaded = true` (163). Two loaders under different locks both pass line 153;
the one that publishes last wins. When a `get`'s load publishes after a `delete` has persisted `[]` and set
`cache = []` (lines 170, 177), memory holds the deleted token again, and `loaded` stays `true`, so nothing
reloads. The agent's explanation is correct; the trace (`out/verify-logs/FindingHostTokenDeleteTest.classic.log`)
shows exactly these steps: T2's delete reads KSafe, T1's get reads KSafe, T2 publishes, persists `[]`, sets
`cache = []`, T1 publishes the old list (`cache.setValue` at line 162), and T1's `get(h2)` returns `t2`.
`HostTokenInterceptor` adds `repository.get(host)?.token` to every https request (`HostTokenInterceptor.kt:24-39`,
read upstream), so the in-memory copy is what later requests send.

**The test setup cannot create the failure.**
- Constructor bypassed: the real `init` launches `ensureLoaded()` on `Dispatchers.Default` (lines 47-50); the
  test's first `get` runs the same `ensureLoaded()` (line 55), so it plays that coroutine exactly. The other
  fields are set to the constructor's values (`tests/KomiSupport.kt:86-94`); `httpClient` is used only by
  `validate`.
- KSafe stub: the race window is repository code between the KSafe read (154) and the publication (162); no lock of
  KSafe can span it. In ksafe 3.3.0 (`upstream-dl/ksafe-src/commonMain/.../KSafe.kt:154-180`) `get` "suspend[s]
  rather than blocking if the cache is not ready" before it returns the value, and `put` suspends "until it is
  committed": both only add suspension points inside the window, never remove one.

**Evidence.** Re-run `FindingHostTokenDeleteTest.classic`: FAIL in 16 s, same result as the agent's
(`get(3): null, get(2): t2 [1,1] ‖ delete(2): void`; `[1,1]`: the delete had returned when the second get began).
New `VerifyHostTokenPostTest.classic` (`tests/VerifyOwnThreadTest.kt`): `get(3) ‖ delete(2)`, then `get(2)` in a
post part, after both threads finished; FAIL in 21 s with `get(2): t2` — impossible in any order, so the failure
does not depend on real-time order. (The operations run the suspend calls in `runBlocking`; no mutex is contended
in this scenario, so nothing parks.) `VerifyHostTokenOwnThreadTest.classic` (`get(3) ‖ delete(2), get(2)`) ran out
of the 120 s without a failure, like the agent's first version (`out/logs/run1-two-tokens/`): a TIMEOUT, not a pass.

**Contract.** No KDoc. PR #1063 (merged 2026-10-19), which added `HostTokenInterceptor`: "It reads the token on
every request, so adding, replacing or deleting a token takes effect without a restart." The class itself makes
`set`/`delete` load first (lines 68, 85) precisely so that they work before the `init` load has finished.

**In the app (why latent).** The repository is a Koin singleton (`SharedModule.kt:367-372`) created with the first
GitHub or Forgejo client that needs it (`SharedModule.kt:126-131`, `340-348`); its `init` starts the first load on
`Dispatchers.Default`, and every request's `get` waits for it under `loadOnce`. `set` and `delete` have one caller,
`HostTokensViewModel` (`viewModelScope`, main thread): `set` at lines 249 (Add/replace) and 290 (undo), `delete`
at line 266, all on user actions on the Access Tokens screen. That screen's list comes from `observeAll()`
(`HostTokensViewModel.kt:47-62`), which is `cache.asStateFlow().onStart { ensureLoaded() }`
(`HostTokenRepositoryImpl.kt:52`): it shows
tokens only after the first load has set `loaded`. A delete, a replace, an edit or an undo needs a listed token, so
it starts after the load, and its `ensureLoadedLocked` returns at line 153. Only an Add confirmed before one KSafe
read and decode have finished could race. So no path reaches the window at the pinned commit; the class is wrong
for any caller that writes during the first load (a deleted token sent again, an added one missing, until
restart), which would be high.

**Upstream.** Not found: issues and PRs searched for token/delete/restart/race (`#1275`, an open issue about
private Forgejo downloads, is unrelated). Open PR #1274 (refactor) changes the file but keeps `loadOnce` for `get`
and `rmwLock` + `ensureLoadedLocked` for `set`/`delete` (`HostTokenRepositoryImpl.kt` at `e9ef6fb9`).

**Files corrected.** `explanations/F1.md`: the brief and a new "In the app" section say the window is latent, the
post-part evidence is added. `stories/F1.json`: thread names (T1 is the first load, T2 a caller of `delete`, not
the token screen); check passes.

## F2. `CacheManager`: a get overlapping an invalidate of the same key puts the invalidated value back

**Verdict: REAL-BUG, BUG-SC, severity high.**

**Source** (`kotlin-src/zed/rainxch/core/data/cache/CacheManager.kt`). `get` (lines 45-86) reads memory under
`memoryCacheMutex` (48), on a miss reads the row (69), and stores it in memory in a second critical section
(70-73), unconditionally. `invalidate` (145-148) removes the memory entry under the mutex (146) and then deletes
the row (147). An invalidate between lines 69 and 71 removes nothing from memory and deletes the row; the get then
stores the old row, and every later `get` returns it from memory while its `expiresAt` (70, checked at 51) lies
ahead: 6 hours for details, stats and releases (lines 170-171, 175). The other memory updates check the entry first
(lines 58, 64, 82); line 72 does not. The trace (`out/verify-logs/FindingCacheInvalidateTest.classic.log`) shows
T1's `getValid` at line 69, a switch before the lock at line 71, T2's `memoryCache.remove` (146) and
`rows.remove` (147), then T1's store and its second get's memory hit.

**The test setup cannot create the failure.** The class is built with its own constructor; `appScope = null` only
drops the hourly janitor (lines 34-41). `FakeCacheDao` makes every DAO method one synchronized block, as every Room
statement is atomic; the race is between two statements, and nothing in the app wraps `get` in a transaction or a
lock that `invalidate` also takes (the callers call `CacheManager` directly). Rows expire at `Long.MAX_VALUE / 2`,
so the wall clock never decides a branch under `classic`.

**Evidence.** Re-run `FindingCacheInvalidateTest.classic`: FAIL in 17 s, the agent's result
(`get(2): v2, get(2): v2 [1,1] ‖ invalidate(2): void`). New `VerifyCacheOwnThreadTest.classic`:
`get(2) ‖ invalidate(2), get(2)`; FAIL in 11 s with T2's own `get(2): v2` after its own `invalidate(2)`, which no
order allows (nothing puts `k2` back), so the failure does not depend on real-time order.

**Contract.** No KDoc. The evident contract of `invalidate` is that a later `get` misses. PR #548 (the mutex):
"`CacheManager.memoryCache` is a plain `HashMap` mutated from any caller's coroutine — Home, Details, Search,
Profile repositories all hit it concurrently". PR #1023: "The cache is invalidated solely by `refreshRepository`,
whose only caller is the refresh gesture."

**In the app.** `DetailsRepositoryImpl.refreshRepository` (`DetailsRepositoryImpl.kt:230-245`, read upstream)
stores the refreshed details and invalidates the repository's id, stats, latest release and release list
(lines 240-243) — invalidation after a write (the backend's re-poll), so that the next reads fetch again. The
refresh (`DetailsViewModel.kt:3204-3350`) then calls `getRepoStats` (line 3274), whose first step is
`cacheManager.get` (`DetailsRepositoryImpl.kt:640`): a restored entry is served from memory, so the refreshed page
shows the old stats for up to 6 hours. A concurrent read of the same key exists: `loadInitial` starts
`getCachedReleases`/`getAllReleases` and `getRepoStats` in parallel as soon as it shows the repository
(`DetailsViewModel.kt:2845-2901`), and the refresh is enabled from then (line 3206). The timing is close (the read
must be between its row read and its memory store when the refresh, after a backend round trip, invalidates), but
it is reachable. `UserSessionRepositoryImpl` also invalidates the profile on session expiry (line 199) and
`clearAll` runs on logout (line 223) and on the Tweaks screen's cache clearing (`CacheRepositoryImpl.kt:25`); same window by
reading, not tested.

**Severity.** High: a completed `invalidate` is lost for the in-memory copy, and `get`, the cache's core
operation, keeps returning the invalidated value until the row's original expiry (as jadx F2 and h2 F1).

**Upstream.** Not found (issues and PRs searched for cache/invalidate/stale/refresh). Open PR #1274 rewrites `get`
but still stores the disk row in memory without a check (`if (diskRow != null) memoryCacheMutex.withLock {
memoryCache[key] = snapshot }`), and `invalidate` is unchanged.

**Files corrected.** `explanations/F2.md`: own-thread evidence and an "In the app" section added; all cited lines
checked (`TweaksViewModel.kt:983` and `CacheRepositoryImpl.kt:25` confirmed upstream). `stories/F2.json`: checked,
no change needed.

## F3. `DefaultDownloadOrchestrator`: a pause during the enqueue of the same download cancels no job

**Verdict: REAL-BUG, BUG-SC, severity high.**

**Source** (`kotlin-src/zed/rainxch/core/data/services/DefaultDownloadOrchestrator.kt`). `enqueue` publishes the
entry under `stateMutex` (101-119, `Queued` at 118), calls `maybeReclaimOrphanedPartials` (121, which takes
`stateMutex` at 151), launches the job on `appScope` (123-142) and records it in `activeJobs` only in a later
critical section (143-145). `cancel` (670-721) removes the job under the mutex (671) and cancels it (672), reads the
entry outside the mutex (674), asks the downloader to stop the transfer (679), joins the job (705) and writes
`Paused` for `Queued`/`Downloading`/`Paused` (707-712). Between lines 118 and 144 `cancel` finds no job; if the
transfer has not registered yet, `cancelDownload` stops nothing; `cancel` writes `Paused` and the job goes on
(`runDownload` sets `Downloading` without checking the stage, 200-206, and ends in `runInstall` for
`AlwaysInstall`, 375, 452). The trace (`out/verify-logs/FindingOrchestratorCancelTest.classic.log`) shows the job
(inline under `Unconfined`) at `updateEntry(Downloading)` and about to register its transfer, a switch, T2's
`activeJobs.remove: null` (671), `cancelDownload: false` (679), the `Paused` write (710-712), then the job's
registration and `activeJobs.put` (144). The forced switch happens because T2 holds the fake's monitor in the test's
own `cancelCalls()`; that only picks the switch point — the job can equally be slower there.

**The test setup cannot create the failure.**
- `Dispatchers.Unconfined` vs the app's `CoroutineScope(Dispatchers.IO + SupervisorJob())` (`SharedModule.kt:98-100`,
  injected at 327): under `Unconfined` the job's first steps run inside `enqueue` on the enqueuing thread; under IO
  the same steps run on a worker thread at the same moment, while the enqueuing thread has not reached line 143.
  Every interleaving of the test is one the IO schedule allows; IO only adds schedules (the job starting after the
  pause and overwriting `Paused` with `Downloading`). No code here depends on the thread's identity.
- Fake downloaders: the real `cancelDownload` (`DesktopDownloader.kt:550-560`, `AndroidDownloader.kt:564-575`, read
  upstream) cancels only ids registered when a transfer starts (`DesktopDownloader.kt:169-171`) and returns `false`,
  recording nothing, when none is registered — like `Transfers.cut`. A cut call fails at once in the real
  downloader too (`PartialAborted`, `DesktopDownloader.kt:379-383`, rethrown without retry at 200-201). The real
  path adds suspension points (`withContext(Dispatchers.IO)` in `cancelDownload`, `flowOn(IO)` in `download`),
  which widen the window.

**Evidence.** Re-run `FindingOrchestratorCancelTest.classic`: FAIL in 31 s, the agent's result
(`enqueue(): true, state(): Paused/transferring [1,1] ‖ cancel(): true`). New `VerifyOrchestratorOwnThreadTest.classic`:
`enqueue() ‖ cancel(), state()`; FAIL in 19 s with `cancel(): false, state(): Paused/transferring`: the trace shows
`activeJobs.remove: null` (671) and an empty map at 674, then the whole `enqueue` (publish, job registered,
`activeJobs.put`), then `cancel`'s write of `Paused` over the new entry (710-712). `cancel() = false` orders the pause
before the enqueue, after which the state must be `Downloading/transferring` or `absent/idle`; no order gives a
paused entry with a running transfer. Same root: `cancel`'s three steps and `enqueue`'s publish/record are separate
critical sections.

**Contract.** PR #1021 (merged 2026-10-18): "**Pause replaces cancel.**", "queued shows pause", and on the details
screen "a paused transfer renders as its own PAUSED state instead of a frozen progress bar"; the code's comment at
line 704: "The network call is only cut by cancelDownload above, so wait for the job after it, not before."

**In the app.** `enqueue` is called from the details screen (`DetailsViewModel.kt:2047, 2673`) and the library
(`AppsViewModel.kt:1357, 1897`) on `viewModelScope`, and through `resume` → `restart` → `enqueue` (lines 723-760)
from those screens and from the notification's Resume action; `cancel` from the same screens
(`DetailsViewModel.kt:1763`, `AppsViewModel.kt:437`) and from the notification's Pause action
(`DownloadCancelReceiver.kt:53-63`), which runs on the app's IO scope. So a pause and an enqueue can run on two
threads at once; two calls on the main thread overlap only when `enqueue` waits for a busy `stateMutex` at line 151
(progress updates of other downloads take it, 208-217) and the queued `cancel` gets the lock before line 143. The
window is short; the effect is a pause that is shown but not done, and an install the user tried to stop. By
reading (not tested): cancelling the caller of `enqueue` while it waits at line 143 (`DetailsViewModel.kt:1786`
before a discard, `AppsViewModel.kt:1616` in "cancel all updates") leaves a launched job that is never recorded,
which the following `discard` → `cancel` cannot stop either.

**Severity.** High: a pause (an update of the download's state) is lost; the download continues and installs.

**Upstream.** Not found (issues and PRs searched for pause/cancel/race/activeJobs). Open PR #1274 still records the
job in a second locked block after `launchDownload` (`enqueue` lines 54-78 at `e9ef6fb9`); open PRs #1288 and #952
touch the file but not `enqueue`/`cancel`'s job handling.

**Files corrected.** `explanations/F3.md`: the second variant and an "In the app" section (dispatchers, callers,
when two calls can overlap) added. `stories/F3.json`: checked, no change needed.

## Tool gaps (confirmed from the logs, not re-run)

- **Wall clock in a lambda breaks `sc`/`jmm` replay — genuine, known (spotube G1, `pitfall:clock`).**
  `CacheManager.get` reads `Clock.System.now()` (line 43, from line 46) and captures it in the lambda passed to
  `readRow` (line 69). `out/logs/FindingCacheInvalidateTest.jmm.log:12`: "Expected to replay event with label
  [0, 84] Write(@33::$currentTime, 1797098311255) but got Write(@33::$currentTime, 1797098313461)", then FAIL;
  `FindingCacheInvalidateTest.sc.log:12` the same, then TIMEOUT. spotube's verifier lists
  `kotlin.time.Clock.System.now()` among the clock sources that break replay. Not evidence either way.
- **`sc`/`jmm` too slow on kotlinx `Mutex` + `MutableStateFlow` + JSON code — genuine, known (L26).**
  `FindingHostTokenDeleteTest.{sc,jmm}.log` and `run1-enqueue-returns-id/FindingOrchestratorCancelTest.{sc,jmm}.log`:
  TIMEOUT at 120 s with no report, while `classic` fails in 16-31 s. The early `run1-two-tokens/...sc.log` "execution
  has hung" report shows the thread running inside Lincheck's `Injections.lock` (from `StateFlowImpl.updateState`),
  not parked: slowness, not a deadlock of the code.

## Runs (10 `hunt-*` calls, no jcstress, no herd: interleaving bugs)

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile repos/komi-store tests/VerifyOwnThreadTest.kt` | compiled | — |
| 2 | `hunt-run FindingHostTokenDeleteTest classic 120` | FAIL, 16 s | `out/verify-logs/FindingHostTokenDeleteTest.classic.log` |
| 3 | `hunt-run FindingCacheInvalidateTest classic 120` | FAIL, 17 s | `out/verify-logs/FindingCacheInvalidateTest.classic.log` |
| 4 | `hunt-run FindingOrchestratorCancelTest classic 120` | FAIL, 31 s | `out/verify-logs/FindingOrchestratorCancelTest.classic.log` |
| 5 | `hunt-run VerifyHostTokenOwnThreadTest classic 120` | TIMEOUT | `out/verify-logs/VerifyHostTokenOwnThreadTest.classic.log` |
| 6 | `hunt-run VerifyCacheOwnThreadTest classic 120` | FAIL, 11 s | `out/verify-logs/VerifyCacheOwnThreadTest.classic.log` |
| 7 | `hunt-run VerifyOrchestratorOwnThreadTest classic 120` | FAIL, 19 s | `out/verify-logs/VerifyOrchestratorOwnThreadTest.classic.log` |
| 8 | `hunt-compile repos/komi-store tests/VerifyOwnThreadTest.kt` | failed: compiling one file had overwritten `out/classes/META-INF/main.kotlin_module`, hiding `KomiSupport.kt`'s top-level functions | — |
| 9 | `hunt-compile repos/komi-store` (all tests) | compiled 8 files | — |
| 10 | `hunt-run VerifyHostTokenPostTest classic 120` | FAIL, 21 s | `out/verify-logs/VerifyHostTokenPostTest.classic.log` |

All runs with `HUNT_LOG_DIR=repos/komi-store/out/verify-logs`; compiles with
`HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -opt-in=kotlin.time.ExperimentalTime"`; JDK 17. No log contains
`VerifyError` or "Failed to retransform". The upstream files read for the callers were fetched with `curl` at the
pinned commit (and PR #1274's head) into `upstream/` and deleted afterwards; no git command was run.
