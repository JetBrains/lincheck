# Netflix/Hystrix — com.netflix.hystrix:hystrix-core:1.5.18

Scout pass: 12 of 12 `hunt-*` calls used (list in Notes), JDK 17, no jcstress.
Every entry under "Findings" is a *candidate*; each one says what is verified and what is not.

## Scope
Hystrix 1.5.18 is mostly RxJava plumbing over JDK atomics. Shared memory is accessed without a volatile, atomic or
locked access on both sides in two places that a model checker can reach (1 and 2 below);
they were chosen together with the class the brief names first (3):

1. **`com.netflix.hystrix.util.LongAdder` / `LongMaxUpdater`** (base class `Striped64`, the jsr166e copies).
   A new `Cell` is attached to the table with a plain array store (`Striped64.java:238`) and the slots are read
   with plain array loads (`LongAdder.java:83,118`, `LongMaxUpdater.java:77,99`).
2. **`com.netflix.hystrix.strategy.concurrency.HystrixRequestVariableDefault`** ("@ThreadSafe") with its
   **`HystrixRequestContext`**: the field `state` is plain (`HystrixRequestContext.java:119`), `shutdown()` nulls it
   (`:143`) and the other threads of the request read it unsynchronized (`:85`, `HystrixRequestVariableDefault.java:78`).
   This is live code: request cache, request log and collapsers use it through
   `HystrixLifecycleForwardingRequestVariable`.
3. **`com.netflix.hystrix.util.HystrixRollingNumber`** ("@ThreadSafe"): only atomics, CAS and a `tryLock`, so it cannot
   differ between `sc` and `jmm` except through the `Striped64` counters in its buckets; tested once with random
   scenarios, plus one custom scenario for a plain-interleaving suspicion about bucket rolls.

Since 1.5.0 Hystrix itself no longer uses `HystrixRollingNumber` and the `Striped64` classes
(`super(null)` in `HystrixCommandMetrics.java:186`, `HystrixThreadPoolMetrics.java:157`, `HystrixCollapserMetrics.java:119`):
they are public legacy utilities of the artifact. The upstream `master` copies of the six source files involved in the
findings (`Striped64`, `LongAdder`, `LongMaxUpdater`, `HystrixRollingNumber`, `HystrixRequestContext`,
`HystrixRequestVariableDefault`) are identical to the 1.5.18 sources jar, and the project is in maintenance mode.

