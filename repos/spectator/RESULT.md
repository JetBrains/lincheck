# Netflix/spectator — com.netflix.spectator:spectator-api:1.10.12

JDK 17. The tested jar is built from commit `405c7389` (its manifest, `Full-Change`), which is also the head of the
default branch on 2026-12-08; `StepLong`, `StepDouble`, `SwapMeter`, `CompositeRegistry`, `CompositeMeter` and
`AbstractRegistry` on `main` are identical to `sources/` (compared with `diff`).

## Scope

`spectator-api` is a metrics library: registries hand out counters, timers, gauges and distribution summaries that
application threads update while a publisher thread reads them. Almost every shared field is volatile or atomic:
`grep` for relaxed accesses finds only `AtomicLongFieldUpdater`s, and `ByteArrays`, a pure byte-array reader. The only
plain shared fields are correct single-read hash caches (`BasicTag.hc`, `ArrayTagSet.cachedHashCode`) and state used
by one thread or under a lock. So this library has interleaving questions, not relaxed-memory ones (GUIDE §3a.4).
Chosen, four structures:

1. `com.netflix.spectator.impl.StepLong` — the per-step value behind the Atlas meters: updates and polls race at the
   step boundary, where the roll-over is a CAS followed by two more writes.
2. `com.netflix.spectator.impl.StepDouble` — its twin (same `rollCountSlow`), the one `AtlasCounter` uses; run only
   with the minimized scenario of F1.
3. `com.netflix.spectator.api.CompositeRegistry` with the `SwapCounter` it hands out
   (`com.netflix.spectator.impl.SwapMeter`) — a held counter must follow `add`/`remove` of registries
   (`Spectator.globalRegistry()` is a `CompositeRegistry`).
