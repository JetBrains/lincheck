# Verification — apache/commons-lang (`org.apache.commons:commons-lang3:3.22.0`)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `ThresholdCircuitBreaker.close()` racing with a tripping increment leaves the breaker open with a zero counter (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `ThresholdCircuitBreaker`, `AbstractCircuitBreaker`, `CircuitBreaker`; classic re-run FAIL with the same trace; the agent's three logs of the fixed test (not the v1 logs); contracts; whether the open state repairs itself; upstream JIRA, GitHub, master |
| F2. `EventCountCircuitBreaker.close()` racing with the tripping event leaves it open with an empty interval (BUG-SC) | **BY-DESIGN** | Source; classic re-run FAIL; the code comment at 571–572 (present since 3.5) and the header notes at 125–134; self-repair after one closing interval (source); upstream |
| F3. A `Range` published through a plain field can report `hashCode() == 0` (JMM-SPEC-ONLY) | **SPEC-ONLY** | Source of `Range`; jmm re-run FAIL with the same graph; the agent's sc PASS; the four litmus files checked against addendum B1 and re-run |
| T1. `LockSupport.parkNanos` is modelled as a park that waits forever under sc/jmm (tool gap) | **New Lincheck defect** (no key in `verdicts.json`) | `lincheck-src` at 64b0c39d; `LINCHECK-OPEN-DEFECTS.md` and the defect table of `REPORT.md`; new 2-thread reproducer `tests/ToolGapTimedParkTest.kt`: sc FAIL, classic PASS |

The fixed Threshold test is `tests/FindingThresholdCloseRaceTest.kt` (no return values; the failure is the final
`isOpen()` alone). All evidence for F1 below comes from its logs. The logs
`out/logs/ThresholdCircuitBreakerTest.{classic,sc}.log` (and `out/logs/v1-return-value/`) belong to the first,
wrong version of the random test and are not used.

## F1. `ThresholdCircuitBreaker.close()` racing with an increment that trips the breaker leaves it open with a zero counter

