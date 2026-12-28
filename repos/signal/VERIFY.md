# Verification — signalapp/Signal-Android @ a012ce59ad3838d4fa90c0e899cf4c59774abb6f

Verifier of the third run. Sources re-read in `kotlin-src/` and `java-src/` (copies of the pinned commit);
the app's call sites were read in a temporary sparse clone (`upstream/`, same commit, since deleted).
`git ls-remote` on 2026-12-12 shows `main` still at a012ce59, so all four classes are unchanged at the head of `main`.
JDK 17. 7 `hunt-*` calls of 10: four `classic` re-runs, one compile of four new files, two runs of new tests. No jcstress, no herd
(every candidate is an interleaving bug; no relaxed access is involved).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ResettableLazy.getValue()` returns the marker → `ClassCastException` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 24–43; KDoc and upstream test; `classic` re-run FAIL; app reach: `resetNetwork()` on background threads while jobs read `networkModule` |
| F2 `SettableFuture` listener notified twice (BUG-SC) | **REAL-BUG** (BUG-SC, low) | source lines 55–145; no written contract, evident one (Guava, line 124, sibling `ListenableFutureTask`); `classic` re-run FAIL; every app caller completes on the main thread |
| F3 `EventBus.subscribeSticky ‖ postSticky`: stale or duplicate sticky event (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source lines 53–76, 117–139, `MainThreadPoster`; `classic` re-run FAIL (POSTING `[2, 1]`); new `MAIN`-mode test, `classic` FAIL `[2, 2]`; all 15 app `subscribeSticky` calls use `MAIN` |
| F4 `KeyValueStore` listeners hear two writes in the opposite order (BUG-SC, weak contract) | **BY-DESIGN** | source lines 132–180, 297–306; KDoc promises no order; `classic` re-run FAIL (behaviour real) |
| Tool gap: classic replay warnings / TIMEOUT on HashMap walks | L24 (b), genuine, known | log check: 601 warnings with default loop settings, 0 with `loopIterationsBeforeThreadSwitch = 100` |
| Tool gap: `KeyValueStoreTest.sc` "Invalid interleaving found", cut off | nothing reproducible (L26) | new `ToolGapKeyValueStoreScRerunTest.sc`: PASS, exhausted, 7 executions in 141 s |

## F1. `ResettableLazy.getValue()` returns its private "not initialized" marker when `reset()` runs between the check and the return

**Source** (`kotlin-src/org/signal/core/util/ResettableLazy.kt`). The value is one `@Volatile` field (lines 25–26),
initially the private marker `UNINITIALIZED = Any()` (line 58). `getValue` reads the field on line 29, and if it is the
marker, initializes under `synchronized(this)` (lines 30–34); then it reads the field **again** on line 38,
`return value as T` (an unchecked cast of an erased `T`). `reset()` writes the marker on line 42 without the lock.
A `reset()` between line 29 (or the monitor exit after line 34) and line 38 makes `getValue` return the marker; the
`checkcast` in the delegated property's getter throws. The agent's explanation is correct.

**Contract.** "Identical to Kotlin's built-in [lazy] delegate, but with a `reset` method that allows the value to be
reset to it's default state (and therefore recomputed upon next access)." (lines 10–13). Kotlin's default `lazy`
never returns anything but a computed value, and the marker is private. Upstream's own test
`core/util-jvm/src/test/java/org/signal/core/util/ResettableLazyTests.kt` ("ensure synchronization works", five threads
reading one lazy) shows the class is meant for concurrent use.

**Checker artefacts.** None: two threads, volatile and locked accesses only, no static state of the test (the marker is
a companion constant loaded in the companion `init`). The `[WARN] Failed to get object field offset for field arg$1` is
the captured receiver of the initializer lambda and does not change the trace.

**Evidence.** `classic` re-run FAIL in 7 s (`out/verify-logs/FindingResettableLazyResetTest.classic.log`):
`get(): 1` before; `get(): ClassCastException ‖ reset()`; `get(): 2` after; trace `value ➜ 1` (line 29), switch,
`reset()`, `value ➜ Object#1` (line 38), `ClassCastException: class java.lang.Object cannot be cast to class
java.lang.Number`. The agent's `sc` and `jmm` fail with the same result.

**Reach in the app** (read at a012ce59). `AppDependencies.resetNetwork()` (`AppDependencies.kt:521-525`) resets
`_libsignalNetwork` and `_networkModule`. It runs on background threads: `IncomingMessageObserver.kt:153` (proxy change),
`:684` and `:723` (self-identity change in a message batch), `AttachmentUploadJob.kt:259` (repeated stream resets),
`FcmRefreshJob`, `SignalProxyUtil.kt:38, 52, 64`. Jobs and other threads read `networkModule` through the getters of
`AppDependencies.kt:333-345` (`signalServiceNetworkAccess`, `protocolStore`, `signalServiceMessageSender`, …).
`NetworkDependenciesModule.resetProtocolStores()` (lines 329–331) resets two more `ResettableLazy`s. A read in the window
throws `ClassCastException`: high severity (a core read throws; uncaught, it crashes the app).
By reading only (not tested): a `reset()` while another thread runs the initializer is lost, because line 32 then
overwrites the marker with a value computed before the reset.

**Upstream.** Issue search `ResettableLazy`: 0 results. Last change of the file: e162eb27c7 (2026-01-08, module move).
Not fixed on `main`.

## F2. `SettableFuture`: a listener added while `set()` runs is notified twice

**Source** (`java-src/org/signal/core/util/concurrent/SettableFuture.java`). `set()` stores the result and
`completed = true` under the monitor (lines 56–63) and then calls `notifyAllListeners()` (line 65), which takes the
monitor again to copy the list (lines 133–135) and notifies the copy (137–139). `addListener()` always adds the listener
(line 122) and, when `completed` is already true (line 124), also notifies it itself (line 127). An `addListener()`
between line 63 and line 133 is notified twice. Confirmed.

**Contract.** None written: `ListenableFuture` (core/util-jvm) has no comment. The contract is evident:
the interface copies Guava's `ListenableFuture`, whose `addListener` says "The listener will run when the Future's
computation is complete or, if the computation is already complete, immediately."
(`guava/src/com/google/common/util/concurrent/ListenableFuture.java:132-134`, master); the early return on line 124
exists only so that `set()`, not `addListener()`, notifies a listener added before completion; and the sibling
`core/util` `ListenableFutureTask.addListener` (`ListenableFutureTask.java:68-74`) calls a listener **or** adds it,
never both. The class is built for cross-thread use (monitor, volatile fields, `wait`/`notifyAll` in `get()`).

**Evidence.** `classic` re-run FAIL in 10 s (`out/verify-logs/FindingSettableFutureDoubleNotifyTest.classic.log`):
`set(1): true ‖ addListener()`, then `notified(): [1, 1]`; the trace switches right after `set()`'s `MONITOREXIT`,
before `notifyAllListeners()` takes the monitor. No checker artefact (all accesses locked or volatile, objects created
in the test instance).

**Reach.** Every app caller (`IdentityUtil`, `SystemProfileUtil`, `SignalMapView`, `VerificationPinKeyboard`,
`AttachmentManager`, `ThumbnailView` and the Glide targets, `InputPanel`, `StoryLinkPreviewView`, core/ui `ViewUtil`)
completes the future on the main thread (`SimpleTask`'s foreground task via `ThreadUtil.runOnMain`,
`AsyncTask.onPostExecute`, Glide and animation callbacks, `View.postDelayed`) and adds listeners on the creating thread
right after creation. No concurrent caller, no written contract: kept as **REAL-BUG with low severity** because the
duplicate breaks the evident one-run protocol of the class itself; the lead may prefer BY-DESIGN.

**Upstream.** Issue search `SettableFuture`: 4 closed issues, none about listeners (#9221, #6903, #5760, #4886).
Last change e162eb27c7. Not fixed on `main`.

## F3. `EventBus.subscribeSticky()` racing `postSticky()`: older sticky event after the newer one (POSTING), newer one twice (every mode)

**Source** (`kotlin-src/org/signal/core/util/eventbus/EventBus.kt`). `subscribe()` adds the subscription to the
`CopyOnWriteArrayList` (line 55) and then reads and delivers the kept events (line 58). `postSticky()` stores the event in
the `ConcurrentHashMap` (line 74) and then posts it to the current subscriptions (line 75, lines 64–70).
`POSTING` calls the handler at once (line 119). Confirmed: a subscriber that read event 1 before the store, and is in the
post's list, gets 2 from the post and then 1 (the agent's classic trace: the subscriber's CHM traverser had already
read event 1 (`p.val ➜ StickyEv#1`) when the switch happened — a correct, weakly consistent read, not a JDK-model
artefact); a subscriber
that reads 2 and is in the post's list gets 2 twice.

