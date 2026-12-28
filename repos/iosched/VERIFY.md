# google/iosched — verification

Verifier of the third run, for `github:google/iosched@738e1e008096fad5f36612325275e80c33dbe436` (upstream sources,
class level), JDK 17. Brief: `selection/verify-run3.md`. Lincheck: the kit's build, the third-run Lincheck build (`lincheck-libs/LINCHECK_COMMIT`).
The repository is **archived** (GitHub API `repos/google/iosched`: `"archived": true`, `pushed_at`
2023-01-05T18:35:51Z), and the pinned commit is the head of its default branch `main`.
Library line numbers are of `kotlin-src/` (byte-identical to upstream, checked below); JDK line numbers are of
`openjdk/jdk17u` `ArrayList.java` and match the frames of the Lincheck traces.
To check the threads, I downloaded the 300 production Kotlin files of `mobile`, `shared`, `tv` and `ar` at the pinned
commit with `curl` (GET, `raw.githubusercontent.com`) into `upstream/`, and deleted it afterwards.
I ran no git commands.
2 of the 10 allowed `hunt-*` calls; no jcstress and no herd (plain-interleaving candidates).
The agent's logs are untouched; mine are in `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 a message added during a dismissal is lost; the list can be left as `[null, msg]`, and every later `addMessage` throws (BUG-SC) | **REAL-BUG** (BUG-SC, critical); the finding F2 merges into | Threads of both sides from the app's sources (DI modules, fragment, `FadingSnackbar`); the trace read step by step against `SnackbarMessageManager.kt` and JDK 17 `ArrayList`; the NPE path (`find` on slot 0) and the missing exception handler; contract quoted; `classic` re-run: FAIL, same interleaving. |
| F2 two concurrent `addMessage` calls lose a message or throw `ConcurrentModificationException` (BUG-SC) | **REAL-BUG** (BUG-SC, high); merge into F1 | `classic` re-run: FAIL, same lost-store interleaving; the random test's CME interleaving read (`Itr.hasNext` → switch → append → `checkForComodification`); same root cause and fix as F1. |
| Tool gap: `SnackbarMessageManagerTest.sc` TIMEOUT while minimizing | genuine, L26 (catalogued, open) | Read from the log without a re-run: "Invalid interleaving found, trying to minimize the scenario." then the 120 s timeout. |

## Merge decision: one finding, F1

F1 and F2 are one defect. `SnackbarMessageManager` changes the plain `ArrayList` `messages` (line 56) and runs the
check-then-act `loadNext` (lines 81-85) from `addMessage`'s coroutine on `Dispatchers.Default` (lines 61-79), with no
lock and no confinement. The cause is the same in both: commit `3ca052cc` moved the body of `addMessage` into
`coroutineScope.launch`. The fix is the same too: run the list and state updates on one thread (the main
dispatcher), or guard `messages` and `loadNext` with one lock.
They differ in the racing pair (worker ‖ main thread, worker ‖ worker) and in the outcome. That is the same situation
as easyexcel F2 (another effect, same fix site) and telegram F6 (same field, one fix), which this run merged.
So: **one finding (F1)**, titled for the whole defect, with F2's lost store and `ConcurrentModificationException` as a
section of `explanations/F1.md` ("Two adds at once"). `verdicts.json` keeps one entry per key (each was verified on
its own) and marks F2 `"merge_into": "F1"`. `F2.md` and `stories/F2.json` were checked and stay valid if the lead
keeps them apart.

## F1. A message added while the Snackbar is dismissed is lost, and the list can be left as `[null, msg]`