Left out:
- `HystrixRollingPercentile` — its Javadoc promises nothing about thread safety (`PercentileSnapshot` is "@NotThreadSafe"),
  and the maintainers call it unused since 1.5.0 (issue #1392). Read only: `PercentileBucketData.addValue` reserves the
  index before it stores the value (`HystrixRollingPercentile.java:329`), so a snapshot taken in between counts a 0.
- `HystrixCircuitBreaker` (wall clock, `HystrixCircuitBreaker.java:168`), `HystrixCommandMetrics` and every `metric.*`
  stream (RxJava on real schedulers), `HystrixTimer`, `HystrixThreadPool`, `HystrixContextScheduler` (thread pools),
  `collapser.RequestBatch` / `CollapsedRequestSubject` (need archaius-backed properties and RxJava subjects).
  Read only, not run: `HystrixCommandMetrics.healthCountsStream` is a plain field written under `synchronized`
  (`HystrixCommandMetrics.java:201-204`) and read without it (`:370`);
  `CollapsedRequestSubject.outstandingSubscriptions` is a volatile updated with `++` / `--` (`:64`, `:70`).
- `Hystrix.ConcurrentStack` (private, Treiber stack, published by CAS), `InternMap`, `HystrixRequestCache`,
  `HystrixRequestLog` (JDK collections only).

Threading contracts used by the tests: `HystrixRequestVariableDefault` — "By design a HystrixRequestVariables is
intended to be accessed by all threads in a user request" (`HystrixRequestVariableDefault.java:43`), every test operation
attaches the shared context to its thread first, as `HystrixContextRunnable.java:54` does;
`LongAdder` / `LongMaxUpdater` — any thread may update, `sum()` / `max()` are exact only "in the absence of concurrent
updates", so the tests read them only in the post part; `HystrixRollingNumber` — "@ThreadSafe" (`HystrixRollingNumber.java:47`).

## Results
Custom scenarios (`iterations(0)`, up to 10,000 executions, no scenario minimization) unless stated otherwise.
Test classes with a package prefix are in `com.netflix.hystrix.util` (package-private constructors and fields).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LongMaxUpdaterSeededCellTest | com.netflix.hystrix.util.LongMaxUpdater | custom: retryUpdate (initial part), update ×2, max | PASS | PASS | FAIL | BUG-JMM-WEAK, provisional (F1) |
| LongMaxUpdaterCellPublicationTest | com.netflix.hystrix.util.LongMaxUpdater | custom, public API only, 3 threads: update ×4, max | not run | PASS | FAIL | BUG-JMM-WEAK, provisional (F1) |
| RequestVariableStaleStateTest | com.netflix.hystrix.strategy.concurrency.HystrixRequestVariableDefault + HystrixRequestContext | custom: get ×2 ‖ shutdown, both failures of get folded | not run | PASS | FAIL | BUG-JMM-WEAK, provisional (F2) |
| RequestVariableShutdownRaceTest | same | custom: get ‖ shutdown | FAIL | FAIL | FAIL | BUG-SC (F3) |
| RollingNumberCumulativeSumRollNoYieldTest | com.netflix.hystrix.util.HystrixRollingNumber | custom: tick, increment ‖ increment, then getRollingSum, getCumulativeSum; `loopIterationsBeforeThreadSwitch(40)` | FAIL | not run | not run | BUG-SC, provisional, arguably BY-DESIGN (F4) |
| RollingNumberCumulativeSumRollTest | com.netflix.hystrix.util.HystrixRollingNumber | the same scenario with default options | PASS | FAIL | FAIL | TOOL-GAP (sc, jmm: G1; classic misses F4: G2) |
| LongAdderSeededCellTest | com.netflix.hystrix.util.LongAdder | custom: retryUpdate (initial part), add ×2, sum | not run | PASS | FAIL | JMM-SPEC-ONLY (F5) |
| HystrixRollingNumberTest | com.netflix.hystrix.util.HystrixRollingNumber | 8 random scenarios × 1000, 2 threads × 2 (+1, +1), constant clock: add, updateRollingMax, getValueOfLatestBucket | not run | not run | PASS | NO-FINDING |
| LongAdderCellPublicationTest | com.netflix.hystrix.util.LongAdder | custom, public API only, 3 threads | not run | not run | not run | — (compiled only; call cap) |
| RollingNumberCumulativeSumReplayTest | com.netflix.hystrix.util.HystrixRollingNumber | single-threaded replay of F4 (`replay`) | not run | — | — | — (compiled only; call cap) |

## Findings

### F1. `LongMaxUpdater.update()` is lost when it reads the default 0 of a freshly attached cell — BUG-JMM-WEAK (provisional)
- Tests: `tests/Striped64CellPublicationTests.kt`, classes `LongMaxUpdaterSeededCellTest` (minimal) and
  `LongMaxUpdaterCellPublicationTest` (public API only);
  logs `out/logs/com.netflix.hystrix.util.LongMaxUpdaterSeededCellTest.{jmm,sc,classic}.log`,
  `out/logs/com.netflix.hystrix.util.LongMaxUpdaterCellPublicationTest.{jmm,sc}.log`.
- Scenario and results. The second argument is the table slot the calling thread's hash code selects.
  Minimal (the initial part creates the table with one cell in slot 0 through `retryUpdate`, see Notes):

  | Thread 1 | Thread 2 |
  |---|---|
  | seedCell(-20, 0): void | |
  | update(-7, 1): void | update(-5, 1): void |
  | max(): -7 | |

  Public API only:

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | update(-20, 1): void | update(-10, 0): void | update(-5, 1): void |
  | update(-7, 1): void | | |
  | max(): -7 | | |

  All updates have returned and `max()` runs alone, yet it reports -7 instead of -5.
- Explanation (event numbers of the minimal log).
  Thread 1 finds slot 1 empty and attaches a cell in `Striped64.retryUpdate`:
  `Cell r = new Cell(x)` (`Striped64.java:230`) executes the constructor `Cell(long x) { value = x; }`
  (`:111`, **volatile** write of -7, `T0:73`); then `busy == 0 && casBusy()` (`:231`, volatile read and CAS, `T0:74-82`),
  `rs = cells` (`:235`, volatile read), and `rs[j] = r` (`:238`, **plain** array store, `T0:87`), `busy = 0` (`:242`).
  Thread 2 in `LongMaxUpdater.update`: `as = cells` (`:72`, volatile), `a = as[(n - 1) & h]` (`:77`, **plain** array load,
  `T1:21`, reads Thread 1's store `T0:87`), `(v = a.value) < x` (`:78`, **volatile** read, `T1:23`, `rf: T0:72` —
  the allocation of the cell, i.e. the default 0). `0 < -5` is false, so `update` returns without a CAS.
  (The log prints both reads as `LongMaxUpdater.java:76`: the class file attributes the whole `if` to its first line.)
  The reader's only link to the writer is the racy plain load, which creates no happens-before edge, so the volatile read
  of `value` is not ordered after the constructor's volatile write: unsafe publication of an object whose field is
  volatile rather than final. In the public-API scenario the table is created by Thread 2 after losing the CAS on
  `base`, the rest is identical (event numbers of that log: table creation `T1:23`, `T1:45-49`; constructor write
  `T0:99`; slot store `T0:113`; slot load `T2:21`, `rf: T0:113`; `value` read `T2:23`, `rf: T0:98`, the allocation).
- Contract: `update` — "Updates the maximum to be at least the given value." (`LongMaxUpdater.java:66`);
  `max` — "Invocation in the absence of concurrent updates returns an accurate result" (`:85-86`).
- Model cross-checks (herd7, no JVM): `herd/LongMaxUpdaterStaleCellValue.java.litmus` (the accesses of both threads
  under JAM21): **Sometimes**; distilled `herd/CellPublishRead.java.litmus`: Sometimes.
  `herd/LongMaxUpdaterStaleCellValue-arm-casal.litmus` and `-arm-llsc.litmus` (HotSpot C2's AArch64 sequences: `STLR value`,
  `LDAR busy`, CAS, `LDAR cells`, `STR slot` against `LDAR cells`, `LDR slot`, `LDAR value` through the loaded pointer):
  **Never**. Without the writer's volatile accesses between the two stores it would be Sometimes
  (`herd/CellPublishReadNoBusyRead-arm.litmus`), so it is the `busy` / `cells` accesses that order the stores on Arm.
- Hardware: not an SB pattern; x86-TSO keeps the writer's store order and the reader's load order, the Arm model
  forbids it for the instructions HotSpot emits; a compiler would have to reorder the reader's dependent loads.
  jcstress not run (scout mode).
- Upstream: not found in the Hystrix tracker; `master` is identical. The JDK has the same shape
  (JDK 17 `java.util.concurrent.atomic.Striped64.java:126,241-248`, `LongAccumulator.java:115-118`), read, not tested.
  Inside the artifact the only user is `HystrixRollingNumber` (`updateRollingMax`, `CumulativeSum.addBucket`),
  whose updaters start at 0 (`HystrixRollingNumber.java:392-394`); with values ≥ 0 a stale 0 never suppresses a needed
  update, so the candidate concerns direct users of the public class with values below 0.
- Verified: `jmm` FAIL and `sc` PASS for both scenarios, `classic` PASS for the minimal one; explained from the library's
  lines; contract quoted; JAM21 and Arm verdicts. Not verified: `classic` for the public-API scenario; any real execution.
- Confidence: high that the checker and JAM21 allow it; low that any JVM shows it. Provisional class BUG-JMM-WEAK because
  JAM21 allows it; the Arm verdict and the JDK precedent argue for JMM-SPEC-ONLY — the lead's call.

### F2. A thread that has seen the request context shut down sees it alive again (`HystrixRequestContext.state` is a plain field) — BUG-JMM-WEAK (provisional)
- Test: `tests/RequestVariableTests.kt`, class `RequestVariableStaleStateTest`;
  logs `out/logs/RequestVariableStaleStateTest.{jmm,sc}.log`.
- Scenario and results ("no context" = `get()` threw `IllegalStateException` or `NullPointerException`, folded so that
  F3 is not reported again; the variable's initial value is 7):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(): no context | shutdown(): void |
  | get(): 7 | |

- Explanation. `shutdown()` ends with `state = null` (`HystrixRequestContext.java:143`, **plain** write, `T1:40`).
  `HystrixRequestVariableDefault.get()` reads `state` three times with **plain** reads: twice through
  `getContextForCurrentThread()` (`HystrixRequestContext.java:85`, called from `HystrixRequestVariableDefault.java:75` and `:78`)
  and once directly (`:78`). In the first `get()` the third read (`T0:20`) returns the null written by `T1:40`.
  In the second `get()` all three reads (`T0:48`, `T0:52`, `T0:54`) return the old map again (`rf: T-1:0`, the initial
  value): plain reads of one thread need not be coherent. `get()` then creates a new value in the map of the dead context
  (`:96-102`), which no `shutdown` will ever clean up.
- Contract: "If HystrixRequestVariableDefault is used … and this context has not been initialized then an
  IllegalStateException will be thrown" (`HystrixRequestContext.java:39`); the code comment at `:86-88` states the
  mechanism that relies on visibility: "context.state can be null when context is not null if a thread is being re-used
  and held a context previously, the context was shut down but the thread was not cleared";
  "HystrixRequestVariables attached to a thread will be cleared at the end of every user request by
  HystrixRequestContext#shutdown" (`HystrixRequestVariableDefault.java:32`).
- Model cross-checks: `herd/PlainReadIncoherence.java.litmus` (JAM21): **Sometimes**;
  `herd/PlainReadIncoherence-arm.litmus` (`STR` against two `LDR`): **Never**.
- Hardware: neither x86-TSO nor the Arm model (litmus above) returns the old value after the new one to two loads of
  one thread; it takes a compiler that merges or reorders the loads. Not reproducible by jcstress on x86 (not run).
- Upstream: not found; `master` is identical.
- Verified: `jmm` FAIL, `sc` PASS; explained from the library's lines; contract quoted; JAM21 and Arm verdicts.
  Not verified: `classic` (not run); any real execution. Under plain interleavings a `get()` that passed its checks
  before `shutdown()` can also write into the dead map, so the leak itself is not relaxed-memory-only —
  only the order "shut down, then alive again" within one thread is.
- Confidence: high that the JMM allows it (missing `volatile`); low that HotSpot produces it.

### F3. `HystrixRequestVariableDefault.get()` throws `NullPointerException` instead of `IllegalStateException` when the context is shut down concurrently — BUG-SC
- Test: `tests/RequestVariableTests.kt`, class `RequestVariableShutdownRaceTest`;
  logs `out/logs/RequestVariableShutdownRaceTest.{classic,sc,jmm}.log`.
- Scenario and results (identical in all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(): 7 | |
  | get(): NullPointerException | shutdown(): void |

- Explanation. `get()` checks `getContextForCurrentThread() == null` (`HystrixRequestVariableDefault.java:75`, throws the
  documented `IllegalStateException` at `:76`) and then calls `getContextForCurrentThread().state` again (`:78`).
  `shutdown()` sets `state = null` in between (`HystrixRequestContext.java:143`).
  Classic trace: the second `getContextForCurrentThread()` returns null and `.state` is dereferenced on it (`:78`).
  `sc` / `jmm` graphs: the second call still returns the context, the field read at `:78` returns null
  (`T0:107` / `T0:109`, `rf:` the write at `:143`) and `variableMap.get(this)` (`:81`) throws.
  A check-then-act race on a plain field; relaxed memory plays no role (`sc` and `classic` fail too).
- Contract: the class Javadoc quoted in F2 (`HystrixRequestContext.java:39-41`) promises `IllegalStateException`.
  Upstream treated the unraced variant as a defect: issue #995 ("NPE should not be happening"), fixed by PR #1093
  ("Fixed NPE on request cache when HystrixRequestContext is not initialized", merged 2016-02-08).
- Hardware: plain interleaving, no jcstress needed (none run).
- Upstream: this race not found in the tracker; `master` is identical.
- Verified: `classic`, `sc`, `jmm` all FAIL with the same results; interleaving read from the classic trace; contract quoted.
  Not verified: nothing further. Severity is low (wrong exception type), and it needs a `shutdown()` that overlaps a
  worker thread of the same request, e.g. after a command timeout.
- Confidence: high that it is real; medium that the maintainers would call it a bug rather than misuse.

### F4. An `increment()` that races with a bucket roll never reaches `HystrixRollingNumber.getCumulativeSum()` — BUG-SC (provisional, arguably BY-DESIGN)
- Test: `tests/HystrixRollingNumberTests.kt`, class `RollingNumberCumulativeSumRollNoYieldTest`;
  log `out/logs/com.netflix.hystrix.util.RollingNumberCumulativeSumRollNoYieldTest.classic.log`.
  Default-option twin `RollingNumberCumulativeSumRollTest`: `classic` PASS, `sc` / `jmm` FAIL with a checker error
  (see "Tool gaps", G1 and G2).
- Scenario and results (manual clock, 10 buckets of 1 ms, `tick` advances the clock by 1 ms, first bucket created before
  the threads start):

  | Thread 1 | Thread 2 |
  |---|---|
  | tick(): void | increment(): void |
  | increment(): void | |
  | rollingSum(): 2 | |
  | cumulativeSum(): 1 | |

- Explanation (classic trace). `increment` is `getCurrentBucket().getAdder(type).increment()` (`HystrixRollingNumber.java:99`).
  Thread 2 obtains the current bucket (`:264-269`) and is preempted inside `LongAdder.add` after `cells ➜ null`.
  Thread 1, one bucket later, rolls: `buckets.addLast(new Bucket(…))` (`:321`) and `cumulativeSum.addBucket(lastBucket)`
  (`:323`), which copies the old bucket's counter once (`getAdder(type).add(lastBucket.getAdder(type).sum())`, `:462`,
  `LongAdder#1.sum(): 0`). Thread 2 resumes and adds 1 to the old bucket (`casBase(0, 1): true`).
  `getCumulativeSum` is `getValueOfLatestBucket(type) + cumulativeSum.get(type)` (`:158`) = 1 + 0;
  the old bucket is never copied again. Plain interleaving; every access involved is volatile or a CAS.
- Contract: "@ThreadSafe" (`:47`); `getCumulativeSum` — "@return cumulative sum of all increments and adds" (`:152`).
  Against it: the comments "this isn't 100% atomic … we're accepting a 'point in time' best attempt" (`:155-156`, about
  the read) and "the timing won't be exact to the millisecond as to what data ends up in a bucket, but that's acceptable"
  (`:285`). They accept a write landing in the previous bucket; whether they accept its permanent loss from the
  cumulative sum is the open question.
- Hardware: plain interleaving, none run.
- Upstream: not found; `master` is identical; the class is unused by Hystrix since 1.5.0.
- Verified: `classic` FAIL with `loopIterationsBeforeThreadSwitch(40)`; explained from the trace; contract quoted.
  Not verified: `sc` / `jmm` (the checker cannot execute a bucket roll); with default options `classic` passes;
  the single-threaded replay `RollingNumberCumulativeSumReplayTest` was compiled but not run.
- Confidence: high that the count is lost; medium-low that it is a bug rather than accepted imprecision.

### F5. `LongAdder.add()` is lost when its CAS reads the default 0 of a freshly attached cell — JMM-SPEC-ONLY
- Test: `tests/Striped64CellPublicationTests.kt`, class `LongAdderSeededCellTest`;
  logs `out/logs/com.netflix.hystrix.util.LongAdderSeededCellTest.{jmm,sc}.log`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | seedCell(1, 0): void | |
  | add(4, 1): void | add(8, 1): void |
  | sum(): 5 | |

- Explanation. The writer side is that of F1 (`Striped64.java:230-242`, volatile write of 4 at `T0:73`, plain slot store
  `T0:87`). Thread 2 in `LongAdder.add`: plain slot load (`LongAdder.java:83`, `T1:21`, `rf: T0:87`), volatile read of
  `value` = 0 (`:84`, `T1:23`, `rf: T0:72`, the allocation) and `a.cas(0, 8)` (`Striped64.java:114`) whose read part also
  takes the allocation's 0 (`T1:29`, `rf: T0:72`) and whose write is put *before* the constructor's write in the
  coherence order (`Cell#10.value: T0:72 -> T1:30 -> T0:73`). The cell ends at 4 and the 8 is gone.
- Contract: `sum` — "Invocation in the absence of concurrent updates returns an accurate result" (`LongAdder.java:105-106`).
- Model cross-check: `herd/LongAdderCasFromDefault.java.litmus` and the distilled `herd/CellPublishCas.java.litmus`
  (JAM21): **Never**; it becomes Sometimes only without the writer's volatile accesses between the two stores
  (`herd/CellPublishCasNoBusyRead.java.litmus`). By my reading of `jam21.cat`, `[V];po;[V]` and `[acq];po` order the
  constructor's write before the slot store, `po;[rel]` orders the reader's slot load before its CAS, and the
  atomicity of the read-modify-write then excludes the initial value. The checker's order on volatile accesses has no
  edge through a plain store or a plain load, so it accepts the execution.
- Hardware: impossible on x86; the Arm verdict of F1 covers the weaker read-only variant.
- Upstream: not applicable.
- Verified: `jmm` FAIL, `sc` PASS; graph read; JAM21 verdict. Not verified: `classic`; the public-API variant
  (`LongAdderCellPublicationTest`, not run).
- Confidence: high that this is a checker-versus-JAM21 difference and not a library bug.

## Tool gaps and limitations met
- G1 (known, event-structure checker): reading an element of `SomeEnum.values()` throws `NullPointerException` in
  `MemoryLocationKt.getArrayAccessMemoryLocation(MemoryLocation.kt:69)` and ends the run with "Wow! You've caught a bug in
  Lincheck". Here: `HystrixRollingNumber$Bucket.<init>(HystrixRollingNumber.java:383)`, so no bucket roll can be executed
  under `sc` / `jmm` (`RollingNumberCumulativeSumRollTest.{sc,jmm}.log`); GUIDE §5 lists `clone()` as fine.
- G2 (classic checker, new to me): with the default `loopIterationsBeforeThreadSwitch = 10` the classic checker switches
  threads after every 10 iterations of any loop. A bucket roll runs two 21-iteration loops (`HystrixRollingNumber.java:383,390`)
  before the cumulative copy, so the preempted thread of F4 is always resumed first: `classic` PASS in 26 s with default
  options, FAIL in 3.5 s with `.loopIterationsBeforeThreadSwitch(40)`. The mechanism is my reading of
  `BoundedLoopDetector`; the two runs are the evidence.
- G3 (model): the checker accepts a CAS that reads the default value of a volatile field although the initializing
  volatile write is separated from the racy publication by volatile accesses; JAM21 says Never (F5).
- G4 (suspected, avoided, not demonstrated): `Striped64` keeps a per-thread `HashCode` object in a `ThreadLocal` of the
  checker's worker threads; it would outlive the execution that allocated it and, by my reading of
  `MemoryLocation.kt:61` and `EventStructureObjectTracker.reset()`, be unknown to the next one.
  The tests replace it at the start of every operation (`pinThreadHash`).
- G5 (known, avoided): `HystrixRollingNumber.getRollingSum` iterates through `Arrays.asList` (`HystrixRollingNumber.java:633`),
  an allocation inside non-instrumented `java.util.Arrays`; `sc` / `jmm` tests use `getValueOfLatestBucket` instead.
- A PASS log carries no exploration statistics: it is unknown whether the 8 random scenarios of `HystrixRollingNumberTest`
  or the passing custom scenarios were exhausted within their budgets.
- The `sc` graph prints plain accesses as `Volatile` (`RequestVariableShutdownRaceTest.sc.log`); modes were read from `jmm` logs.
- Queue: every call returned within seconds to about a minute and a half; nothing was dropped for lack of machine time.

## Notes
- The `hunt-*` calls, in order: fetch; compile; `hunt-run-class` for `LongMaxUpdaterSeededCellTest`, `LongAdderSeededCellTest`,
  `RequestVariableStaleStateTest`, `RequestVariableShutdownRaceTest`, `HystrixRollingNumberTest`,
  `RollingNumberCumulativeSumRollTest`; compile (two classes added to `HystrixRollingNumberTests.kt`);
  `hunt-run … RollingNumberCumulativeSumRollNoYieldTest classic`; `hunt-run-class` for `LongMaxUpdaterCellPublicationTest`;
  `hunt-run … LongMaxUpdaterSeededCellTest classic`. herd7 runs are not counted.
- Per-thread hash code. `Striped64` picks a cell by a random per-thread int that is "Shared across all instances" and
  re-randomised on collisions (`Striped64.java:137-159`). The tests set its low bit at the start of each operation
  (`pinThreadHash`, package-private access), which selects one of the two slots of the initial table
  (`Striped64.java:281-282`). The table grows only up to `NCPU` cells (`Striped64.java:162,255`); the machine has 2 CPUs,
  and every table in the logs has two cells. The value of `NCPU` itself was not printed.
- `seedCell` calls the package-private `Striped64.retryUpdate(x, hc, true)` once, in the initial part. This is the call
  `update` / `add` make after a failed CAS on `base` (`LongMaxUpdater.java:72-79`, `LongAdder.java:79-85`), and the state it
  leaves — a table with one cell — is the one `LongMaxUpdaterCellPublicationTest` reaches through the public API.
- The constructors of the test classes run every code path once on throw-away objects, so that the library classes are
  loaded and initialized before the checked execution.
- `HystrixRollingNumberTest` keeps the clock constant and creates the only bucket in the constructor because of G1;
  it therefore checks the fast path of `getCurrentBucket` and the counters, not the roll logic.
- `RequestVariableStaleStateTest`: in the printed execution the first `get()` fails through the `NullPointerException`
  path of F3; folding both failures is what makes `sc` pass.
- herd7 verdicts (`bin/hunt-herd repos/hystrix/herd/*.litmus`). JAM21: `CellPublishRead` Sometimes, `CellPublishCas` Never,
  `CellPublishCasNoBusyRead` Sometimes, `LongMaxUpdaterStaleCellValue` Sometimes, `LongAdderCasFromDefault` Never,
  `PlainReadIncoherence` Sometimes. Arm: `CellPublishRead-arm` Never, `CellPublishReadNoBusyRead-arm` Sometimes,
  `LongMaxUpdaterStaleCellValue-arm-casal` Never, `LongMaxUpdaterStaleCellValue-arm-llsc` Never,
  `PlainReadIncoherence-arm` Never.
- There are no separate `Finding…Test.kt` files: each candidate's test is the custom-scenario class named in its entry,
  and its `jmm` (or `classic`) method fails instead of asserting the failure. The test sources were not edited after
  the runs, so the line numbers in the logs match them; the comment of `RollingNumberCumulativeSumRollTest` still says
  that `classic` should give a verdict there — G2 is why it does not.
- No test had to be corrected after a run; both compiles succeeded at the first attempt.