**`ThreadMode.MAIN`, the mode the app uses.** All 15 app calls of `subscribeSticky` use `ThreadMode.MAIN`.
`deliver` (lines 120–126) calls the handler directly when `ThreadUtil.isMainThread()`, otherwise hands the event to
`MainThreadPoster.enqueue` (`MainThreadPoster.kt:35-43`), which drains in order on the main looper later (lines 45–60).
Activities, fragments, views and `DeviceTransferSetupViewModel` (`flowOn(Dispatchers.Main.immediate)`) subscribe on the
main thread: the kept event read on line 58 is handled before `subscribeSticky` returns, a background post is handled
after it, so **the stale order cannot happen there; the duplicate can**. Shown with a new test,
`tests/VerifyEventBusMainStickyTest.kt`: thread 2 plays the main thread and subscribes `MAIN`, thread 1 posts sticky
event 2, the post part runs the queued looper work. `classic` FAIL in 27 s
(`out/verify-logs/VerifyEventBusMainStickyTest.classic.log`): `seen(): [2, 2]` (sequentially `[1, 2]` or `[2]`);
trace: subscription added, switch, `postSticky(2)` stores and enqueues 2 (`isMainThread(): false`), the subscriber reads
2 and invokes it directly (`isMainThread(): true`), the looper invokes 2 again. The fake looper is a pair of test-only
shadows of the agent's throwing stubs (`tests/VerifyShadowThreadUtil.kt`, `tests/VerifyShadowSystemClock.kt`; `out/classes`
precedes `lib/local-src.jar` on the classpath): they throw like the stubs unless a test installs the fake looper, so the
agent's tests are unaffected. A `MAIN` subscription made off the main thread queues both deliveries and can get the stale
order: `NotInCallConstraintObserver` subscribes from the JobManager's executor thread (`JobManager.java:83-96`), but its
handler ignores the event and re-checks `NotInCallConstraint.isMet()`.