**Threads (the lead's check).** At the pinned commit:

- `addMessage` (SnackbarMessageManager.kt:61-79) puts its whole body inside `coroutineScope.launch` (line 62). The
  scope is the `@ApplicationScope` binding, `CoroutineScope(SupervisorJob() + defaultDispatcher)`
  (`mobile/.../di/AppModule.kt:72-77`), and `@DefaultDispatcher` is `Dispatchers.Default`
  (`mobile/.../di/CoroutinesModule.kt:34-36`). No other binding of `@ApplicationScope` exists in any source set.
  `Dispatchers.Default` always dispatches, so the body runs on a Default worker, whatever thread calls it.
  The callers are `ScheduleViewModel.kt:139`, `SessionDetailViewModel.kt:138, 257, 284, 306, 336`,
  `FeedViewModel.kt:136, 156`, `EventInfoViewModel.kt:83`, `OnSessionStarClickDelegate.kt:76, 99` and
  `MainActivity.kt:267` (grep over the downloaded production sources).
  Each call launches its own coroutine. The body also suspends in `isSnackbarStopped()` (line 104; DataStore
  `data.map{…}.first()`, `PreferenceStorage.kt:157-158`), so two bodies can run at the same time on two workers.
- `removeMessageAndLoadNext` (lines 87-93) has one caller, the `dismissListener` of `setupSnackbarManager`
  (`SnackbarMessageFragmentExtensions.kt:50-52`). `FadingSnackbar.show` calls it from `postDelayed(showDuration)`
  (`FadingSnackbar.kt:78-81`), which runs on the view's UI thread. The collector that shows the message runs in
  `viewLifecycleOwner.lifecycleScope` (`UiUtils.kt:60-69`), on the main dispatcher.
  `processDismissedMessage` (lines 95-101) changes nothing in the list.

So in the shipped app, the list is changed on a Default worker (`messages.add`, line 74) and on the main thread
(`messages.removeAll`, line 88), and on two Default workers at once. The scout's account is correct. The race came
with `3ca052cc` (2021-05-09, "Moving from SharedPreferences to DataStore"): its diff of
`SnackbarMessageManager.kt` (GitHub API, GET) wraps the formerly synchronous body in `coroutineScope.launch`.

**Source and trace.** `out/verify-logs/FindingSnackbarDismissRaceTest.classic.log` has the same interleaving as the
agent's log (the "following interleaving" sections are identical):
`add(2): ok`, then `dismiss(): 2 ‖ add(3): ok`, then `current(): null`, `add(4): NullPointerException`.
Thread 2 (the worker) runs `messages.add(msg3)` (line 74). In `ArrayList.add(E)` it reads `elementData` and
`size ➜ 1` (ArrayList.java:466-467), then the checker switches.
Thread 1 (the main thread) runs `removeAll` (line 88; kotlin-stdlib `filterInPlace`, MutableCollections.kt:284-296).
That ends in `ArrayList.remove(0)` → `fastRemove`, which writes `size = 0` and `Array#2[0] = null` (ArrayList.java:508,
637-642). Message 2 was shown, so the main thread then stores null as the current message, and `loadNext` stores null
again (lines 89-92, 81-85).
Thread 2 resumes with its stale `s = 1`. It writes `Array#2[1] = msg3` and `size = 2` (ArrayList.java:455-456): the
list is `[null, msg3]`. Its `loadNext` sees nothing shown and shows `messages.firstOrNull()` (lines 82-83), which is
the null in slot 0.
In the post part, `add(4)` passes the size check (line 65). `find` then reads slot 0 and calls `requestChangeId` on
null: `SnackbarMessage.getRequestChangeId(): threw NullPointerException at …invokeSuspend(SnackbarMessageManager.kt:71)`.
The exception reaches the scope's `CoroutineExceptionHandler` (`JobSupport` → `handleJobException` →
`handleCoroutineException`).
Every step is an ordinary interleaving of plain `ArrayList` code and the `StateFlow`'s atomic state. No relaxed
memory is involved, and no shape of addendum §B1/§B3 applies. The manager and its scope are built per invocation.
The static `ThreadLocal` the test uses to record the coroutine's exception only reports it; the NPE itself is thrown
by the library's line 71 in the trace.

