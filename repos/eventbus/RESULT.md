# greenrobot/EventBus — org.greenrobot:eventbus-java:3.3.1

`org.greenrobot:eventbus-java:3.3.1` is the newest release on Maven Central (metadata updated 2021-12-08; tag `V3.3.1`, commit
`c7993322e531653789777360cc4821dd2183c4d7`), fetched with `hunt-fetch`; class files are Java 8, run on JDK 17.
The default branch `master` is still the pinned commit `0194926b3bcf70cc0d7bfd3c5da16708dd5ab876` (2022-07-11). Read
with `raw.githubusercontent.com` at that commit, `EventBus.java`, `PendingPostQueue.java`, `PendingPost.java`,
`AsyncPoster.java`, `Subscription.java`, `SubscriberMethodFinder.java` and `EventBusBuilder.java` are identical to the
release's sources. `BackgroundPoster.java` differs only in a log message ("interruppted" → "interrupted", line 67).
`ThreadMode.java` has reworded Javadoc, with the same BACKGROUND contract. Nothing was cloned.

Every run used `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"`, because the bus calls subscribers with
`Method.invoke` (`GUIDE-RUN3.md` §6, reflection inflation). All 18 `hunt-*` calls were used: 1 fetch, 6 compiles
(one failed, see Notes), 7 `hunt-run-class`, 4 `hunt-run`. No herd, no jcstress (no relaxed-memory candidate).

## Scope
EventBus is a small library (28 source files in `eventbus-java`). The survey grep of `GUIDE-RUN3.md` §2 over the
sources finds no relaxed accesses (`lazySet`, `VarHandle`, `Unsafe`, field updaters) and no lock-free structure. The
matches are `EventBus.java` (22), `SubscriberMethodFinder.java` (4), `PendingPostQueue.java` (4),
`BackgroundPoster.java` (4), `PendingPost.java` (2), and one each in `SimpleSubscriberInfo`, `Subscription`,
`SubscriberMethod` and `EventBusBuilder`. All coordination is `synchronized`, `volatile`, `wait`/`notifyAll`,
`CopyOnWriteArrayList` and `ConcurrentHashMap`. So `jmm` cannot differ from `sc` here; the value of the hunt is in
the plain interleavings. Four structures were tested, all through the public `EventBus` API, on instances built with
`EventBus.builder()`, never `getDefault()`:

- `BackgroundPoster` (ThreadMode.BACKGROUND): a volatile `executorRunning` flag, the poster's lock and a
  `PendingPostQueue`. Off Android every thread counts as the main thread (EventBus.java:217-225), so `post` hands every
  event of a BACKGROUND subscriber to this poster (lines 457-459). Contract, ThreadMode.java:49-52: "If the posting
  thread is the main thread, EventBus uses a single background thread, that will deliver all its events
  sequentially. [...] If not on Android, always uses a background thread."
- `AsyncPoster` (ThreadMode.ASYNC) with its `PendingPostQueue` and the static `PendingPost` pool: one queued post and
  one submitted runner per event, each runner polls one post (AsyncPoster.java:34-47).
- The subscription registry of `EventBus`: `register`, `unregister`, `isRegistered`, `post` with POSTING handlers,
  `hasSubscriberForEvent`. `subscriptionsByEventType` (a `HashMap` of `CopyOnWriteArrayList`s) and
  `typesBySubscriber` are changed under `synchronized (this)` (EventBus.java:142-259). Once with event inheritance off
  (random scenarios), once with the default (inheritance on) for one suspected race.
- Sticky events: `postSticky` stores under `synchronized (stickyEvents)` and then posts (lines 311-317); `register` of
  a sticky subscriber delivers the stored event inside its synchronized block (lines 188-215).

How the tests replace threads and Android: the bus gets a `ManualExecutor` (`tests/Support.kt`) instead of its cached
thread pool. An operation `work()` runs one submitted runner on the calling Lincheck thread, as a pool worker would.
There is no main-thread support, so this is the plain-Java configuration of the library. Handlers come from a test
subscriber index (`TestIndex`, `EventBusBuilder.addIndex`), the role the annotation processor's generated index plays
in production. With it, `register` does no reflection or annotation parsing inside the run. Subscribers are
registered inside the run (an initial-part operation), because the checker gives `Class` keys another hash code
there (tool gap G1). Every test's bookkeeping is lock-free (atomics), and its strings use explicit `StringBuilder`
calls.