**Contract.** "Like [subscribe], but the most recent sticky event of a matching type (if any) is delivered
immediately." (line 42) and "Posts [event] and retains it so that future sticky subscribers of its type receive it on
subscribe." (line 72). Delivering event 1 after 2 contradicts "most recent"; the duplicate is excluded only implicitly.
greenrobot EventBus (master, by reading) has the duplicate but not the stale order: `register()` reads and delivers the
sticky event inside `synchronized (this)`, which `post()` needs to look up the subscribers. So the stale order is a bug of
the library API's default mode (`POSTING`), which the app does not use for sticky subscriptions; in the app's mode the
race shows as a duplicate delivery. Severity medium: a subscriber's view is wrong (stale until the next post) or
notified twice; the bus keeps the right event.

**Evidence.** `classic` re-run FAIL in 17 s (`out/verify-logs/FindingEventBusStaleStickyTest.classic.log`):
`postSticky(1)` before; `postSticky(2) ‖ subscribeSticky()`; `seen(): [2, 1]`. The agent's classic random test shows the
duplicate in POSTING (`out/logs/EventBusStickyTest.classic.log`: `subscribeSticky() ‖ postSticky(1)`, `[1, 1]`), and the
MAIN test above. Only CHM/COW accesses.

**Upstream.** Issue search `subscribeSticky`: 0 results. Not fixed on `main`.

## F4. `KeyValueStore` change listeners hear two concurrent writes of a key in the opposite order — BY-DESIGN

**Source** (`kotlin-src/org/signal/storage/keyvalue/KeyValueStore.kt`). `write()` finds the changes, updates the cache
and queues the database write inside `synchronized(this)` (lines 166–176) and calls the listeners after leaving it
(lines 178–180; `listener.onChanged(mapper(value))`, line 304). Two writers' calls race: the agent's trace is right.