**Crash path and severity (the lead's check).** Nothing removes the null afterwards. The list's only remover is
`removeAll { it == shownMsg }` for a shown message, and nothing is shown. The current value is null, so the
fragment's collector returns at `if (message == null)` (`SnackbarMessageFragmentExtensions.kt:35`).
Every later `addMessage` therefore throws `NullPointerException` at line 71, while `messages.size` (2) is below
`MAX_ITEMS`.
The app installs no `CoroutineExceptionHandler` and no default uncaught-exception handler (grep over every
production source set: no hits). The scope's `SupervisorJob` keeps the exception from cancelling the scope, but
kotlinx.coroutines then hands it to the worker thread's uncaught-exception handler, and on Android that handler
ends the process.
So the reproducer shows three things: message 3 is lost, the structure's state is corrupted for good (a null element
counted in `size` of a `List<SnackbarMessage>`), and the next `addMessage` crashes the app.
Severity **critical**: "data … corrupted", and permanently so; every later call of the core operation throws. This is
consistent with this run's keycloak F1 (a registry left inconsistent, a later removal throws NPE) and high-scale-lib
F4 (content corrupted). The only thing that resets the corruption is the crash itself, because the `@Singleton` is
rebuilt with the process.
The `sc`/`jmm` failures of the same scenario (agent's logs, `add(4): ok`, `current(): null`) are a second, milder
outcome: the main thread's `loadNext` stores its stale null over the worker's message 3, and message 3 waits until
another message is added.

**Contract.** SnackbarMessageManager.kt:34-38: "A single source of Snackbar messages related to reservations. / Only
shows one Snackbar related to one change across all screens / Emits new values on request (when a Snackbar is
dismissed and ready to show a new message)". The upstream unit test `addTwoMessages_OrderMaintained_NullWhenNoMore`
(`mobile/src/test/.../ui/messages/SnackbarMessageManagerTest.kt:65`) adds two messages, dismisses the first and
asserts that the second is shown.
The KDoc does not say "thread-safe", but the contract is evident and the test does not break a usage protocol. The
class itself moves `addMessage`'s body to `Dispatchers.Default` (line 62), while its only dismissal path is the
UI thread. The concurrency comes from the class's own wiring, not from a client (addendum §B4: "evidently used" as
thread-safe).

**Test faithfulness.** The test's `DirectDispatcher` runs the launched body in the operation's thread, which stands for
the Default worker. The fake preferences return `false` without suspending, so `shouldSnackbarBeIgnored` is
`false && …`, as in the app with the switch off.
`dismiss` copies the fragment: read the shown message, call `removeMessageAndLoadNext` with it. It runs only on one
thread (F1) or in the post part (F2), like the single main thread.
The copied files are byte-identical to upstream. kotlinx-coroutines 1.7.3 (the app pins 1.6.0) only provides `launch`
here; the racing code is the library's and `java.util.ArrayList`.

