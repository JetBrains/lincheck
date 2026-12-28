# Verification — greenrobot/EventBus, `org.greenrobot:eventbus-java:3.3.1`

Verifier of the third run. I read the agent's `RESULT.md`, `findings.json`, `tests/`, `out/logs/` (including
`first-version/`), `explanations/` and `stories/`, and re-derived the candidates from `sources/` (the 3.3.1 sources jar).
Upstream was checked with GET requests only (GitHub REST API, `raw.githubusercontent.com`, Maven Central, greenrobot.org).
Every run used `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` and wrote to `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `BackgroundPoster` starts a second runner, BACKGROUND events delivered out of order and concurrently (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | Source lines and bytecode order of the two writes; contract (Javadoc and docs site); both `classic` tests re-run (FAIL, same results); **real threads without Lincheck**: reproduced with `bus.post` and a real cached thread pool, and a control with the fixed copy shows nothing; upstream (PR #96, newest release on Maven Central for `eventbus-java` and `eventbus`, `master`) |
| F2. With event inheritance, a post concurrent with `register` reaches only some handlers (BY-DESIGN) | **BY-DESIGN** | Source; `classic` re-run (FAIL, same result); contract (none covers a post overlapping `register`); upstream |
| F3. A sticky event posted while a sticky subscriber registers is delivered twice (BY-DESIGN) | **BY-DESIGN** | Source; `classic` re-run (FAIL), plus a warmed variant that gives the trace; contract (Javadoc, sticky-events docs); upstream issue #50 |
| G1. `Class` keys of maps filled before the run are not found inside it | genuine, `new` (same defect as easyexcel G1, penpot G3, mindustry G1, librepods G1) | The agent's first-version logs; Lincheck source of the identity hash |
| G2. `sc`/`jmm` time out on lock-heavy paths | genuine, L26 | The agent's logs only, as instructed |
| G3. Classic replay of `FindingStickyDuplicateDeliveryTest` ends with other results | genuine, **L20** (static state; not reflection inflation, not the identity hash) | Cold re-run (reproduces it with the inflation flag on) against a variant with the static caches warmed before the run (clean trace) |

## F1. `BackgroundPoster` can start a second runner while the first is still alive, so `ThreadMode.BACKGROUND` events are delivered concurrently and out of order

**Source** (`sources/org/greenrobot/eventbus/BackgroundPoster.java`), confirmed:

- `executorRunning` is a `volatile boolean` (line 30).
- `enqueue` (lines 37-46): under `synchronized (this)` (line 39) it queues the post (line 40) and, if the flag is false
  (line 41), sets it (line 42) and submits `this` to the bus's executor (line 43).
- `run` (lines 49-72): `queue.poll(1000)` (line 53) waits up to one second (`PendingPostQueue.java:49-54`,
  `wait(maxMillisToWait)` at line 51). If it returns `null`, the runner takes the lock (line 55), polls again (line 57)
  and, if still empty, writes `executorRunning = false` (line 59) and `return`s (line 60). The `return` leaves the
  `synchronized` block (monitorexit) and then runs the outer `finally`, which writes `executorRunning = false` again
  (lines 69-71), outside the lock. The classic trace shows exactly this order: `executorRunning = false` at line 59,
  `MONITOREXIT` at line 60, a switch, and later `executorRunning = false` at line 70.
- Between the monitorexit and line 70, a post can take the lock, see `false`, set `true` and submit runner R2. Line 70
  then clears the flag while R2 is pending or running, and the next post submits R3. With the default executor, a
  cached thread pool (`EventBusBuilder.java:31`), R2 and R3 run on two threads, both polling the same queue.
- Off Android `isMainThread()` is always true (`EventBus.java:217-225`), so every post of a BACKGROUND event goes to
  `backgroundPoster.enqueue` (`EventBus.java:457-459`). On Android the same holds for posts from the main thread.
- Once two runners exist, every runner exit clears the flag again (line 59 or 70), so the state persists while events
  keep coming; in the real-thread runs below one bus kept two runners for thousands of deliveries.

**Contract.** `ThreadMode.java:49-52` (3.3.1): "On Android, subscriber will be called in a background thread. If posting
thread is not the main thread, subscriber methods will be called directly in the posting thread. If the posting thread
is the main thread, EventBus uses a single background thread, that will deliver all its events sequentially.
Subscribers using this mode should try to return quickly to avoid blocking the background thread. If not on Android,
always uses a background thread." `EventBus.java:219-221`: "If there is no main thread support (e.g. non-Android),
"true" is always returned. In that case MAIN thread subscribers are always called in posting thread, and BACKGROUND
subscribers are always called from a background poster." The docs site says the same
(https://greenrobot.org/eventbus/documentation/delivery-threads-threadmode/: "If the posting thread is the main thread,
EventBus uses a single background thread that will deliver all its events sequentially."). Two handler calls at once,
and events of one posting thread delivered in another order, violate "a single background thread ... sequentially".

**Checker artefacts.** None of addendum §B1/§B3 applies to the evidence: every access in the race is volatile or under
a monitor, the failure is found by `classic` (an interleaving), and the real-thread runs need no Lincheck. One checker
detail I checked: in the classic trace R1's timed `wait(1000)` returns at once with nothing posted (`WAIT` then
`poll(): null`, the `GUIDE-RUN3.md` §6 timed-wait pitfall). That stands for a real one-second time-out with no post in
between, a legal execution; it does not make the reported execution impossible.

**Evidence (re-run).**

- `org.greenrobot.eventbus.FindingBackgroundPosterSecondRunnerTest.classic`: FAIL (35 s),
  `post(1); work() ‖ post(2), post(3); drain()` → `drain(): order=1,2,3 maxParallel=1 maxPending=2`: the poster submitted
  a second runner while the first one it had submitted had not started. Same result as the agent's.
- `FindingBackgroundPosterConcurrentDeliveryTest.classic` (public `EventBus` API): FAIL (78 s),
  `drain(): order=1,3,2 maxParallel=1`. The detailed trace matches `explanations/F1.md` step by step: R1 paused after
  `MONITOREXIT` (line 60); `post(2)` reads `false`, writes `true`, submits R2; `post(3)` paused inside the
  `PendingPost` pool lock (`PendingPost.java:34`); R1's line-70 write; R2 takes event 2 and waits for the pool lock
  (`PendingPost.java:51`); `post(3)` reads `false` and submits R3; R3 delivers 3; R2 delivers 2.
- **Real threads, no Lincheck** (`tests/RealThreadsBackgroundPosterTest.kt`, method `realThreads`): three buses built with
  `EventBus.builder().executorService(pool)` over one `Executors.newCachedThreadPool()` (wrapped only to count
  submissions), a reflection-registered `@Subscribe(threadMode = BACKGROUND)` subscriber per bus, two posting threads per
  bus calling `bus.post`, and one "waker" thread that calls `notifyAll()` on each poster's `PendingPostQueue` (reached by
  reflection, nothing written). The waker only makes the runner's `wait(1000)` return early with an empty queue — a
  spurious wakeup, which `Object.wait` allows and which takes the same path as the time-out — so that runners reach their
  idle exit thousands of times instead of once per second. FAIL after 29 s: bus 1 had **1380 overlapping handler calls
  and 20 out-of-order deliveries** (first overlap: event 0/225449 on `pool-1-thread-4` while `pool-1-thread-3` was
  inside; first reordering: poster 1's event 228235 after its event 228277), buses 0 and 2 none; about 3,000 runner
  submissions per bus; posted = delivered on every bus (no event lost or duplicated).
- **Real-thread control** (`tests/RealThreadsBackgroundPosterControlTest.kt`, `originalThenFixed`, package
  `org.greenrobot.eventbus`): the same stimulus drives the unmodified `BackgroundPoster` and then a copy whose only change
  is that a runner that found the queue empty does not write the flag again after the critical section (both through
  `enqueue(subscription, event)`, as `EventBus.java:459` does). PASS: original **3795 overlaps and 33 out-of-order
  deliveries in 23 s** (bus 1; 9,090 runner submissions in total); fixed copy **0 in 40 s** (24,381 runner submissions).
  So the harness does not produce overlaps; the second write does.
- The agent's runs agree: `classic` control with the fixed copy (`BackgroundPosterFixedSecondRunnerTest`) PASS over
  2000 invocations; `jmm` FAIL with `maxParallel=2` (an SC execution, since all accesses are volatile or locked);
  `sc` TIMEOUT (L26).

**Upstream.** Known: pull request #96 "BackgroudPoster can post thread more then one time" (mig35, 2014-06-03, open,
unmerged) describes this interleaving; the maintainer's only reply (2014-11-07): "Is this something theoretical or did
you experience this in practice? Interrupting a a thread will be hard in this scenario. Also, do you have a unit test for
this?". No issue reports it (searched `executorRunning`, `BackgroundPoster`). Not fixed: the newest release on Maven
Central is 3.3.1 for both `org.greenrobot:eventbus-java` and `org.greenrobot:eventbus` (metadata last updated
2021-12-08); the Android AAR depends on `eventbus-java:3.3.1` and its sources jar contains no `BackgroundPoster`
(only `HandlerPoster` and the Android support classes). `master` (`0194926b`, 2022-07-11) has the same
`BackgroundPoster.java` except the log message "interruppted" → "interrupted" (line 67).

**Severity: critical.** The documented serialisation of BACKGROUND handlers is broken: two handler calls of the same
subscriber run at the same time (thousands of overlaps once it happens) and one thread's events arrive out of order.
Handlers written for the promised single thread (the docs' example `saveToDisk(event.message)`) lose their mutual
exclusion. No event is lost or duplicated by the library, so `high` is defensible if one rates only the library's own
state; I rate the broken mutual exclusion of handlers, as for spark F3. The window is narrow in production (a runner's
idle exit after one second without events must meet a post within a few instructions), which does not change the
severity.

**Explanation and story.** `explanations/F1.md` and `stories/F1.json` reviewed: line numbers match `sources/`, values
match the logs. Corrected: the brief and the end now cite the real-thread result and drop the `jmm` overlap as the
second piece of evidence; step 3 says that R1 first waits for a new event (line 53); the story's `stale` mark on
`post(3)` was removed (that read returns the current value; the fault is the flag, not a stale read). The story passes
`--check-story` (11 steps, 0 problems).

## F2. With event inheritance (the default), a post concurrent with `register` reaches only some of the registering subscriber's handlers

**Source**, confirmed: with `eventInheritance` (default `true`, `EventBusBuilder.java:38`) `postSingleEvent` walks the
event's classes (`EventBus.java:389-395`) and reads each class's subscription list under its own short
`synchronized (this)` (`EventBus.java:410-414`); `register` adds all of the subscriber's handlers in one
`synchronized (this)` block (`EventBus.java:151-155`). A post that reads the `ChildEvent` list before `register` and the
`BaseEvent` list after it calls only `onBase`. Re-run: `FindingRegisterPartialDeliveryTest.classic` FAIL,
`register(): void ‖ post(): a.base` (both sequential orders give `""` or `a.child,a.base`); the trace shows the post's
switch between its two list reads.

**Contract.** None covers it. `EventBus.java:35`: "Once registered, subscribers receive events until
`unregister(Object)` is called." — that is about a subscriber whose `register` has returned; `register`'s Javadoc
(`EventBus.java:134-141`) says nothing about posts running during the call, and nothing documents delivery to all of a
subscriber's handlers as one atomic step. A post that overlaps `register` may deliver or not; delivering per event class
is consistent with that. **BY-DESIGN.** Upstream: nothing found.

## F3. A sticky event posted while a sticky subscriber registers is delivered to it twice

**Source**, confirmed: `postSticky` stores the event under `synchronized (stickyEvents)` and posts it after leaving that
lock (`EventBus.java:311-317`); `register` → `subscribe` adds the subscription and, still in `register`'s
`synchronized (this)` block, delivers the stored sticky event (`EventBus.java:151-155`, `188-206`, `209-215`). Store,
then a complete `register` (first delivery), then the post reads the list with the new subscription (second delivery).
Re-run: `FindingStickyDuplicateDeliveryTest.classic` FAIL with `received(): 1,1` (trace replaced by the G3 replay
problem); `FindingStickyDuplicateDeliveryWarmTest.classic` FAIL with `received(): 1,1` and a consistent trace showing
exactly that order (`stickyEvents.put` → `register` → `checkPostStickyEventToSubscription` → the post's
`subscriptionsByEventType.get(StickyEvent.class): CopyOnWriteArrayList#1`).

