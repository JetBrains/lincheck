# apache/commons-lang — org.apache.commons:commons-lang3:3.22.0

## Scope
JDK 17 (the class files are Java 8, version 52). 10 `hunt-*` calls were used out of 18.

There are no relaxed accesses in commons-lang3: the grep of GUIDE §3a finds only the method name
`TimedSemaphore.getAcquireCount`, and the concurrent package is built from `AtomicReference`, `AtomicLong`, `volatile`
and `synchronized`. Four structures were chosen:

- `concurrent.ThresholdCircuitBreaker` and `concurrent.EventCountCircuitBreaker`: lock-free state machines built from
  two atomics each (state, counter), where compound operations (`close()`, `open()`, `incrementAndCheckState`) are not
  atomic. GUIDE §3a.4: worth one test each, but `jmm` cannot differ from `sc`.
  `EventCountCircuitBreaker` was tested with a constant clock: the package-private `nanoTime()`
  (`EventCountCircuitBreaker.java:511`) is overridden by a subclass in the library's package. With a constant clock and a
  one-day interval no check interval ever ends, which keeps the documented short-interval races out
  ("If the intervals become too short, there might be race conditions causing spurious state transitions",
  lines 130–131).
- `concurrent.AtomicSafeInitializer`: a hand-written protocol (guard CAS, parkNanos polling, retry after a failed
  `initialize()`), recently changed upstream (b368d10351, 0f211efaf1). Contract (`AtomicSafeInitializer.java:27-29`):
  "ensures that the {@link #initialize()} method is called only once".
- `Range`: a value class whose cached hash is a non-final plain field written in the constructor
  (`Range.java:258`, `:303`), the shape where racy publication matters; the class is documented
  "#ThreadSafe# if the objects and comparator are thread-safe" (`Range.java:35`).

Threading contracts: the package says "These classes are thread-safe" (`concurrent/package-info.java:20`);
`ThresholdCircuitBreaker` adds "#Thread safe#" (`ThresholdCircuitBreaker.java:50`).

Left out:
`AtomicInitializer` (documented to allow several `initialize()` calls; the same `AtomicReference` design),
`LazyInitializer` (textbook double-checked locking on a `volatile` field), `Memoizer` (its correctness lives in
`ConcurrentHashMap` and `FutureTask`, where `jmm` failures are checker artefacts, addendum B1.4),
`BackgroundInitializer` / `MultiBackgroundInitializer` / `CallableBackgroundInitializer` (all state `synchronized`,
executor based), `TimedSemaphore` (scheduler and timer), `LockingVisitors` (thin wrappers around JDK locks),
`BasicThreadFactory` (an `AtomicLong` counter), `ConstantInitializer` / `ConcurrentUtils` (no shared mutable state),
`FastDateParser` / `FastDatePrinter` / `FastDateFormat` (static caches, addendum B3), `EventListenerSupport`
(`java.lang.reflect.Proxy`, B3), the racy single-read string caches of `Range`, `Fraction` and `CharRange` (each
reads the field once since LANG-1837, fixed in 3.22.0, and publishes an immutable `String`), and the classes that are
not thread-safe by contract (`Mutable*`, `StrBuilder`, `StopWatch`).
The budget allowed 4 structures, so these were dropped.
No copy of a structure that the first run tested is in this library.