Left out (details in the inventory): the static caches and pools (`SubscriberMethodFinder.METHOD_CACHE` and
`FIND_STATE_POOL`, `EventBus.eventTypesCache`, the `PendingPost` pool, `getDefault()`): static state, addendum B3.
They are exercised by every test, not tested alone. Also left out: `PendingPostQueue` alone (covered by both posters),
`AsyncExecutor` (no own coordination) and the Android module's `HandlerPoster` (needs `Looper`/`Handler`, not in
`eventbus-java`).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| org.greenrobot.eventbus.BackgroundPoster | scheduler | volatile `executorRunning` + `synchronized (this)` + PendingPostQueue, runners on the bus's executor | tests/FindingBackgroundPosterConcurrentDeliveryTest.kt, tests/FindingBackgroundPosterSecondRunnerTest.kt (+ fixed-copy controls) |
| org.greenrobot.eventbus.AsyncPoster | queue | PendingPostQueue + one `execute` per `enqueue` | tests/AsyncPosterTest.kt |
| org.greenrobot.eventbus.PendingPostQueue | queue | `synchronized` linked list, `wait(timeout)` / `notifyAll` | through the poster tests; not alone (a plain monitor queue) |
| org.greenrobot.eventbus.PendingPost (pool) | pool | static `ArrayList` under `synchronized`, plain fields published through the queue | through the poster tests; no: static state (addendum B3) |
| org.greenrobot.eventbus.EventBus (subscription registry) | event bus | `synchronized (this)` + `HashMap` of `CopyOnWriteArrayList`, iteration of a COW snapshot outside the lock | tests/EventBusRegistryTest.kt, tests/FindingRegisterPartialDeliveryTest.kt |
| org.greenrobot.eventbus.EventBus (sticky events) | registry | `ConcurrentHashMap` under `synchronized (stickyEvents)`; delivery inside `register` | tests/FindingStickyDuplicateDeliveryTest.kt |
| org.greenrobot.eventbus.EventBus (posting state) | other | `ThreadLocal<PostingThreadState>` | no: thread-confined |
| org.greenrobot.eventbus.EventBus.getDefault / EventBusBuilder.installDefaultEventBus | lazy init | volatile `defaultInstance`, double-checked under `synchronized (EventBus.class)` | no: static singleton (addendum B3); correct volatile DCL by reading |
| org.greenrobot.eventbus.EventBus.eventTypesCache | cache | static `HashMap` under `synchronized`; `clearCaches()` clears it without the lock ("For unit test primarily", line 99) | no: static; its read path runs in every test |
| org.greenrobot.eventbus.SubscriberMethodFinder | cache, pool | static `ConcurrentHashMap` METHOD_CACHE (get, compute, put: a duplicate computation is harmless) + static `FindState[4]` pool under `synchronized` | no: static (addendum B3); runs in every `register` of the tests |
| org.greenrobot.eventbus.SubscriberMethod | lazy init | plain `methodString` set in `synchronized checkMethodString()` and read after it in `equals` | no: correct by reading (`Subscription.hashCode` reads it unsynchronized, but the library never calls it) |
| org.greenrobot.eventbus.Subscription | other | volatile `active`, cleared by `unregister`, checked before queued delivery (EventBus.java:506-513) | through the poster tests; check-then-act, best effort by nature |
| org.greenrobot.eventbus.meta.SimpleSubscriberInfo | lazy init | `synchronized getSubscriberMethods()` creating methods by reflection | no: replaced by the test index (keeps reflection out of the run) |
| org.greenrobot.eventbus.util.AsyncExecutor | other | delegates to an `Executor`, posts failure events | no: no own coordination |
| org.greenrobot.eventbus.HandlerPoster (eventbus-android) | scheduler | plain `handlerActive` + `synchronized` + Looper messages; the same `finally` write as BackgroundPoster | no: Android module (Looper/Handler), not in eventbus-java; by reading the extra message is harmless there, the main thread delivers one message after the other |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm`, then `sc` if `jmm` does not pass, then `classic` if `sc` does
not pass either. The tests named `*Direct*`, `*Fixed*` and `*SecondRunner*` ran `classic` only (`hunt-run`).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingBackgroundPosterConcurrentDeliveryTest | org.greenrobot.eventbus.BackgroundPoster | register, post(1); work, work ‖ post(2), post(3), work; drain | FAIL | TIMEOUT | FAIL | BUG-SC (F1) |
| org.greenrobot.eventbus.FindingBackgroundPosterSecondRunnerTest | org.greenrobot.eventbus.BackgroundPoster | post(1); work ‖ post(2), post(3); drain (poster driven directly) | FAIL | not run | not run | BUG-SC (F1) |
| org.greenrobot.eventbus.BackgroundPosterFixedSecondRunnerTest | test-only fixed copy of BackgroundPoster | same as the line above | PASS | not run | not run | control for F1 |
| org.greenrobot.eventbus.BackgroundPosterDirectTest | org.greenrobot.eventbus.BackgroundPoster | F1's first scenario, poster driven directly, 2000 invocations | PASS | not run | not run | inconclusive (see Notes) |
| org.greenrobot.eventbus.BackgroundPosterFixedTest | test-only fixed copy of BackgroundPoster | same as the line above | PASS | not run | not run | inconclusive (see Notes) |
| AsyncPosterTest | org.greenrobot.eventbus.AsyncPoster | register; post, work (3 custom scenarios, @Validate: each event delivered once) | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| EventBusRegistryTest | org.greenrobot.eventbus.EventBus | register, unregister, isRegistered, postChild, postBase, hasSubscriber (inheritance off, random) | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| FindingRegisterPartialDeliveryTest | org.greenrobot.eventbus.EventBus | register ‖ post (inheritance on) | FAIL | FAIL | FAIL | BY-DESIGN (F2) |
| FindingStickyDuplicateDeliveryTest | org.greenrobot.eventbus.EventBus | postSticky(1) ‖ register; received | FAIL | FAIL | FAIL | BY-DESIGN (F3) |

Run details:
- F1 test: `jmm` failed after 116 s, `classic` after 43 s; `sc` did not reach the failure in 120 s.
- AsyncPosterTest: 3 scenarios × 600 invocations. `classic` passed all 1800. `sc` timed out in scenario 3 and `jmm`
  in scenario 2, both after passing the scenarios before.
- EventBusRegistryTest: 4 random scenarios × 300 invocations, 2 threads × 2 operations, 1 before, 1 after.
  `classic` passed all 1200. `sc` and `jmm` timed out in scenario 2, after passing scenario 1.
- The first version of AsyncPosterTest (3000 invocations per scenario) timed out under all three checkers. Its logs
  are in `out/logs/first-version/`.

## Findings

### F1. BackgroundPoster starts a second background runner, which delivers events out of order and concurrently — BUG-SC
- Tests: `tests/FindingBackgroundPosterConcurrentDeliveryTest.kt` (public API), logs
  `out/logs/FindingBackgroundPosterConcurrentDeliveryTest.{classic,sc,jmm}.log`. Minimal witness:
  `tests/FindingBackgroundPosterSecondRunnerTest.kt`, log
  `out/logs/org.greenrobot.eventbus.FindingBackgroundPosterSecondRunnerTest.classic.log`. Control with the fix:
  `BackgroundPosterFixedSecondRunnerTest` in `tests/BackgroundPosterFixedTest.kt`. Write-up: `explanations/F1.md`,
  `stories/F1.json`.
- Scenario and results. `classic` (public API; `work()` runs one submitted runner on the calling thread):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* register(): void, post(1): void | |
  | work(): void | post(2): void |
  | work(): void | post(3): void |
  | | work(): void |
  | *after:* drain(): order=1,3,2 maxParallel=1 | |

  `jmm`, same scenario: `drain(): order=1,2,3 maxParallel=2`. Two subscriber calls ran at once.
  Minimal witness, `classic`:

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* post(1): void | |
  | work(): void | post(2): void |
  | | post(3): void |
  | *after:* drain(): order=1,2,3 maxParallel=1 maxPending=2 | |

  `maxPending=2`: the poster submitted a second runner while the first one it submitted had not started. A correct
  poster submits a runner only when the flag is false and sets it in the same critical section, and only a started
  runner clears it, so at most one runner can be waiting.
- Explanation: `enqueue` queues the event and, if `executorRunning` (volatile, BackgroundPoster.java:30) is false,
  sets it and submits the poster to the executor, all under `synchronized (this)` (lines 39-45). A runner that finds
  the queue empty checks again under the lock, writes `executorRunning = false` and returns (lines 55-60). The
  `return` leaves the lock and then runs the `finally` block, which writes `executorRunning = false` again, outside
  the lock (lines 69-71). An `enqueue` between the two writes sets the flag and submits runner R2. The `finally`
  write then clears the flag although R2 is pending, so the next `enqueue` submits R3 as well. On the default
  executor, a cached thread pool (EventBusBuilder.java:31), R2 and R3 run on two threads at once. The classic trace
  shows exactly this (R1 paused after `MONITOREXIT`, `post(2)` submits, R1's `finally` writes false, `post(3)`
  submits again). R2 is paused between taking event 2 and calling the subscriber while R3 delivers event 3. The `jmm`
  graph has the same race in its coherence order of `executorRunning`:
  `T0:923 (line 59, false) -> T1:184 (post(2), true) -> T0:925 (line 70, false) -> T1:379 (post(3) reads false, writes true)`.
  Every access involved is volatile or under a lock, so this is a plain interleaving bug, not a relaxed-memory effect.
- Contract: ThreadMode.java:49-52 (3.3.1; master lines 50-56): "If the posting thread is the main thread, EventBus
  uses a single background thread, that will deliver all its events sequentially. [...] If not on Android, always
  uses a background thread." Off Android, `isMainThread()` is always true (EventBus.java:217-225), so this applies to
  every post.
- Fix (test-only copy `BackgroundPosterFixed` in `tests/BackgroundPosterFixedTest.kt`): clear the flag only in the
  critical section that found the queue empty, and keep the `finally` write for abnormal exits only. The minimal
  scenario fails on the original after 29 s and passes all 2000 invocations on the copy.
- Hardware: not needed. It is an interleaving bug (the window is a few instructions between `monitorexit` and the
  volatile store of the `finally` block, at the end of a runner's 1 s idle wait), so jcstress was not run.
- Upstream: known since 2014 and not fixed. Pull request #96 "BackgroudPoster can post thread more then one time"
  (open, unmerged) describes this interleaving. The maintainer asked "Is this something theoretical or did you
  experience this in practice? [...] do you have a unit test for this?" (2014-11-07). The code is unchanged on
  master. The Android module's `HandlerPoster` has the same `finally` pattern, harmless there (single main thread).
- Confidence: high that the behaviour is real (mature checker, readable trace, fixed copy passes). The contract
  sentence is explicit.

### F2. With event inheritance, a post concurrent with register reaches only some of the subscriber's handlers — BY-DESIGN
- Test: `tests/FindingRegisterPartialDeliveryTest.kt`; logs `out/logs/FindingRegisterPartialDeliveryTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | register(): void | post(): a.base |

  The subscriber has handlers for `ChildEvent` and its superclass `BaseEvent`; `post(ChildEvent)` returns the
  handlers it reached. In every sequential order it reaches none or both (`a.child,a.base`).