**Contract.** None promises one delivery. `Subscribe.java:32-35`: "If true, delivers the most recent sticky event (posted
with `EventBus#postSticky(Object)`) to this subscriber (if event available)." `EventBus.java:307-310`: "The most recent
sticky event of an event's type is kept in memory for future access by subscribers". The sticky-events page
(https://greenrobot.org/eventbus/documentation/configuration/sticky-events/) presents sticky events as held state ("hold
on the most recent values") that "all sticky subscriber methods will immediately get" during registration, and its
example registers in `onStart` and unregisters in `onStop`, so a subscriber receives the same sticky event again on every
registration. Receiving it once more because the post overlapped the registration fits that state semantics.
**BY-DESIGN.** Upstream: issue #50 "Sticky events are received multiple times" (2013) describes this race; no maintainer
reply; the reporter worked around it by synchronising `postSticky` and `registerSticky` in a subclass and closed the
issue in 2017; the code is unchanged.

## Tool gaps

### G1. `Class` keys of maps filled before the run are not found inside it — genuine, `new` (identity-hash defect)

Same root cause as easyexcel G1, penpot G3, mindustry G1 and librepods G1 (not in `data/lincheck-issues.json`): in
analysed code an identity-based `hashCode()` is replaced by `Injections.identityHashCodeDeterministic`, a stub that
returns 0 (`lincheck-src/bootstrap/src/sun/nio/ch/lincheck/Injections.java:1110-1114`, reached from line 1074). The
agent's first-version logs show it: the subscriber was registered in the test constructor (real hash), and inside the
run `hash(NumberEvent.class): 0 at HashMap.getNode`, `subscriptionsByEventType.get(NumberEvent.class): null`
(`out/logs/first-version/FindingBackgroundPosterConcurrentDeliveryTest.classic.log`, lines 86, 139, 142), so nothing
was delivered (`drain(): order= maxParallel=0`) under all three checkers. No new reproducer
(`repos/mindustry/tests/ToolGapClassKeyHashTest.kt` has the `Class`-key shape). The agent's workaround (register inside
the run, with a subscriber index) is sound; the final tests do not depend on the gap.