**Stubs (the lead's check).** I compared every file of `kotlin-src/` with the pinned commit: all are byte-identical
except the two stubs below. `R.java` and `Timber.kt` have no upstream counterpart.

| Stub | Upstream | Faithful for the tests? |
|---|---|---|
| `java-src/.../iosched/R.java` (`R.string.dont_show` only) | generated by the Android build | Yes. The value only feeds `msg.actionId == R.string.dont_show` (lines 96, 104). The tests use `actionId = null`, and `isSnackbarStopped()` is `false` first anyway, so the comparison never decides anything. |
| `kotlin-src/timber/log/Timber.kt` (no-op `e`, `d`) | the Timber library | Yes. `Timber.e` runs only when `messages.size > MAX_ITEMS` (line 66), which the scenarios never reach. Logging has no effect on state. |
| `kotlin-src/.../shared/data/db/AppDatabase.kt` | `RoomDatabase` subclass with `@Database` and `buildDatabase(Context)` | Yes. It keeps the three abstract DAO getters, the only members `ConferenceDataRepository` calls (lines 130, 138, 146). It drops the Room supertype and the Android builder; the tests pass in-memory DAOs. Used only by the `ConferenceDataRepositoryTest` (NO-FINDING). |
| `kotlin-src/.../shared/util/TimeUtils.kt` (`ConferenceDays = emptyList()`) | `listOf(ConferenceDay(ZonedDateTime.parse(BuildConfig…)))` and more | Yes. Only `getConferenceDays()` (line 149) reads it, and no test calls it. |

**Upstream.** Not found. The issue and PR searches of google/iosched (GitHub API, GET) for `SnackbarMessageManager`,
`snackbar`, `ConcurrentModificationException`, `NullPointerException` and `addMessage` returned 0 results, except one
unrelated 2014 issue (#55, a video-library spinner crash). Code search does not index the archived repository. The
repository is archived, and `main` is still 738e1e00, so the bug is in the last version and will not be fixed upstream.

## F2. Two concurrent `addMessage` calls lose a message or throw `ConcurrentModificationException`

**Trace.** `out/verify-logs/FindingSnackbarConcurrentAddTest.classic.log` has the same interleaving as the agent's
log: `add(2): ok ‖ add(3): ok`, then `dismiss(): 2`, `current(): null`.
Thread 2's `ArrayList.add` reads `elementData ➜ Array#1` (the shared empty array) and `size ➜ 0` (ArrayList.java:467).
It calls `grow()`, which installs a 10-slot `Array#2` (line 454), and writes `Array#2[0] = msg3` (line 455), then the
checker switches.
Thread 1 runs `add(2)` whole. The size is still 0, so `find` sees nothing, and `add` writes `Array#2[0] = msg2` and
`size = 1`. `loadNext` shows message 2.
Thread 2 then writes `size = 1`. Message 3 is gone, and dismissing message 2 leaves nothing to show. In every
sequential order the list holds both messages and the dismissal shows the other one.
The random test's `classic` failure (`out/logs/SnackbarMessageManagerTest.classic.log`, `add(2): ok ‖
add(2): ConcurrentModificationException`): thread 2 calls `Itr.hasNext()` in `find` (line 70) and is switched out
before it reads `size`. Thread 1 appends (modCount 1, size 1). Thread 2 reads `size ➜ 1` (ArrayList.java:962), and
`next()` → `checkForComodification` throws (ArrayList.java:967, 1012-1013).
The exception escapes the coroutine just like F1's NPE: an app crash. Note that the CME needs no distinct messages;
it happens even when two view models report the same change.
The agent's `jmm` result for this scenario (`dismiss(): null`) relies on a backwards plain read (JAM21-only). It adds
nothing, since the scenario fails under interleavings.

**Contract, threads, upstream.** As F1 (two bodies overlap because each call launches its own coroutine on
`Dispatchers.Default` and suspends in the DataStore read).
**Severity** on its own: **high** (a message is lost, or a core operation throws, uncaught: an app crash). Nothing is
left corrupted: the list stays consistent, with one entry missing.
**Merge into F1.**

## Tool gaps

- **`SnackbarMessageManagerTest.sc` TIMEOUT (L26).** `out/logs/SnackbarMessageManagerTest.sc.log`: scenario 1
  (`current() ‖ current(); add(2) ‖ add(2)`) → "Invalid interleaving found, trying to minimize the scenario.", two
  minimization steps printed, then `HUNT_RESULT … method=sc status=TIMEOUT millis=120000`. So `sc` found the failure,
  and only the minimization ran out of time. The minimized two-operation finding tests need 45 s and 107 s under
  `sc`, while `classic` needs 8 s. Every operation runs kotlinx.coroutines' CAS-based `launch`/`JobSupport` machinery.
  That is catalogued defect L26 ("Lock-based code and CAS retry loops are slow under the experimental strategy",
  open; `GUIDE-RUN3.md` §1 lists it as partly fixed). It is not new and not a regression, so it needs no reproducer.
- No `VerifyError` and no "Failed to retransform" in any log (agent's or mine). The `[WARN] Irreducible CFG detected
  for kotlinx.coroutines.flow.StateFlowImpl::collect` concerns `collect`, which no test calls.

## Files changed by the verifier

- `explanations/F1.md`: the brief now covers both racing pairs, plus a new section "Two adds at once" (F2's lost store
  and CME, merged), the upstream test's line number, and the one fix. Every line number was checked against
  `kotlin-src/`, the downloaded upstream files and jdk17u `ArrayList.java`.
- `stories/F1.json`: step 7 (`firstOrNull()` returns the null slot) was marked `stale`, but it is not a stale read;
  it is now marked `bad`. `--check-story`: F1 9 steps, 0 problems; F2 8 steps, 0 problems.
- `explanations/F2.md`, `stories/F2.json`: checked, unchanged.

## Runs

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-run repos/iosched FindingSnackbarDismissRaceTest classic 120` | FAIL (8.0 s); `add(4): NullPointerException`, the agent's interleaving | `out/verify-logs/FindingSnackbarDismissRaceTest.classic.log` |
| 2 | `hunt-run repos/iosched FindingSnackbarConcurrentAddTest classic 120` | FAIL (8.0 s); `current(): null` after `dismiss(): 2`, the agent's interleaving | `out/verify-logs/FindingSnackbarConcurrentAddTest.classic.log` |