**Source** (`sources/org/apache/commons/lang3/concurrent/`).
`state` is an `AtomicReference<State>` (`AbstractCircuitBreaker.java:87`), `used` an `AtomicLong`
(`ThresholdCircuitBreaker.java:70`).
`close()` is `super.close()` → `changeState(State.CLOSED)` (`ThresholdCircuitBreaker.java:99`,
`AbstractCircuitBreaker.java:133`), a CAS from the opposite state (`AbstractCircuitBreaker.java:117`), then
`this.used.set(INITIAL_COUNT)` (`ThresholdCircuitBreaker.java:100`).
`incrementAndCheckState` adds with `accumulateAndGet` (`:136`), decides on the returned sum
(`if (used > threshold || ...)`, `:141`) and only then calls `open()` (`:142`) → `changeState(State.OPEN)`
(`AbstractCircuitBreaker.java:163`) → CAS `CLOSED → OPEN` (`:117`).
Scenario of the finding test: threshold 2, `inc(2)` before; `inc(1)` ‖ `close()`; `isOpen()` after.
The classic trace (agent's and mine): Thread 1 gets 3 from `accumulateAndGet`, enters `changeState(OPEN)` and is
switched out before its CAS; Thread 2's whole `close()` runs — `state.compareAndSet(OPEN, CLOSED): false`, then
`used.set(0)`; Thread 1's `state.compareAndSet(CLOSED, OPEN): true`, it fires the "open" event (`:118`), and
`isOpen()` returns `true`.
The other window gives the same end state (close's failing CAS, then the whole increment, then the reset).
Both sequential orders end closed: increment first → open, then `close()` closes it; `close()` first → counter 1,
not above 2. All accesses are atomic; no memory-model effect is involved. The explanation is confirmed.

**Contract.**
- `ThresholdCircuitBreaker` class Javadoc: "A simple implementation of the Circuit Breaker pattern that opens if the
  requested increment amount is greater than a given threshold." (`ThresholdCircuitBreaker.java:22-24`);
  "It contains an internal counter that starts in zero, and each call increments the counter by a given amount."
  (`:27`); "#Thread safe#" (`:50`).
- `close()` override: "Resets the internal counter back to its initial value (zero)." (`:94`).
- `CircuitBreaker.close`: "Closes this circuit breaker. Its state is changed to closed. If this circuit breaker is
  already closed, this method has no effect." (`CircuitBreaker.java:54-55`).
- `CircuitBreaker.incrementAndCheckState`: "Increments the monitored value and performs a check of the current state
  of this circuit breaker. This method works like checkState(), but the monitored value is incremented before the
  state check is performed." (`CircuitBreaker.java:60-62`); `checkState`: "Checks the state of this circuit breaker
  and changes it if necessary." (`:44`).
- `AbstractCircuitBreaker` says only "Base class for circuit breakers." (`AbstractCircuitBreaker.java:24`) and, for
  `changeState`, "If there is actually a change of the state value, all registered change listeners are notified."
  (`:111-112`). The package: "These classes are thread-safe." (`concurrent/package-info.java:20`).

No sentence allows a `close()` whose effect is undone by an increment it already reset, and, unlike
`EventCountCircuitBreaker`, the class has no comment that admits a race. The test respects every usage rule
(no return values asserted; `close()` from another thread is the documented way to reset the breaker).

**Is the end state permanent?** Yes, until someone calls `close()` again.
`ThresholdCircuitBreaker` changes the state to `CLOSED` only in `close()`: `incrementAndCheckState` only calls
`open()` (`:130`, `:142`), and `checkState()` only reads (`:86-88`, `return !isOpen();`). After the race the counter
is 0, so the threshold is not reached in the new epoch, yet every `incrementAndCheckState` and `checkState` returns
`false` (the request is rejected) until the next `close()`. The listeners saw an "open" event and no "closed" event.

**Severity: high.** The `close()` is lost: the breaker stays open and rejects every request until another `close()`.
Not critical: nothing is corrupted, no thread hangs, and the application sees the open state (and its event).

**Evidence.** classic FAIL (`out/logs/FindingThresholdCloseRaceTest.classic.log`; re-run
`out/verify-logs/FindingThresholdCloseRaceTest.classic.log`, same results and trace); sc and jmm FAIL the same way
(agent's logs).

**Upstream.** Not found. JIRA LANG, search for circuit breakers: LANG-1085 (the contribution), LANG-1333 (open,
`checkState` vs. Javadoc), LANG-1339, LANG-1370 (batch increments); GitHub search: #95 (the contribution), #1100
(`checkState` fix). None is about `close()`. `ThresholdCircuitBreaker.java` on `master` (fetched 2026-12-08) has the
same `close()` and `incrementAndCheckState`.

**Explanation and story.** Line numbers and values checked against `sources/` and the log. The brief described the
increment as running between the two steps of `close()`; the trace shows `close()` running between the two steps of
the increment. I rewrote the brief to match the trace. `--check-story stories/F1.json`: 8 steps, 0 problems.

## F2. `EventCountCircuitBreaker.close()` racing with the event that trips the breaker leaves it open with an empty interval

**Source.** Confirmed. `close()` is `super.close()`, then `checkIntervalData.set(new CheckIntervalData(0, nanoTime()))`
(`EventCountCircuitBreaker.java:429-430`). `performStateCheck` counts the event with a CAS on the interval data
(`:564-569`, `:593`), then decides on the counted value (`:573` → `StateStrategyClosed.isStateTransition`, `:264`) and
opens with `changeStateAndStartNewCheckInterval` (`:575` → `:401-402`). The classic trace (agent's and my re-run)
shows Thread 2's whole `close()` (`compareAndSet(OPEN, CLOSED): false`, `checkIntervalData.set(...)` at `:430`)
between Thread 1's counting CAS (`:593`) and its state CAS; `isOpen()` is `true` afterwards. Same pattern as F1.

**The code comment at the racing spot.** Between the counting CAS and the state change the code says
(`:571-572`):

> `// This might cause a race condition if other changes happen in between!`
> `// Refer to the header comment!`

It names exactly the window F2 uses (after the CAS at 569, before the transition at 573–575), and "other changes"
by other threads include a `close()`. The header it refers to accepts the consequence (`:125-134`):
"This implementation uses non-blocking algorithms to update the internal counter and state." … "It is deliberately
kept simple to avoid complex and time-consuming state checks." … "If the intervals become too short, there might be
race conditions causing spurious state transitions." … "there is no guarantee that the circuit breaker is triggered at
a specific point in time; there may be some delay (less than a check interval)."
The F2 outcome is a spurious state transition: the breaker opens on a count that `close()` has discarded. The comment
is in the first release of the class (tag `LANG_3_5`, `EventCountCircuitBreaker.java:332`), so the design is
deliberate. This is not a different, harmless window: it is the same window, and the comment accepts that it races.

**The effect is bounded.** With a real clock the open breaker repairs itself. In state `OPEN` the check interval is
the closing interval (`:277-279`); when it has ended (`:165-168`), the next `checkState()`/`incrementAndCheckState()`
starts a new interval (`:529-530`) and closes the breaker if the finished interval held fewer events than the closing
threshold (`:287-289`). After the race the interval holds 0 events (`:402`), so the breaker closes at the first check
after one closing interval, unless enough new events arrive, in which case staying open is right. The test's clock is
constant (`nanoTime()` returns 0), so the repair never shows there.

**Verdict: BY-DESIGN.** What speaks against it: the header ties the races to "too short" intervals, and here the
interval is one day. If the lead reads that restriction literally, the verdict would be REAL-BUG, BUG-SC, medium
(the breaker reports open, and rejects requests, for up to one closing interval). I judge the in-code comment, which
is unconditional and sits on the racing line, as the stronger statement.

**Upstream.** Not found (same searches as F1); `master` has the same `close()` and the same comment at 571–572.
`explanations/F2.md` and `stories/F2.json` describe the behaviour correctly but are not for publication.

## F3. A `Range` published through a plain field can report `hashCode() == 0`

**Source.** `private transient int hashCode;` (`Range.java:258`, comment "Cached output hashCode (class is
immutable)." at `:256`). The constructor (`:286-304`) writes the final fields `comparator` (`:292`/`:294`), `minimum` and
`maximum` (`:297-301`) and, last, `this.hashCode = hash(minimum, maximum);` (`:303`); `hashCode()` returns the field
(`:462`). My jmm re-run shows the agent's graph: `T0:20: Write Plain Range#2.hashCode write=1026`,
`T0:21: Freeze` of the three final fields only, `T0:22` plain write of the reference; `T1:6: Read^rsp Plain
Range#2.hashCode read=0`, `rf: T0:5` (the allocation). sc passes (agent's log). Unsafe publication of a non-final
field.

**Litmus files.** `herd/RangeHashPublish.java.litmus` (plain store of the hash, plain store of the reference; plain
reads): JAM21 Sometimes. The AArch64 files model the reader with an address dependency (`LDR X3,[X1]`;
`LDR W4,[X3]`) and the writer with the barrier HotSpot puts at the end of a constructor that wrote a final field —
`DMB ISH` (C2's `MemBarRelease`) in `-ctorbarrier.litmus`, `DMB ISHST` (interpreter at `return`, C1's
store-store barrier) in `-ctorbarrier-st.litmus` — between the hash store and the publishing store. That matches
addendum B1: the hash store is the constructor's last store, so the constructor-end barrier orders it before the
publication. Both: Never; the control without a barrier (`-plain.litmus`): Sometimes. On x86 the outcome needs
store-store reordering, which TSO forbids. Re-run results in `out/verify-logs/herd.txt`.
Same shape as the first run's Dubbo `TimeWindowQuantile` candidate (SPEC-ONLY in `data/rejected-candidates.json`).

**Upstream.** Not found. `Range.java` on `master` (fetched 2026-12-08) has the same field (`:258`) and constructor
store (`:303`). The agent's history note (commit fa2470369b, #1802) was not re-checked: the GitHub API rate limit.

**Verdict: SPEC-ONLY.** JAM21 allows it; HotSpot's code on Arm and x86 does not.

## T1. Lincheck: a timed park (`LockSupport.parkNanos`) is modelled as a park that waits forever under sc and jmm

Not in `LINCHECK-OPEN-DEFECTS.md` (L10–L33) nor among the fixed defects of `REPORT.md` (L01–L12, L17, L28): L03 is
`Condition.await` (bitwise RMW), L14 blocking queues that do not terminate, L32 the loop bound, L33 a hang inside
`retransformClasses`; none is about timed parking. JetBrains/lincheck issues matching "parkNanos" (#194, #542, #549,
#555, #568) concern the classic strategy (spin loops, executors, `delay`). New.

**Symptom.** `AtomicSafeInitializer.get()` waits for the initializing thread with
`LockSupport.parkNanos(1_000_000L)` in a loop (`AtomicSafeInitializer.java:130-145`, park at `:143`) and retries the
guard CAS after each park. Scenario `getRetry() ‖ getRetry(); getRetry()`, the first `initialize()` throws:
Thread 1 wins the guard, fails, releases it (`factory.set(null)`, `:136`); Thread 2 lost the CAS before that and parks.
On a JVM it wakes after 1 ms, wins the CAS and initializes. `out/logs/AtomicSafeInitializerTest.sc.log` (jmm the same):

```
= The execution has hung =
| getRetry(): IllegalStateException | getRetry(): <hung> |
|   LockSupport.parkNanos(1000000) at AtomicSafeInitializer.get(AtomicSafeInitializer.java:143)
|     PARK at LockSupport.parkNanos(LockSupport.java:376)
|     switch (reason: thread is parked)
All unfinished threads are in deadlock
  T1:17: Park^req T1          (the last event of Thread 2; no park response follows)
```

classic passes all 7 scenarios (`out/logs/AtomicSafeInitializerTest.classic.log`).

**Root cause** (paths relative to `./lincheck-src/`, commit 64b0c39d):
1. `jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/ParkingTransformer.kt:40-66` replaces
   `Unsafe.park(isAbsolute, time)` by `Injections.beforePark` + `Injections.park(descriptor, codeLocation)`;
   lines 46–47 (`pop2() // time`, `pop() // isAbsolute`) drop the timeout, and `Injections.park` has no timeout
   parameter (`bootstrap/src/sun/nio/ch/lincheck/Injections.java:626`). The strategy cannot tell `parkNanos` from `park`.
2. `ManagedStrategy.park` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1093-1114`)
   loops `while (parkingTracker.waitUnpark(threadId, allowSpuriousWakeUp) && ...)` and switches away; the only way out
   without an `unpark` is a spurious wake-up granted by the tracker (`allowSpuriousWakeUp` is true outside silent
   sections, `:1103`, `:1116-1130`).
3. classic: `ModelCheckingStrategy.kt:73` creates `ModelCheckingParkingTracker(allowSpuriousWakeUps = true)`;
   `isParked` returns `false` when both flags are set (`:746-748`), so `waitUnpark` returns `false` at once and every
   park returns immediately — which also covers the timeout of `parkNanos`.
4. sc/jmm: `EventStructureParkingTracker.waitUnpark`
   (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:1128-1135`)
   ignores `allowSpuriousWakeUp` — the comment at `:1128` reads "allowSpuriusWakeup has been added and not sure how to
   use that" — and returns `true` until `addParkResponseEvent` can pair the park request with an unpark
   (`EventStructure.kt:1510-1513`). With no unpark coming, the thread is blocked for ever and the run is reported as a
   deadlock.

So under the event-structure checker every park waits for an unpark: no spurious wake-up and no timeout. For an
untimed park that is only incomplete; for `parkNanos`/`parkUntil`, whose return after the timeout is guaranteed, it
turns every polling loop that relies on the timeout into a false deadlock. A fix needs the timeout passed to the
strategy and a second kind of park response (timed out) that the event structure can add without an unpark.

**Shortest reproduction** (`tests/ToolGapTimedParkTest.kt`, written by the verifier):

```kotlin
@Operation fun nap(): Int { LockSupport.parkNanos(1_000_000L); return 1 }
// custom scenario: parallel { thread { nap() }; thread { nap() } }
```

```
bin/hunt-compile repos/commons-lang repos/commons-lang/tests/ToolGapTimedParkTest.kt
bin/hunt-run repos/commons-lang ToolGapTimedParkTest sc 120        # FAIL: "nap(): <hung> | nap(): <hung>",
                                                                   #       "All unfinished threads are in deadlock"
bin/hunt-run repos/commons-lang ToolGapTimedParkTest classic 120   # PASS
```

Logs: `out/verify-logs/ToolGapTimedParkTest.sc.log`, `out/verify-logs/ToolGapTimedParkTest.classic.log`.
On a JVM both calls return 1 after 1 ms.

## Runs made by the verifier

All from `.` with `HUNT_LOG_DIR=repos/commons-lang/out/verify-logs`; 6 `hunt-*` calls, no jcstress.

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/commons-lang repos/commons-lang/tests/ToolGapTimedParkTest.kt` | compiled 1 file |
| 2 | `bin/hunt-run repos/commons-lang FindingThresholdCloseRaceTest classic 120` | FAIL (11.9 s), same results and trace as the agent's |
| 3 | `bin/hunt-run repos/commons-lang org.apache.commons.lang3.concurrent.FindingEventCountCloseRaceTest classic 120` | FAIL (12.8 s), same trace |
| 4 | `bin/hunt-run repos/commons-lang ToolGapTimedParkTest sc 120` | FAIL (10.2 s), deadlock in `parkNanos` |
| 5 | `bin/hunt-run repos/commons-lang ToolGapTimedParkTest classic 120` | PASS (9.9 s) |
| 6 | `bin/hunt-run repos/commons-lang FindingRangeHashCodePublicationTest jmm 120` | FAIL (11.5 s), `readHash(): 0`, same graph |
| — | `bin/hunt-herd` on the four `herd/RangeHashPublish*` files | JAM21 Sometimes; Arm: plain Sometimes, ctorbarrier Never, ctorbarrier-st Never (`out/verify-logs/herd.txt`) |