### G2. `sc`/`jmm` time out on EventBus's lock-heavy paths — genuine, L26

From the logs, not re-run: `AsyncPosterTest.{sc,jmm}`, `EventBusRegistryTest.{sc,jmm}` and
`FindingBackgroundPosterConcurrentDeliveryTest.sc` end at 120 s after passing their first scenario(s) (or none), with no
"hung" report and no thread dump (so not L33), while `classic` passes the same classes (1800 and 1200 invocations).
Each operation takes several monitors (bus, poster, queue, `PendingPost` pool, static caches): the open part of L26.

### G3. Classic replay of `FindingStickyDuplicateDeliveryTest` ends with other results — genuine, L20

Not reflection inflation: the flag `-Dsun.reflect.inflationThreshold=2147483647` was on in the agent's run and in my
cold re-run, which reproduces the warning deterministically (the classic checker explores with `Random(0)`):
`[WARN] Non-determinism found`, failure `received(): 1,1`, replay `received(): 1`.
Not the identity hash either. The cause is static state that differs between the failing execution and its replay.
`ManagedStrategy.tryCollectTrace` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:305-367`)
re-runs the failing invocation after Lincheck has verified its results. With the default sequential specification the
verifier runs this test class, and so EventBus, sequentially outside the analysis. That run fills the static caches
`SubscriberMethodFinder.METHOD_CACHE` and `FIND_STATE_POOL` (`SubscriberMethodFinder.java:39, 46, 56-72, 95-120`) and
`EventBus.eventTypesCache` (`EventBus.java:49, 473-488`). The snapshot tracker does not undo writes made outside the
analysis. The first explored execution starts with these caches empty; the replay finds a pooled `FindState` whose
`HashMap`s it clears slot by slot (`loop(17 iterations) at HashMap.clear`, with a forced switch at iteration 10),
non-empty tables and one extra cache entry. Its switch points fall elsewhere, and T1 runs `postSticky` to the end before
`register` subscribes.

Evidence: `FindingStickyDuplicateDeliveryWarmTest` is the same test with one change: the verifier's sequential calls run
once before the checker starts (outside the analysis). Its `classic` FAILs with `received(): 1,1` and a full,
consistent trace, with no warning. The identity-hash gap is still present in that run (`METHOD_CACHE.get(StickyListener.class): null`
inside the run although the warm-up cached it; `eventTypesCache` `size ➜ 1`, then a second entry under hash 0), so it is
not what breaks the replay. This is the static-state defect L20 (open). In this variant the leftover state comes from
Lincheck's own result verification between an execution and its replay. Catalogued, so not reduced further. Effect:
only the trace is lost; the failure and its results are reported correctly.

## Runs made (9 `hunt-*` calls, no jcstress)

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile` (all tests, with the two real-thread tests and the warm variant) | compiled | — |
| 2 | `org.greenrobot.eventbus.FindingBackgroundPosterSecondRunnerTest classic` | FAIL, `maxPending=2` | `out/verify-logs/org.greenrobot.eventbus.FindingBackgroundPosterSecondRunnerTest.classic.log` |
| 3 | `FindingBackgroundPosterConcurrentDeliveryTest classic` | FAIL, `order=1,3,2` | `out/verify-logs/FindingBackgroundPosterConcurrentDeliveryTest.classic.log` |
| 4 | `RealThreadsBackgroundPosterTest realThreads` | FAIL, 1380 overlaps + 20 out of order (29 s) | `out/verify-logs/RealThreadsBackgroundPosterTest.realThreads.log` |
| 5 | `hunt-compile` (after adding the control) | compiled | — |
| 6 | `org.greenrobot.eventbus.RealThreadsBackgroundPosterControlTest originalThenFixed` | PASS: original 3828 violations (23 s), fixed 0 (40 s) | `out/verify-logs/org.greenrobot.eventbus.RealThreadsBackgroundPosterControlTest.originalThenFixed.log` |
| 7 | `FindingStickyDuplicateDeliveryTest classic` (cold) | FAIL `1,1`, replay non-deterministic | `out/verify-logs/FindingStickyDuplicateDeliveryTest.classic.log` |
| 8 | `FindingStickyDuplicateDeliveryWarmTest classic` | FAIL `1,1`, consistent trace | `out/verify-logs/FindingStickyDuplicateDeliveryWarmTest.classic.log` |
| 9 | `FindingRegisterPartialDeliveryTest classic` | FAIL `a.base` | `out/verify-logs/FindingRegisterPartialDeliveryTest.classic.log` |

The two real-thread tests start their own threads inside the hunt JVM (seven spinning threads for 30 s and 63 s);
they are plain JUnit tests, run through `hunt-run`, with no Lincheck involved. Their hits depend on timing: both runs
hit, on one of three buses, after 20-30 s.