4. `com.netflix.spectator.api.AbstractRegistry.getOrCreate` through `DefaultRegistry` — two types created under one
   id at the same time, and creation racing with `reset()` (the lead asked to compare with the first run's F67).

Left out: `AtomicDouble` (volatile + CAS only, reached through `DefaultCounter` in the registry tests);
`DefaultTimer`/`DefaultDistributionSummary` (count and total are updated separately, but `measure()` is a statistic
with no snapshot promise, addendum B4); `PolledMeter`, `GaugePoller`, `Scheduler`, `IntervalCounter` (weak references,
static executors, wall clock); `DirectMappedCache`/`LfuCache` (documented best-effort: "A dropped entry only causes a
later miss"; `LfuCache` samples with `ThreadLocalRandom`); `CardinalityLimiters` and `DistinctCountSketch` (estimates);
`patterns.LongTaskTimer` (a `ConcurrentHashMap` keyed by task id).

## Results

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `StepLongTest` (8 random scenarios) | `com.netflix.spectator.impl.StepLong` | `incrementAndGet(t)`, `poll(t)`, t ∈ {0, 10, 20} | FAIL | FAIL | FAIL | BY-DESIGN (the failure found is an update counted in the neighbouring step, see Notes); F1 found by the finding tests |
| `FindingStepLongPollPollTest` | `com.netflix.spectator.impl.StepLong` | `inc(0)` ‖ `poll(10)`, `poll(10)` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| `FindingStepLongPollStaleTest` | `com.netflix.spectator.impl.StepLong` | `inc(0)` ‖ `inc(10)`, `poll(10)` | FAIL | FAIL | FAIL | BUG-SC (F1; classic shows the BY-DESIGN shape first) |
| `FindingStepDoublePollStaleTest` | `com.netflix.spectator.impl.StepDouble` | `add(0)` ‖ `add(10)`, `poll(10)` | FAIL | FAIL | FAIL | BUG-SC (F1; classic shows the BY-DESIGN shape first) |
| `com.netflix.spectator.api.CompositeRegistrySwapTest` | `com.netflix.spectator.api.CompositeRegistry` + `com.netflix.spectator.impl.SwapMeter` | `inc` ‖ `remove(r2)`, `inc`; then `incDelta` | FAIL | FAIL | FAIL | BUG-SC (F2, removal variant) |
| `com.netflix.spectator.api.FindingCompositeRegistryAddTest` | `com.netflix.spectator.api.CompositeRegistry` + `com.netflix.spectator.impl.SwapMeter` | `inc` ‖ `add(r3)`, `inc`; then `incDelta` | FAIL | FAIL | FAIL | BUG-SC (F2) |
| `com.netflix.spectator.api.DefaultRegistryGetOrCreateTest` | `com.netflix.spectator.api.AbstractRegistry` (`DefaultRegistry`) | `counterInc` ‖ `reset`, `counterInc`; `counterInc` ‖ `summaryRecord`; then `state` | PASS | TIMEOUT | TIMEOUT | NO-FINDING (sc/jmm passed the reset scenario, timed out in the type-conflict one) |

Earlier versions of two classes, logs kept in `out/logs/v1-constructor-setup/` and `out/logs/v1-timeout/`:
`FindingCompositeRegistryAddTest` with the registries built in the test constructor — classic FAIL (another
interleaving of F2, below), sc and jmm ended in a Lincheck internal error (TOOL-GAP, L16);
`DefaultRegistryGetOrCreateTest` with 10 000 invocations per scenario and the type-conflict scenario first — TIMEOUT
under all three checkers.

## Findings

### F1. `StepLong.poll(now)` / `StepDouble.poll(now)` return the value of the step before the last completed one while another thread rolls the step over — BUG-SC

- Tests: `tests/FindingStepLongPollPollTest.kt` (two polls; all three checkers show the stale value),
  `tests/FindingStepLongPollStaleTest.kt` and `tests/FindingStepDoublePollStaleTest.kt` (an update rolls the step,
  a poll overlaps it). Logs: `out/logs/FindingStepLongPollPollTest.{classic,sc,jmm}.log`,
  `out/logs/FindingStepLongPollStaleTest.*.log`, `out/logs/FindingStepDoublePollStaleTest.*.log`.
- Scenario and results (`FindingStepLongPollPollTest.classic.log`; step 10 ms, clock at 0):

  ```
  | inc(0): 1   |             |
  | ------------------------- |
  | poll(10): 0 | poll(10): 1 |
  ```
  `FindingStepLongPollStaleTest.sc.log` and `.jmm.log`: `inc(0): 1` then `inc(10): 1 | poll(10): 0`;
  `FindingStepDoublePollStaleTest.sc.log`/`.jmm.log`: `add(10): 1.0 | poll(10): 0.0`.
  Sequentially every `poll(10)` returns 1 (1.0).
- Explanation: `rollCountSlow` (`StepLong.java:71-86`) moves `nextStepBoundary` with a CAS (line 79, volatile),
  then resets `current` with `getAndSet` (line 80) and stores `previous` (line 84, volatile write). `rollCount`
  (lines 65-69) skips the roll when `now < nextStepBoundary` (line 66), and `poll` returns `previous` (line 167).
  A thread that reads the boundary after another thread's CAS but before its line 84 returns the old `previous`:
  the value of the step before. The classic trace switches right after the CAS; the experimental traces are the
  same interleaving. `StepDouble.java` has the identical sequence (lines 65-86, poll at 193-196).
- Contract: `StepLong.java:164` "Get the value for the last completed interval." (same in `StepDouble.java:192`);
  class Javadoc lines 24-26: one item is "the value from the previous interval and is only available for polling".
  The code states the goal at lines 76-77: the second roller must not "publish zero for an interval that had data".
  The classes are marked internal ("only intended for use within spectator", line 28), but are evidently concurrent:
  upstream `AtlasCounter.add` calls `value.addAndGet(clock.wallTime(), amount)` on application threads and
  `AtlasCounter.measure` calls `value.pollAsRate(now)` on the publisher
  (https://github.com/Netflix/spectator/blob/main/spectator-reg-atlas/src/main/java/com/netflix/spectator/atlas/AtlasCounter.java,
  lines 51 and 44; not tested here, read only). A publisher poll that overlaps the first update after a boundary
  reports the step before a second time; its next poll already gets the following step, so one step is never
  published.
- Hardware: not applicable (no reordering involved; an interleaving with a thread switch after line 79).
- Upstream: not found (GitHub search of issues and PRs for StepLong/StepDouble/rollCount). PR #1280
  (2026-09, "Remove the division from StepLong/StepDouble rollCount") introduced the current code and a concurrency
  test for two rollers only; v1.8.0 has the same window (CAS of `lastInitPos`, then `getAndSet`, then `previous =`).
- Confidence: high that it happens (three checkers, simple trace); medium on impact (the window is a few
  instructions wide at each step boundary per meter).

### F2. A counter from `CompositeRegistry` stays bound to the old set of registries when two threads update it while a registry is added or removed — BUG-SC

- Tests: `tests/FindingCompositeRegistryAddTest.kt` (add), `tests/CompositeRegistrySwapTest.kt` (remove, first
  scenario). Logs: `out/logs/com.netflix.spectator.api.FindingCompositeRegistryAddTest.{classic,sc,jmm}.log`,
  `out/logs/com.netflix.spectator.api.CompositeRegistrySwapTest.{classic,sc,jmm}.log`.
- Scenario and results (`FindingCompositeRegistryAddTest.classic.log`; `setup()` adds r1, takes the counter, adds r2):

  ```
  | setup(): void              |               |
  | ------------------------------------------ |
  | inc(): void                | addR3(): void |
  |                            | inc(): void   |
  | ------------------------------------------ |
  | incDelta(): r1+1 r2+1 r3+0 |               |
  ```
  Expected `r1+1 r2+1 r3+1`: the last increment comes after `add(r3)`. The same result under sc and jmm. Removal
  variant (`CompositeRegistrySwapTest`, all three checkers): `incDelta(): r1+1 r2+1 r3+0` after `removeR2()`, where
  `r2+0` is expected.
- Explanation: `SwapMeter.get()` (`SwapMeter.java:119-130`) checks `currentVersion < version` (line 124), writes
  `currentVersion = version` (line 125, volatile), runs `lookup()` (line 126) and then writes `underlying` (line 127,
  volatile). `CompositeRegistry.add` stores the registries and then increments the version (lines 98-99); the
  lookup reads the registries once (`newCounter`, line 210). Thread 1 stores version 2 and builds its meter from
  r1, r2; meanwhile thread 2 adds r3 (version 3), stores version 3 and the meter over r1, r2, r3; thread 1 then
  stores its meter over r1, r2. Now `currentVersion` = 3 and `underlying` misses r3. Neither check of line 124 fires
  again: the `CompositeCounter`'s members are not removed (`CompositeMeter.java:78-90`), so every later update
  misses r3 until the next `add`/`remove`. Plain interleaving; all accesses are volatile or atomic.
  The first version of the test (logs in `out/logs/v1-constructor-setup/`) showed a transient sibling under classic:
  an update that runs while another thread is between lines 125 and 127 sees the new version and the old meter and
  skips its lookup, so that one update misses r2 (`counts(): r1=3 r2=2 r3=2`).
- Contract: `CompositeRegistry.java:39-40` "Maps calls to zero or more sub-registries. ... Otherwise activity will be
  sent to all registries that are part of the composite."; `CompositeRegistry.java:127-128` (`removeAll`) "Meter
  references handed out earlier will notice the change and resolve again"; `SwapMeter.java:110-111` `get()` "Return
  the underlying instance of the meter, resolving a new one if the registry no longer holds the one this is
  wrapping." The usage that meets it is the one `Spectator.globalRegistry()` documents (`Spectator.java:37-80`):
  meters kept in fields of classes, registries added to the global composite by the application.
- Hardware: not applicable (interleaving).
- Upstream: not found (searched issues/PRs for SwapMeter, CompositeRegistry race). PRs #1281 and #1290 (2026) reworked
  `get()`; #1281 argues about the order of sampling the version and resolving for one thread, not for two threads
  resolving at once. v1.8.0 has the same two writes (`currentVersion = …; underlying = unwrap(lookup());`).
- Confidence: high that it happens (three checkers, classic trace on real memory); medium on how often (needs a
  version change while two threads resolve the same counter, e.g. registries added one after the other while the
  application already updates global counters).

## Tool gaps and limitations met

- **Lambdas created in the test constructor (L16).** `CompositeRegistry` (`versionSupplier = version::get`, line 62)
  and `AbstractRegistry` (`counterFactory = this::newCounter`, …) create lambdas in their constructors. Built in the
  test constructor, sc and jmm ended in an internal error, `Expected to replay event with label [0, 19]
  Write(SwapCounter@5::currentVersion, 2) but got Write(SwapCounter@5::currentVersion, 3)`, after
  `[WARN] Failed to get object field offset for field arg$1`
  (`out/logs/v1-constructor-setup/com.netflix.spectator.api.FindingCompositeRegistryAddTest.sc.log`). The tests now
  build everything in a `setup()` operation of the initial part.
- **Reads inside a lambda are not tracked.** Even with the lambda created inside the run, the `AtomicLong.get()` that
  `version::get` performs runs in a hidden class the checker does not instrument. The sc logs of the two
  `CompositeRegistry` tests each contain one replay divergence, `[ERROR] Expected to replay event with label [0, 681]
  Write(SwapCounter@117::currentVersion, 2) but got Write(SwapCounter@117::currentVersion, 3)`, and two follow-up
  `[ERROR]` lines; the runs go on and report the same invalid result as classic, so the verdict is not affected
  (the jmm logs have no such line).
- **Timeout** (L26-like cost): the type-conflict scenario of `DefaultRegistryGetOrCreateTest` (losing type builds its
  warning with `String.format`, creates an exception, `ConcurrentHashMap`) did not finish under sc/jmm within 120 s
  at 1000 invocations; classic needed 54 s for both scenarios at 1000 invocations and timed out at 10 000.
- `loopBound` was raised to 1000 in `DefaultRegistryGetOrCreateTest` ahead of time (L32, `String.format` parses a
  50-character format string); no hang report was seen.

## Notes

- Shapes of the step roll-over that are not counted as a bug (BY-DESIGN): an update that races with the roll-over is
  counted in the step that is being closed. `StepLongTest` (all three checkers) found `inc(2): 2 | inc(1): 1`
  (times 20 and 10): the thread at time 20 loses the CAS of line 79 to a roll-over to boundary 20 and, without
  retrying, increments the step [10, 20). `FindingStepLongPollStaleTest.classic.log` (and the StepDouble twin)
  found `inc(10): 2 | poll(10): 2`: the poller's roll-over takes the update of time 10 into the step [0, 10)
  (line 80 runs after the update). Nothing is lost or counted twice; only the step that gets an update made right at a boundary moves, and
  `now` is sampled before the update anyway. No documentation promises more.
- By reading only, not tested: a `poll(now)` whose CAS at line 79 fails (another thread rolled to an earlier boundary
  between its lines 75 and 79) also returns `previous` without rolling, i.e. an older step's value — the same effect
  as F1 through another path.
- `AbstractRegistry.getOrCreate` has no re-read after a lost `putIfAbsent` (lines 336-340), so the F67 shape of
  Dropwizard's `getOrAdd` is absent; classic passes both scenarios.
- No first-run structure is copied here (no JCTools/Agrona/CLHM code).
- Calls: 13 `hunt-*` calls (1 fetch, 3 compiles, 9 `hunt-run-class`), no herd (no jmm-only candidate), no jcstress.
- Test helpers: `tests/SpectatorHuntSupport.kt` (a `RegistryConfig` with all keys unset, and a warm-up that runs the
  class initialisers once before Lincheck starts, called from each test class's companion object).