- Explanation: with inheritance (the default), `postSingleEvent` walks the event's classes (EventBus.java:389-395)
  and takes the bus lock once per class to read its subscription list (lines 410-414). `register` adds all handlers of
  the subscriber in one `synchronized (this)` block (lines 151-155). The classic trace: the post reads the
  `ChildEvent` list (no subscription yet), `register` runs, the post reads the `BaseEvent` list (now with `a.base`).
  `unregister` against `post` gives the mirror image (`a.child` only), by the same code.
- Contract: none found. The Javadoc says subscribers "receive events until unregister(Object) is called"
  (EventBus.java:35) but promises nothing about a post that overlaps `register`/`unregister`. A post that overlaps
  them may deliver either way; partial delivery across the event's class hierarchy is the price of per-class
  locking.
- Hardware: interleaving; not needed. Upstream: not found. Confidence: high (behaviour), low that maintainers would
  call it a bug.

### F3. A sticky event posted while a sticky subscriber registers is delivered twice — BY-DESIGN
- Test: `tests/FindingStickyDuplicateDeliveryTest.kt`; logs `out/logs/FindingStickyDuplicateDeliveryTest.{classic,sc,jmm}.log`.
- Scenario and results (`sc`, `jmm`; `classic` failed too, see G3):

  | Thread 1 | Thread 2 |
  |---|---|
  | postSticky(1): void | register(): void |
  | *after:* received(): 1,1 | |

  In both sequential orders the subscriber receives event 1 once: from `register` (posted first) or from `post`
  (registered first).