## Results
Random tests: 2 threads × 2 operations, 1 before (0 for the initializer), 1 after, 1000 invocations per scenario.
Custom scenarios: 10,000 invocations. Checker timeout 120 s. `not run`: `hunt-run-class` stops after a `jmm` pass.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ThresholdCircuitBreakerTest (first version) | org.apache.commons.lang3.concurrent.ThresholdCircuitBreaker | inc(d) returning the result, open, close, isOpen; 8 random | FAIL | FAIL | FAIL | WRONG-TEST (fixed, see Notes) |
| ThresholdCircuitBreakerTest | org.apache.commons.lang3.concurrent.ThresholdCircuitBreaker | inc(d) without result, open, close, isOpen; 8 random | not run | not run | PASS | NO-FINDING (the random scenarios did not produce F1's race) |
| FindingThresholdCloseRaceTest | org.apache.commons.lang3.concurrent.ThresholdCircuitBreaker | custom: inc(2); inc(1) ‖ close(); isOpen() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| org.apache.commons.lang3.concurrent.EventCountCircuitBreakerTest | org.apache.commons.lang3.concurrent.EventCountCircuitBreaker (constant clock) | inc, checkState (without results), open, close, isOpen; 8 random | not run | not run | PASS | NO-FINDING (the random scenarios did not produce F2's race) |
| org.apache.commons.lang3.concurrent.FindingEventCountCloseRaceTest | org.apache.commons.lang3.concurrent.EventCountCircuitBreaker (constant clock) | custom: inc(); inc() ‖ close(); isOpen() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| AtomicSafeInitializerTest | org.apache.commons.lang3.concurrent.AtomicSafeInitializer | get (always succeeds), getRetry (first initialize() throws), isInitializedRetry; 6 random + 1 custom | PASS | FAIL | FAIL | NO-FINDING; sc/jmm TOOL-GAP (T1) |
| FindingRangeHashCodePublicationTest | org.apache.commons.lang3.Range | custom: publish() ‖ readHash() through a plain field | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |

## Findings

### F1. `ThresholdCircuitBreaker.close()` racing with a tripping increment leaves the breaker open with a zero counter — BUG-SC
- Test: `tests/FindingThresholdCloseRaceTest.kt`; logs: `out/logs/FindingThresholdCloseRaceTest.{classic,sc,jmm}.log`.
  Plain-language explanation: `explanations/F1.md`, state story: `stories/F1.json`.
- Scenario and results (threshold 2), identical under all three checkers:

  | Thread 1 | Thread 2 |
  |---|---|
  | inc(2): void | |
  | inc(1): void | closeBreaker(): void |
  | isOpen(): true | |

  If the increment comes first, `close()` closes the breaker afterwards; if `close()` comes first, the counter is 1,
  not above 2. Both orders end closed. Observed: open, with counter 0.
- Explanation: `close()` is `super.close()` = `changeState(CLOSED)`, a CAS from `OPEN` (`AbstractCircuitBreaker.java:117`,
  `:133`), then `used.set(0)` (`ThresholdCircuitBreaker.java:99-100`). `incrementAndCheckState` adds to the counter
  (`:136`), decides on that value (`:141`) and opens with a separate CAS (`:142` → `AbstractCircuitBreaker.java:163`,
  `:117`). The classic trace: Thread 1 reaches counter 3 and enters `changeState(OPEN)`; Thread 2's whole `close()` runs
  (its CAS fails on the still-closed breaker, then the counter is reset); Thread 1's CAS `CLOSED → OPEN` succeeds.
  All accesses are atomic; this is a plain atomicity violation, not a memory-model effect.
- Contract: "#Thread safe#" (`ThresholdCircuitBreaker.java:50`); "These classes are thread-safe"
  (`concurrent/package-info.java:20`); `close()`: "Closes this circuit breaker. Its state is changed to closed."
  (`CircuitBreaker.java:54`) and "Resets the internal counter back to its initial value (zero)."
  (`ThresholdCircuitBreaker.java:94`); the breaker "opens if the requested increment amount is greater than a given
  threshold" (`:24`). After the race it is open with counter 0, and `ThresholdCircuitBreaker` never closes itself, so it
  rejects everything until the next `close()`.
- Hardware: not a relaxed-memory pattern; a thread switch between two lines is enough (classic reproduces it).
  No jcstress run (not store buffering).
- Upstream: not found. JIRA LANG has LANG-1333 (open, `checkState` return value vs. Javadoc) and GitHub #1100 (same);
  nothing about `close()`. Master (2026-11-28) has the same `close()` and `incrementAndCheckState`.
- Confidence: high that the behaviour is real (deterministic interleaving, all three checkers); medium that the
  maintainers treat it as a bug — the contract is the generic thread-safety statement plus the documented effect of
  `close()`.

### F2. `EventCountCircuitBreaker.close()` racing with the tripping event leaves the breaker open with an empty interval — BUG-SC
- Test: `tests/FindingEventCountCloseRaceTest.kt` (package `org.apache.commons.lang3.concurrent`); logs:
  `out/logs/org.apache.commons.lang3.concurrent.FindingEventCountCloseRaceTest.{classic,sc,jmm}.log`.
  Plain-language explanation: `explanations/F2.md`, state story: `stories/F2.json`.
- Scenario and results (opening threshold 1, interval one day, clock constant 0), identical under all three checkers:

  | Thread 1 | Thread 2 |
  |---|---|
  | inc(): void | |
  | inc(): void | closeBreaker(): void |
  | isOpen(): true | |

- Explanation: `close()` is `changeState(CLOSED)` and then `checkIntervalData.set(new CheckIntervalData(0, nanoTime()))`
  (`EventCountCircuitBreaker.java:429-430`). `performStateCheck` counts the event by CAS on the interval data
  (`:564-569`, `:593`), decides on the counted value (`:573`, `:264`) and only then opens via
  `changeStateAndStartNewCheckInterval` (`:575`, `:401-402`). The classic trace has Thread 2's whole `close()` between
  Thread 1's counting CAS and its state CAS. Atomic accesses only; an SC atomicity violation.
- Contract: "These classes are thread-safe" (`concurrent/package-info.java:20`); `close()`: "A new check interval is
  started. If too many events are received in this interval, the circuit breaker changes again to state open."
  (`EventCountCircuitBreaker.java:421-422`) — after the race the new interval holds no events and the breaker is open.
  Against it: the comment at the racing spot, "This might cause a race condition if other changes happen in between!
  Refer to the header comment!" (`:571-572`), and the header, which limits races to short intervals (`:130-131`); the
  interval here is one day and never ends. With a real clock the breaker closes itself only after a whole closing
  interval with few events (`:287-289`), so the lost `close()` costs up to one closing interval (10 minutes in the
  class's own example, `:100`).
- Hardware: not a relaxed-memory pattern; classic reproduces it. No jcstress run.
- Upstream: not found (JIRA LANG search for circuit breaker issues: LANG-1085, LANG-1333, LANG-1339, LANG-1370; none
  about `close()`). Master has the same code.
- Confidence: high that the behaviour is real; low to medium that the maintainers call it a bug, because the code
  comment shows that the transition window is known.

### F3. A `Range` published through a plain field can report `hashCode() == 0` — JMM-SPEC-ONLY
- Test: `tests/FindingRangeHashCodePublicationTest.kt`; logs: `out/logs/FindingRangeHashCodePublicationTest.{sc,jmm}.log`;
  herd: `herd/RangeHashPublish*.litmus`, results in `out/logs/herd.txt`.
- Scenario and results under `jmm` (`sc` passes):

  | Thread 1 | Thread 2 |
  |---|---|
  | publish(): void | readHash(): 0 |

  `readHash()` returns -1 before the publication and `Objects.hash(2, 3)` = 1026 after it; 0 is neither.
- Explanation: the constructor writes the hash with a plain store into a non-final field (`Range.java:303`, field at
  `:258`, `private transient int hashCode`); `hashCode()` returns the field (`:462`). In the execution graph
  `T0:20 Write Plain Range#2.hashCode write=1026`, `T0:21 Freeze` covers only `comparator`, `maximum`, `minimum`,
  `T0:22` publishes the reference with a plain write, and the reader's `T1:6 Read Plain Range#2.hashCode read=0` reads
  from the allocation (`rf: T0:5`). Unsafe publication of a non-final field: JLS 17.5 guarantees only final fields.
- Model check: `herd/RangeHashPublish.java.litmus`: JAM21 **Sometimes**. AArch64 for HotSpot's code:
  `herd/RangeHashPublish-ctorbarrier.litmus` (the `DMB ISH` that C2 emits at the end of a constructor that wrote a
  final field; `Range` writes three) **Never**, `herd/RangeHashPublish-ctorbarrier-st.litmus` (`DMB ISHST`, interpreter
  and C1, addendum B1) **Never**; control without the barrier, `herd/RangeHashPublish-plain.litmus`, **Sometimes**.
  The reader's load of the hash depends on the loaded reference. Same shape as the first run's Dubbo
  `TimeWindowQuantile` candidate, rejected as SPEC-ONLY.
- Contract: "#ThreadSafe# if the objects and comparator are thread-safe" (`Range.java:35`). Whether that covers racy
  publication is the reader's call; JLS-safe immutability would need the field to be final.
- Hardware: not reproducible on x86 (message passing); on AArch64 HotSpot's constructor barrier forbids it.
- Upstream: not found. History: 3.20.0 computed the hash lazily; 3.21.0 and 3.22.0 compute it in the constructor into
  a non-final `transient` field; master had it `private final int` for a while, and commit fa2470369b (2026-09-25,
  "Fix Range serialization compatibility and hash reconstruction", #1802) made it `transient` and non-final again.
- Confidence: high that the JMM allows it and that HotSpot does not produce it: listed for the record, not a bug.

## Tool gaps and limitations met
- T1. **Timed park is modelled as an untimed park by the event-structure checker.** `AtomicSafeInitializer.get()` waits
  with `LockSupport.parkNanos(1_000_000L)` in a loop (`AtomicSafeInitializer.java:143`). Under `sc` and `jmm` the
  waiting thread parks and the report says "All unfinished threads are in deadlock"
  (`out/logs/AtomicSafeInitializerTest.{sc,jmm}.log`, scenario `getRetry() ‖ getRetry(); getRetry()`: Thread 1's
  `initialize()` throws and it releases the guard; Thread 2's CAS read the guard before that release, so it parks, and
  nothing ever unparks it). On a JVM `parkNanos` returns after 1 ms and the loop retries; `classic`, which allows
  spurious wake-ups, passes all 7 scenarios. Cause in Lincheck 64b0c39d:
  `EventStructureParkingTracker.waitUnpark(threadId, allowSpuriousWakeUp)` ignores `allowSpuriousWakeUp`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt`, around
  line 1130: "allowSpuriusWakeup has been added and not sure how to use that"), and the timeout of `Unsafe.park` is
  dropped by `ParkingTransformer`. Not in `LINCHECK-OPEN-DEFECTS.md`. No reproducer written (scout mode).
- `ThresholdCircuitBreaker.incrementAndCheckState` uses `AtomicLong.accumulateAndGet` with a lambda: `classic` does not
  switch inside it (addendum B2); the lambda only adds, so nothing is missed here.

## Notes
- WRONG-TEST, fixed: the first `ThresholdCircuitBreakerTest` returned the result of `incrementAndCheckState` and failed
  under all three checkers on `inc(1); inc(1) ‖ inc(1)` → `false, false` (logs and the first test version kept in
  `out/logs/v1-return-value/`). The method is documented as "the monitored value is incremented before the state check
  is performed" and returns whether the breaker "is now closed" (`CircuitBreaker.java:60-66`); the code re-reads the
  state (`ThresholdCircuitBreaker.java:144`), so a concurrent increment that trips the breaker makes the other one return
  `false` legitimately. The tests now drop the return values and observe the state with `isOpen()`; F1 and F2 fail on
  the final state alone. The fixed version ran `jmm` only (PASS), so `out/logs/ThresholdCircuitBreakerTest.classic.log`
  and `.sc.log` are still the first version's logs (identical copies in `out/logs/v1-return-value/`);
  `ThresholdCircuitBreakerTest.jmm.log` is the fixed version's.
- The random breaker tests pass: their 8 scenarios never combine a counter at the threshold, an increment and a
  `close()` in the other thread, and an `isOpen()` afterwards. The custom scenarios do.
- The breaker tests warm up the classes (`State` enum, `EnumMap` strategy map, the accumulator lambda) in a companion
  `init` block before the checker starts (addendum B3).
- `AtomicSafeInitializerTest` logs `[WARN] Failed to get object field offset for field arg$1` (a lambda's captured
  field); it had no visible effect.
- Not verified on a plain JVM: the kit allows JVMs only through the checkers.