**Contract.** "Registers [listener] to be told whenever a write changes the value of [key], where an absent key is
treated as [defaultValue]. It is called synchronously on the writing thread with the new value, after the in-memory
cache has been updated." (lines 132–135). Every call in the failing execution satisfies it: each is made on its writing
thread, with the value its write stored, after the cache update. Calls made on two writing threads outside the monitor
have no promised order, and the design (no callback under the lock) makes any order possible. No evident contract
says otherwise; the app's one listener (`SignalStoreChangeListeners.kt:22-26`) reacts to a terminal state. **BY-DESIGN.**

**Evidence.** `classic` re-run FAIL in 23 s with `loopBound = 300; loopIterationsBeforeThreadSwitch = 100`
(`out/verify-logs/FindingKeyValueStoreListenerOrderTest.classic.log`): `put(1) ‖ put(2)`; `get(): 1`,
`notified(): [1, 2]`. These loop settings are needed (GUIDE-RUN3 §6, L24 (b)); see the tool gaps.
`explanations/F4.md` and `stories/F4.json` were left untouched.

## Tool gaps

1. **Classic replay warnings and TIMEOUT through HashMap walks** (`out/logs/FindingKeyValueStoreListenerOrderTest.classic.run1-defaultloops.log`:
   601 "[WARN] Cannot reproduce the interleaving: cannot walk along the given interleaving path", TIMEOUT at 120 s).
   The agent presents it as known, not as a new defect: the open part of L24 (b) (GUIDE-RUN3 §6). With the raised loop
   settings the same test fails with a full trace and no warning (agent's run 2 and the verifier's re-run). Genuine, L24.
2. **`KeyValueStoreTest.sc` "Invalid interleaving found", cut off before a report** (`out/logs/KeyValueStoreTest.sc.run1-8x1000.log`).
   Re-run once as `tests/ToolGapKeyValueStoreScRerunTest.kt`: the same scenario
   (`putBoth(2); putBoth(2), putBoth(2) ‖ put(1, 2), snapshot(); putBoth(1)`), the same loop settings, 1000 invocations,
   no minimization. `sc` PASS, "exploration exhausted in 1 of 1 scenarios", 7 executions in 141 s
   (`out/verify-logs/ToolGapKeyValueStoreScRerunTest.sc.log`; a handful of executions is expected, since every shared
   access of the parallel part is in one of four critical sections on the store's monitor). No execution of the scenario fails, so it is **not a false positive of the `sc`
   checker that can be reproduced: nothing**. The likely cause of the run-1 report is a slow invocation that hit the
   30-s invocation timeout (`LincheckSettings.DEFAULT_INVOCATION_TIMEOUT_MS`) on a loaded machine — the slowness of
   L26 — but the truncated log cannot prove it.
3. **Random-test timeouts** (`KeyValueStoreTest`, all three checkers): L26, as the agent says.

No entry claims a defect outside `data/lincheck-issues.json` or a regression of a defect listed as fixed, so no
`ToolGap*` minimal reproducer beyond the re-run was needed.

## Runs made by the verifier

| # | Call | Result |
|---|---|---|
| 1 | `hunt-run FindingResettableLazyResetTest classic 120` | FAIL, 7.5 s |
| 2 | `hunt-run FindingSettableFutureDoubleNotifyTest classic 120` | FAIL, 10.4 s |
| 3 | `hunt-run FindingEventBusStaleStickyTest classic 120` | FAIL, 16.5 s |
| 4 | `hunt-run FindingKeyValueStoreListenerOrderTest classic 120` | FAIL, 22.9 s |
| 5 | `hunt-compile` of `VerifyShadowThreadUtil.kt`, `VerifyShadowSystemClock.kt`, `VerifyEventBusMainStickyTest.kt`, `ToolGapKeyValueStoreScRerunTest.kt` (after runs 1–4) | compiled |
| 6 | `hunt-run VerifyEventBusMainStickyTest classic 120` | FAIL, 26.7 s, `[2, 2]` |
| 7 | `hunt-run ToolGapKeyValueStoreScRerunTest sc 240` | PASS, exhausted, 7 executions, 141 s |

All logs are in `out/verify-logs/`. Explanations and stories reviewed: `F1` (app-reach paragraph extended with the
background-thread callers, line range 521–525), `F2` (contract paragraph: line 124 and `ListenableFutureTask`; app
paragraph: all call sites), `F3` (brief rewritten for both modes; new section "In the mode the app uses" with the MAIN
result). The stories are unchanged; `--check-story` reports 0 problems for F1–F3.