- Explanation: `postSticky` stores the event under `synchronized (stickyEvents)` and posts it after leaving that lock
  (EventBus.java:311-317). `register` adds the subscription and, in the same `synchronized (this)` block, delivers the
  stored sticky event (lines 151-155, 188-205, 209-215). The `jmm` trace: the event is stored, `register` runs
  completely (delivery 1), and then the post reads the subscription list (delivery 2).
- Contract: none found that promises exactly one delivery. `Subscribe.sticky()`: "If true, delivers the most recent
  sticky event (posted with EventBus#postSticky(Object)) to this subscriber (if event available)"
  (Subscribe.java:32-36). The second custom scenario of the test (two concurrent `postSticky`) was not reached; the
  first one failed.
- Hardware: interleaving; not needed. Upstream: known. Issue #50 "Sticky events are received multiple times" (2013)
  describes this race. The reporter worked around it by synchronizing `postSticky` and `register`, and closed the
  issue in 2017 without a change to the library. Confidence: high (behaviour). It is BY-DESIGN for want of a
  documented guarantee.

## Tool gaps and limitations met
- **G1, `Class` keys of maps filled before the run are not found inside it** (known family: easyexcel G1, librepods G1,
  mindustry G1). The first version of the F1 test registered the subscriber in the test constructor. Inside the run,
  `subscriptionsByEventType.get(NumberEvent.class)` missed (the trace shows `hash(NumberEvent.class): 0`), so nothing
  was delivered. All three checkers failed with `drain(): order= maxParallel=0` (`out/logs/first-version/`).
  Workaround: register inside the run, with the test index to keep reflection out of it.
- **G2, `sc`/`jmm` time out on this lock-heavy code** (L26, partly fixed): F1's `sc` run (`jmm` found it after 116 s),
  `AsyncPosterTest` and `EventBusRegistryTest` (`classic` passes). Each operation takes several monitors (bus, poster,
  queue, pool, static caches).
- **G3, the classic replay is non-deterministic for the sticky test**: `FindingStickyDuplicateDeliveryTest.classic`
  prints "[WARN] Non-determinism found [...] The failure is reported without execution trace; the replay to collect
  the trace ended with" a result that is linearizable (`received(): 1`). The failure itself (an invalid result in the
  explored execution) is real; `sc` and `jmm` show `1,1` with traces. The cause was not investigated (budget). No
  reproducer.
