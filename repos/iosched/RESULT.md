# google/iosched — github:google/iosched@738e1e008096fad5f36612325275e80c33dbe436 (upstream sources, class level)

The Google I/O Android app is not published as a library. The classes under test were copied unmodified from the
pinned commit (the default branch `main`; the repository is archived, last push 2023-01-05) into `kotlin-src/` and
compiled with `hunt-javac` (Kotlin 2.2; the app uses Kotlin 1.6.10). Their dependencies come from Maven Central and
Google Maven (`coordinates.txt`, `fetch-commands.txt`); one AAR (`lifecycle-livedata-core`, for `MutableLiveData` in
`Result.kt`) was downloaded with `curl` and its `classes.jar` put into `lib/`. kotlinx-coroutines is the 1.7.3 of
the Lincheck classpath (the app pins 1.6.0; `StateFlowImpl.value` and `launch` behave the same here).
JDK 17. 9 of the 18 `hunt-*` calls used (1 fetch, 1 javac, 2 compiles, 5 `hunt-run-class`).

## Scope

The repository's own production code is the `mobile`, `shared` and `model` Gradle modules (405 Kotlin files, 302
of them under `src/main`, no Java; the other modules are benchmarks, test helpers, `buildSrc` and an `ar` module
with one Activity). The survey grep of `GUIDE-RUN3.md` §2 over `src/main`, `src/staging` and `src/debugRelease` of
these modules and `ar` (the guide's path filter had to be changed: every path contains `/samples/`) hits five files:
`AlarmBroadcastReceiver.kt` (7, all `notify`/`NotificationChannel`), `FirebaseAuthStateUserDataSource.kt` (2,
`@Volatile`), `ConferenceDataRepository.kt` (2, `synchronized`), `MapVariantAdapter.kt` (2, `notifyItemChanged`) and
`SignInHandler.kt` (1, a comment). A second pass looked for shared mutable state that the grep cannot see:
`private var` / mutable collections in singletons and repositories, `object` declarations, and code that runs on
`Dispatchers.Default`/`IO` through `launch`/`withContext`. That pass found `SnackbarMessageManager`, whose
`addMessage` body runs on `Dispatchers.Default` and mutates a plain `ArrayList` that the main thread also mutates.

Tested (2 structures):
- `ui.messages.SnackbarMessageManager` (mobile): the app-wide `@Singleton` queue of Snackbar messages, category (c)
  of `GUIDE-RUN3.md` §2.3: check-then-act on a plain `ArrayList` and a `MutableStateFlow` from two threads. The class
  comment states the contract (lines 33-42): "A single source of Snackbar messages related to reservations. Only
  shows one Snackbar related to one change across all screens. Emits new values on request (when a Snackbar is
  dismissed and ready to show a new message)". Threads: `addMessage` (lines 61-79) runs its body in
  `coroutineScope.launch` on the `@ApplicationScope` scope, which the app builds as
  `CoroutineScope(SupervisorJob() + defaultDispatcher)` with `Dispatchers.Default` (`AppModule.kt:72-77`,
  `CoroutinesModule.kt:36`); its suspending DataStore read (`isSnackbarStopped`, line 104) resumes on a worker.
  `removeMessageAndLoadNext` (lines 87-93) runs on the main thread from `FadingSnackbar`'s `postDelayed` dismiss
  timer (`FadingSnackbar.kt:77-81`, `SnackbarMessageFragmentExtensions.kt:50-52`). The tests give the scope a
  direct dispatcher (the launched body runs in the calling thread, i.e. on the Lincheck thread that stands for the
  worker) and a `CoroutineExceptionHandler` that records the exception that ends the body (`tests/IoschedSupport.kt`).
  `add` may run in parallel with anything (one worker per call); `dismiss` (read the shown message, then
  `removeMessageAndLoadNext` with it, as the fragment does) is in the non-parallel group `main`.
- `shared.data.ConferenceDataRepository` (shared): the `@Singleton` cache of the conference data, category (b)/(a):
  `synchronized(loadConfDataLock)` ("Prevents multiple consumers requesting data at the same time", lines 61-62)
  around the cache and the full-text-search tables, plus an unlocked plain read of the cache field in
  `currentConferenceDataVersion` (lines 46-49). Refresh runs on the IO dispatcher (`RefreshConferenceDataUseCase.kt:
  28-35`), offline reads come from the session, tag, codelab and speaker repositories. Tested with in-memory fakes of
  the two data sources and of the Room database (stub below). Not tested: `latestException` and
  `latestUpdateSource`, plain fields written outside the lock (lines 68, 73, 85-88): no production code reads them and
  nothing promises that they change together with the cache.

Left out: see the inventory. Everything else with threads is Firebase/Firestore/Android glue (listeners, flows,
services) or kotlinx.coroutines/Room/OkHttp used as black boxes; none of it has its own coordination beyond the rows
below.

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.google.samples.apps.iosched.ui.messages.SnackbarMessageManager` | queue | plain `ArrayList` + `MutableStateFlow` check-then-act (`loadNext`); `addMessage` body launched on `Dispatchers.Default`, `removeMessageAndLoadNext` on the main thread; no lock | `tests/SnackbarMessageManagerTest.kt`, `tests/FindingSnackbarDismissRaceTest.kt` (F1), `tests/FindingSnackbarConcurrentAddTest.kt` (F2) |
| `com.google.samples.apps.iosched.shared.data.ConferenceDataRepository` | cache | `synchronized(loadConfDataLock)` around a plain cache field and the FTS inserts; unlocked plain read in `currentConferenceDataVersion`; plain meta fields written outside the lock; `MutableSharedFlow(replay = 1).tryEmit` | `tests/ConferenceDataRepositoryTest.kt` |
| `com.google.samples.apps.iosched.shared.data.signin.datasources.FirebaseAuthStateUserDataSource` | other (duplicate filter) | `@Volatile lastUid`, check-then-act in the `map` of a `callbackFlow(...).shareIn(...)` | no: the check runs in the single collector of the shared flow (serial); needs a `FirebaseAuth` (final class of the Firebase SDK) |
| `com.google.samples.apps.iosched.shared.domain.auth.ObserveUserAuthStateUseCase` | state machine | plain `observeUserRegisteredChangesJob` (cancel, then `externalScope.launch`) inside a `callbackFlow` collector | no: one collector (serial); flow/suspend API over Firebase data sources (coroutine replay pitfalls of `GUIDE-RUN3.md` §6) |
| `com.google.samples.apps.iosched.shared.data.config.RemoteAppConfigDataSource` | cache | plain `mutableMapOf` `times`, rewritten by Firebase completion listeners, read by `getTimestamp` | no: needs `FirebaseRemoteConfig`; the listeners run on the main thread and only replace values of a fixed key set |
| `com.google.samples.apps.iosched.shared.time.DefaultTimeProvider` | other (global override) | `object` with a plain `delegate` field | no: static singleton state (addendum B3); set only from debug settings |
| `com.google.samples.apps.iosched.shared.result.Event` | other (consume-once flag) | plain `hasBeenHandled` check-then-act | no: not used by any production class at this commit |
| `AuthenticatedUserRegistration`, `ConferenceDataDownloader` (shared) | lazy init | `by lazy` (kotlin `SynchronizedLazyImpl`) for an `OkHttpClient` | no: delegates to the Kotlin stdlib |
| `FirestoreUserEventDataSource`, `FirestoreRegisteredUserDataSource`, `FcmTokenUpdater`, `NotificationAlarmUpdater` (shared) | other | `callbackFlow` over Firestore listeners, `externalScope.launch`; no shared mutable state of their own | no: Firestore/Android, nothing of their own to coordinate |

## Results

Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations, 1 before, 1 after. Finding tests: one custom
scenario, up to 5000 invocations. Checker timeout 120 s. `hunt-run-class` runs `jmm`, then `sc` if `jmm` fails, then
`classic` if `sc` fails or times out.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SnackbarMessageManagerTest | com.google.samples.apps.iosched.ui.messages.SnackbarMessageManager | add(2..3) (parallel), dismiss (group main), current | FAIL | TIMEOUT | FAIL | BUG-SC (F2) |
| FindingSnackbarDismissRaceTest | com.google.samples.apps.iosched.ui.messages.SnackbarMessageManager | add(2); dismiss ‖ add(3); current, add(4) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSnackbarConcurrentAddTest | com.google.samples.apps.iosched.ui.messages.SnackbarMessageManager | add(2) ‖ add(3); dismiss, current | FAIL | FAIL | FAIL | BUG-SC (F2) |
| ConferenceDataRepositoryTest | com.google.samples.apps.iosched.shared.data.ConferenceDataRepository | refresh, offline, version, searchIndex | not run | not run | PASS | NO-FINDING |

- SnackbarMessageManagerTest: `classic` minimized to `add(2) ‖ add(2)` with results `ok | ConcurrentModificationException`
  (the second worker's `find` iterator saw the first worker's append; F2). `sc` found an invalid interleaving in
  scenario 1 and was still minimizing when the 120 s ran out. `jmm` minimized to the same `add(2) ‖ add(2)`, with
  `ok | ArrayIndexOutOfBoundsException` (a relaxed-memory variant: the second worker reads the new `size` but the old,
  empty `elementData`); since the class fails under interleavings, this adds nothing.
- ConferenceDataRepositoryTest: "No failure found: 8 scenarios, 38 invocations (fewest in one scenario: 3);
  exploration exhausted in 8 of 8 scenarios". The low count is real: every write is under the one monitor, so an
  execution is fixed by the lock order and by which cache value the unlocked `version()` reads. The search index and
  the cache always agree, and `version()` never returned a value that no order explains (the cache holds `ConferenceData`
  with final fields only, so a racy read sees a complete object).

## Findings

Both findings have the same root cause: `SnackbarMessageManager` mutates the plain `messages` list and does
check-then-act on `_currentSnackbar` from `addMessage`'s coroutine on `Dispatchers.Default`, with no lock and no
confinement. They are reported separately because they need different threads (worker ‖ main thread; worker ‖
worker) and fail differently. The race came in with upstream commit `3ca052cc` ("Moving from SharedPreferences to
DataStore", 2021-05-09), which wrapped the body of `addMessage` in `coroutineScope.launch`; before it, `addMessage`
ran on the caller's (main) thread. One fix covers both: run the body on the main dispatcher (or guard `messages` and
`loadNext` with one lock).

### F1. A message added while the Snackbar is dismissed is lost, and the list can be left corrupted so that every later `addMessage` throws — BUG-SC
- Test: `tests/FindingSnackbarDismissRaceTest.kt`; logs: `out/logs/FindingSnackbarDismissRaceTest.{classic,sc,jmm}.log`.
  A first run without the post-part `add(4)` gave the same failures (`out/logs-first/`). Plain-language write-up:
  `explanations/F1.md`, `stories/F1.json`.
- Scenario and results. `classic`:

  | Thread 1 (main thread) | Thread 2 (worker) |
  |---|---|
  | init: add(2): ok | |
  | dismiss(): 2 | add(3): ok |
  | post: current(): null; add(4): NullPointerException | |

  `sc` and `jmm` (same scenario, another interleaving): `dismiss(): 2 ‖ add(3): ok`, then `current(): null`,
  `add(4): ok`.
  In either sequential order message 3 is shown after the parallel part (the dismissal promotes it, or the add finds
  nothing shown and shows it), and `add(4)` succeeds.
- Explanation (classic trace). The worker's `messages.add(msg3)` (SnackbarMessageManager.kt:74) enters
  `ArrayList.add`, which copies `size` = 1 into its parameter `s` (ArrayList.java:466-467). The main thread's
  `removeAll { it == shownMsg }` (line 88; kotlin-stdlib `filterInPlace`, MutableCollections.kt:284-296) removes
  message 2: `size` = 0 and slot 0 = null (ArrayList.java:637-642); then `_currentSnackbar.value = null` and
  `loadNext` stores null again (lines 89-92, 81-85). The worker resumes with the stale `s`: `elementData[1] = msg3;
  size = 2` (ArrayList.java:455-456), so the list is `[null, msg3]`. Its `loadNext` shows `messages.firstOrNull()`,
  the null in slot 0. Nothing is shown, and every later `addMessage` dies in `find` on the null element
  (`it.requestChangeId`, lines 70-71). The app's scope has no `CoroutineExceptionHandler` (none in the code base), so
  on Android the exception reaches the worker's uncaught-exception handler and ends the process.
  The `sc`/`jmm` trace is the pure check-then-act in `loadNext`: the main thread reads "nothing shown" and
  `firstOrNull()` = null from the empty list, the worker appends message 3 and shows it, and the main thread's
  `_currentSnackbar.value = null` (line 83) overwrites it; message 3 waits until another message is added.
  All accesses are plain (the list) or atomic (`StateFlowImpl._state`); the failure needs no reordering.
- Contract: SnackbarMessageManager.kt:36-38 "Only shows one Snackbar related to one change across all screens …
  Emits new values on request (when a Snackbar is dismissed and ready to show a new message)"; the upstream test
  `addTwoMessages_OrderMaintained_NullWhenNoMore` (SnackbarMessageManagerTest.kt:65) expects the pending message to be
  shown after the dismissal. Who calls what from which thread: `AppModule.kt:72-77`, `CoroutinesModule.kt:36`,
  `FadingSnackbar.kt:77-81`.
- Hardware: not needed (plain interleaving). herd: not run (plain interleaving).
- Upstream: not found (GitHub issue search "SnackbarMessageManager", "ConcurrentModificationException", "snackbar"
  in google/iosched: 0 results). The repository is archived; the pinned commit is the last one.
- Confidence: high that the race exists in the unmodified class (three checkers; the threads are the app's own
  main thread and `Dispatchers.Default`). Medium for frequency: the window is a few instructions inside
  `ArrayList.add` / `loadNext`, and it opens only when a message arrives while a Snackbar's timer fires.

### F2. Two concurrent `addMessage` calls lose a message or end with `ConcurrentModificationException` — BUG-SC
- Test: `tests/FindingSnackbarConcurrentAddTest.kt`; logs: `out/logs/FindingSnackbarConcurrentAddTest.{classic,sc,jmm}.log`;
  the random `tests/SnackbarMessageManagerTest.kt` found the exception variant (`out/logs/SnackbarMessageManagerTest.classic.log`).
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`classic` and `sc`):

  | Thread 1 (worker A) | Thread 2 (worker B) |
  |---|---|
  | add(2): ok | add(3): ok |
  | post: dismiss(): 2; current(): null | |

  Random test, `classic`: `add(2): ok ‖ add(2): ConcurrentModificationException`.
  In either sequential order both messages are pending, and dismissing the shown one shows the other.
- Explanation (classic trace). Worker B's `ArrayList.add` copies `size` = 0, grows the shared empty array to a
  10-slot array, installs it and stores message 3 in slot 0 (ArrayList.java:453-455, 466-467), then pauses before
  `size = s + 1`. Worker A runs its whole body: `size` is still 0, `find` sees nothing (lines 65, 70-72),
  `ArrayList.add` copies 0 and stores message 2 in slot 0, over message 3, and writes `size` = 1; `loadNext` shows
  message 2. Worker B writes `size` = 1. Message 3 is gone. In the exception variant, worker B is inside `find`'s
  iterator when worker A appends, and `Itr.next()` throws `ConcurrentModificationException`
  (ArrayList.java:966-967, 1011-1013); the coroutine ends with it, which on Android ends the process.
  `jmm` reports `dismiss(): null, current(): null` for the same scenario through an execution that needs a backwards
  plain read (worker B reads slot 0 as message 2 in `find` and later as null in `firstOrNull`); that execution is
  JAM21-only, but the scenario already fails under interleavings.
- Contract: as F1 (SnackbarMessageManager.kt:36-38; upstream test SnackbarMessageManagerTest.kt:65, which adds two
  messages and expects both to be shown in turn). Two `addMessage` bodies can overlap: each call launches its own
  coroutine on `Dispatchers.Default`, and its DataStore read (line 104) suspends and resumes on any worker. Many view
  models add messages, and in the two-pane schedule `ScheduleViewModel.kt:139-146` and
  `SessionDetailViewModel.kt:138-145` both add one when the user's reservation data reports a change.
- Hardware: not needed (plain interleaving). herd: not run.
- Upstream: not found (as F1).
- Confidence: high for the race (three checkers); medium for frequency (two adds must overlap within microseconds).

## Tool gaps and limitations met

- `SnackbarMessageManagerTest.sc` timed out (120 s) while minimizing a failing scenario it had already found:
  every invocation runs kotlinx.coroutines' `launch` machinery, which is slow under the event-structure checker
  (L26, partly fixed). The minimized finding tests run in 40-110 s under `sc`.
- No `VerifyError` and no "Failed to retransform" in any log. The coroutine launched from a test operation runs on the
  operation's own thread (direct dispatcher, no parent `Job`), and `sc`/`jmm` replayed it without the divergence
  that `GUIDE-RUN3.md` §6 describes for coroutines resumed on other threads.

## Notes

- Stubs (not upstream; listed per `GUIDE-RUN3.md` §3), all for code whose behaviour the tests do not use:
  `java-src/com/google/samples/apps/iosched/R.java` (the generated resource class; only `R.string.dont_show`),
  `kotlin-src/timber/log/Timber.kt` (two logging calls), `kotlin-src/com/google/samples/apps/iosched/shared/data/db/
  AppDatabase.kt` (the Room database without its `RoomDatabase` supertype and its Android builder; the tests pass an
  in-memory fake of the three DAOs), `kotlin-src/com/google/samples/apps/iosched/shared/util/TimeUtils.kt`
  (`ConferenceDays`, used only by `getConferenceDays()`, which is not called).
- Copied unmodified: `SnackbarMessageManager.kt`, `SnackbarMessage.kt` (mobile); `PreferenceStorage.kt`,
  `CoroutinesQualifiers.kt`, `StopSnackbarActionUseCase.kt`, `CoroutineUseCase.kt`, `Result.kt`,
  `ConferenceDataRepository.kt`, `ConferenceDataSource.kt`, the six `db/*Fts*` files (shared); the whole `model`
  module.
- The test scope's `CoroutineExceptionHandler` only records the exception (a recording observer); the app's scope
  has none. The direct dispatcher stands for the `Dispatchers.Default` worker; the fake preferences return
  "not stopped" without suspending.
- JDK line numbers are from `openjdk/jdk17u` `ArrayList.java` and match the frames of the Lincheck traces (JDK
  17.0.21); `filterInPlace` is the same code in kotlin-stdlib 1.6.10 (the app's) and 2.2.0 (the run's).
- `upstream/` was deleted after the run; `upstream-files.txt` lists the repository's source files.