- Not a tool gap, but a limit of the exploration: `classic` did not reach F1 in 2000 invocations of the larger
  scenario with the poster driven directly (`BackgroundPosterDirectTest`). It needs several switches (two runners
  delivering at once), so the minimal `SecondRunner` scenario was written for the comparison with the fix.

## Notes
- `BackgroundPosterFixedTest` (fixed copy, larger scenario) passes 2000 invocations of `classic`. So does the
  original in `BackgroundPosterDirectTest`, so that pair shows nothing. The conclusive pair is
  `FindingBackgroundPosterSecondRunnerTest` (original: FAIL after 29 s) and `BackgroundPosterFixedSecondRunnerTest`
  (fix: PASS, 2000 invocations, 51 s). `BackgroundPosterFixedSecondRunnerTest` was appended to
  `BackgroundPosterFixedTest.kt` after `BackgroundPosterFixedTest` had run; the code of the latter is unchanged.
- One compile failed. Compiling two files alone overwrote `META-INF/main.kotlin_module` in `out/classes` (from the
  earlier single-file compile of `BackgroundPosterDirectTest.kt`), so the top-level `quietBus` of `Support.kt` was not
  found. A full compile fixed it. When you compile single files, give `Support.kt` too.
- Test fixtures (`tests/Support.kt`, package `hunt.eventbus`) are not library code: `ManualExecutor`, `SilentLogger`,
  `TestIndex` (precomputed `SubscriberMethod`s for the four test subscribers), the subscribers and events, and the
  sequential specification `BackgroundDeliverySpec`. No library class is stubbed or modified. The fixed poster is a
  Kotlin translation of `BackgroundPoster.java` with the one change described in F1.
- Two comment-only corrections (line numbers) were made in `AsyncPosterTest.kt` after its run.
