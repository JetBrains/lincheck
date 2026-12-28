# Verification — Netflix/spectator (com.netflix.spectator:spectator-api:1.10.12, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `StepLong.poll(now)` / `StepDouble.poll(now)` return the step before the last completed one during another thread's roll-over (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Roll-over protocol in `StepLong.java:65-86`, `StepDouble.java:65-87`, `poll`, `timestamp()`; "late" vs "wrong" against the Javadoc, the paired `timestamp()` and the comment at lines 76-77; `AtlasCounter`/`AtlasRegistry` on `main` for the impact; classic re-run of the two-poll test FAIL; new classic test with an update as the roller (`StepDouble`) FAIL; upstream `main` identical |
| F2 `SwapMeter.get()` stores `currentVersion` before `underlying`: a held `CompositeRegistry` counter stays bound to the old registries (BUG-SC) | **REAL-BUG** (BUG-SC, high) | `SwapMeter.java:119-130`, `CompositeRegistry.java:89-124, 209-228`, `CompositeMeter.isRemoved`, members' staleness; classic re-runs of the add and remove variants FAIL; new classic test: the wrong binding survives two more updates and is repaired only by the next `add`; Javadoc and upstream PRs #1281/#1285; the L16 `setup()` workaround and the sc replay divergence |
| (BY-DESIGN) an update at a boundary counted in the step being closed (`StepLongTest`, classic of the `*PollStale*` tests) | **BY-DESIGN** (kept out of F1) | Source: the update reads the new boundary after the poller's CAS and lands before its `getAndSet` (line 80); nothing lost or counted twice, the update moves by one step, which clock sampling cannot avoid anyway |
| (TOOL-GAP) registries built in the test constructor: sc/jmm internal error | **LINCHECK-FALSE-POSITIVE** (tool, L16) — not a candidate | `out/logs/v1-constructor-setup/*.jmm.log`: `Wow! You've caught a bug in Lincheck`, `Expected to replay event … Write(SwapCounter@5::currentVersion, 2) but got … 3`, after `Failed to get object field offset for field arg$1` (the `version::get` lambda, `CompositeRegistry.java:62`) |
| (TOOL-GAP) one replay divergence per sc log of the `CompositeRegistry` tests | **does not affect the verdict** (L16 cause, L29 effect) | Both sc logs: three `[ERROR] Expected to replay event …` lines, then results and graph but **no trace**; the results equal classic's; jmm logs clean |
| (TOOL-GAP) `DefaultRegistryGetOrCreateTest` sc/jmm TIMEOUT | NO-FINDING (L26-like cost) | classic PASS for both scenarios; not a suspected bug |

Runs made (7 `hunt-*` calls, logs in `out/verify-logs/`): `hunt-compile` twice (for the two new tests),
`hunt-run … classic` for `FindingStepLongPollPollTest`, `FindingStepDoubleUpdateRollPollTest` (new),
`com.netflix.spectator.api.FindingCompositeRegistryAddTest`, `com.netflix.spectator.api.CompositeRegistrySwapTest`,
`com.netflix.spectator.api.FindingCompositeRegistryStaleBindingTest` (new) — all FAIL as expected. No herd, no jcstress:
both findings are plain interleavings.

## F1. `StepLong.poll(now)` and `StepDouble.poll(now)` return the value of the step before the last completed one while another thread rolls the step over

**Source** (`sources/com/netflix/spectator/impl/StepLong.java`). Fields `previous`, `current`, `nextStepBoundary`
are volatile (lines 37, 38, 45). Every operation calls `rollCount(now)` (lines 65-69): `if (now >= nextStepBoundary)
rollCountSlow(now)`. `rollCountSlow` (lines 71-86) computes `boundary` (line 74), reads `lastBoundary` (line 75), and
only if `lastBoundary < boundary` **and** its CAS `nextStepBoundary: lastBoundary → boundary` succeeds (lines 78-79)
it takes `current` with `getAndSet(init)` (line 80) and **then** stores `previous` (line 84). `poll(now)` is
`rollCount(now); return previous;` (lines 165-168). So the roll-over is three writes in the order CAS → reset →
`previous`; a thread that reads `nextStepBoundary` after the CAS (line 66) skips the roll and reads `previous`
(line 167) before line 84: the value of the step before. `StepDouble.java` is the same: lines 65-87 (CAS line 79,
`getAndSet` lines 80-81, `previous` line 85), `poll` lines 193-196. The agent's explanation is correct.

**Wrong, not merely late.** The lead's question was whether this is "the previous step's legitimate value while the
roll-over is in progress", which the Javadoc might allow. It is not, for three reasons:
- `poll` takes `now`, and the interval is defined by it. At `now = 10` with step 10, `[0, 10)` is completed;
  sequentially every `poll(10)` returns its value (the poller rolls the step itself). No linearization explains 0:
  placed before the other thread's roll-over, the poll would have rolled and returned 1. The returned 0 is the
  value of `[-10, 0)`.
- The meter's own `timestamp()` ("Get the timestamp for the end of the last completed interval", `StepLong.java:182`,
  `StepValue.java:29`) returns `nextStepBoundary - step` (lines 183-186), which is already 10 after the CAS. So during
  the window the pair (`poll`, `timestamp()`) names `[0, 10)` and carries `[-10, 0)`'s value: a step value reported
  for the wrong interval. The caller has no way to see that a roll-over is in progress.
- The code states the invariant it is meant to keep (`StepLong.java:76-77`): without the boundary check "the second
  would reset `current` and publish zero for an interval that had data". In `FindingStepLongPollPollTest` the poll
  returns exactly that: 0 for the interval `[0, 10)` that had one event.

**Impact (by reading upstream `main`, not tested).** `AtlasCounter` holds a `StepDouble` (`AtlasCounter.java:37`);
`add` calls `value.addAndGet(clock.wallTime(), amount)` on application threads (lines 50-51); `measure(now, …)` calls
`value.pollAsRate(now)` and then `consumer.accept(stat, value.timestamp(), rate)` (lines 44-45).
`AtlasRegistry.pollMeters(t)` measures every meter once per `t` (`if (t > lastPollTimestamp)`, lines 331 and 347), with
`t = lastCompletedTimestamp(...)`, the step boundary (lines 247-250, 273-275, 300, 433). So the publisher's `poll(t)` races
with the first application update after `t`; in the window it publishes the previous step's rate a second time,
under timestamp `t`, and the step `[t - step, t)` is never published (the next poll gets the following step). The
agent's reading is right. Severity is set from the reproducer (a wrong `poll` result), not from this.

**Contract.** `StepLong.java:164` and `StepDouble.java:192`: "Get the value for the last completed interval."; class
Javadoc lines 24-26: "the other is the value from the previous interval and is only available for polling". The
classes are "an internal implementation detail only intended for use within spectator" (line 28): an API-stability
note, not a threading restriction; the volatile fields, the CAS and the comment at lines 76-77 show they are meant
for concurrent updates and polls, and `AtlasCounter` uses them so. Nothing documents a stale value during roll-over.

**Evidence.** Classic (real interleavings), re-run:
- `out/verify-logs/FindingStepLongPollPollTest.classic.log`: `inc(0): 1`, then `poll(10): 0 | poll(10): 1`; the
  trace switches right after `nextStepBoundary.compareAndSet(10, 20): true` (line 79); the other poll reads
  `nextStepBoundary ➜ 20` (line 66) and `previous ➜ 0` (line 167).
- `out/verify-logs/FindingStepDoubleUpdateRollPollTest.classic.log` (new test, `StepDouble`, the Atlas shape: an update
  is the roller): `add1(0): 1.0`, then `add0(10): void | poll(10): 0.0`; switch after the CAS at `StepDouble.java:79`
  inside `addAndGet(10, 0.0)`, the poll reads `nextStepBoundary ➜ 20` (line 66) and `previous ➜ 0.0` (line 195).
  The update adds 0.0 and returns nothing, so the BY-DESIGN interleaving (update counted in the closing step) cannot
  change any result; the only invalid outcome left is F1's. (The agent's `FindingStep*PollStaleTest` classic runs
  fail on that BY-DESIGN shape first, so they are not F1 evidence under classic; their sc/jmm logs show F1's shape.)
- Agent's sc and jmm logs of `FindingStepLongPollPollTest` and `FindingStepDoublePollStaleTest`: same outcome.
No checker artefact: no racing reads inside JDK classes, the objects are created by the test instance (the normal
initial state), no static state, no relaxed-memory reasoning involved.

**Upstream.** Not found. Issue/PR search (`StepLong`, `StepDouble`, `rollCount`) finds #1280 (introduced the
boundary field; its `StepRollCountConcurrencyTest` covers two rollers only), #1277, #1158, nothing on polls during a
roll-over. The default branch head is `405c7389` (2026-12-03), the commit the tested jar is built from
(`Full-Change` in its manifest); `StepLong.java`, `StepDouble.java` on `main` are identical to `sources/`.

**Severity: high.** `poll`, the core read of the step value, returns the wrong interval's value (shown by the
reproducer). Not critical: one step per occurrence, no permanent state damage; the Atlas consequence (one step
published twice, the next never) is by reading only.

**Explanation and story.** `explanations/F1.md` corrected: the brief now names the two classic reproducers; added the
`timestamp()` mismatch (lines 183-186), the zero for an interval with data, the per-step polling of `AtlasRegistry`;
`StepDouble` range corrected to lines 65-87; last paragraph points at `FindingStepDoubleUpdateRollPollTest`.
`stories/F1.json` checked against the classic log: 0 problems.

## F2. A counter from `CompositeRegistry` stays bound to the old set of registries when two threads update it while a registry is added or removed

**Source.** `SwapMeter.get()` (`sources/com/netflix/spectator/impl/SwapMeter.java:119-130`): reads `underlying`
(line 120) and the version through `versionSupplier` (line 123); if `isStale(meter) || currentVersion < version`
(line 124) it writes `currentVersion = version` (line 125, volatile), runs `lookup()` (line 126) and writes
`underlying = meter` (line 127, volatile). No lock, no CAS. `CompositeRegistry.add/remove` store the new array and
then `version.incrementAndGet()` under a lock (lines 98-99, 118-119); `SwapCounter.lookup()` is `registry.counter(id)`
(`SwapCounter.java:33`), i.e. `new SwapCounter(this, versionSupplier, id, newCounter(id))` (`CompositeRegistry.java:228`),
which `SwapMeter.unwrap` (lines 147-153) reduces to the `CompositeCounter` built from one read of the registries
(`CompositeRegistry.java:209-224`). Race: T1 passes line 124 with version 2, writes `currentVersion = 2`, reads registries {r1, r2}; T2 runs
`add(r3)` (version 3) and `inc`, whose `get()` still sees the old `underlying`, writes `currentVersion = 3` and
`underlying = Composite(r1, r2, r3)`; T1 then writes `underlying = Composite(r1, r2)`. Now `currentVersion == version
== 3`, and `isStale(Composite(r1, r2))` is false: `CompositeMeter.isRemoved` (`CompositeMeter.java:78-90`) is true only
when every member is removed, and the members are r1's/r2's `SwapCounter`s (`AbstractRegistry.java:254`) over
`DefaultCounter`s, which never expire (`DefaultCounter.java:40-42`). So line 124 never fires again until the version
changes. The `remove(r2)` variant is symmetric (T1's stale meter still contains r2). The agent's explanation is correct.

**Permanent until the next version change.** The new test `FindingCompositeRegistryStaleBindingTest` (classic FAIL,
`out/verify-logs/com.netflix.spectator.api.FindingCompositeRegistryStaleBindingTest.classic.log`) runs, after the
same race, `incDelta(): r1+1 r2+1 r3+0 r4+0` twice, then `addR4()`, then `incDelta(): r1+1 r2+1 r3+1 r4+1`: the next
calls do not repair the binding; the next `add` does. With registries added once at start-up (the
`Spectator.globalRegistry()` pattern), that is for the life of the counter reference.

**Contract.** `CompositeRegistry.java:39-40`: "Maps calls to zero or more sub-registries. … Otherwise activity will be
sent to all registries that are part of the composite."; `CompositeRegistry.java:127-128` (`removeAll`, same version
mechanism): "Meter references handed out earlier will notice the change and resolve again"; `SwapMeter.java:110-111`.
Upstream states the outcome is a bug: PR #1281 chose the sampling order in `get()` so that the wrapper does not "stay
bound to a meter that is no longer registered, silently dropping every later update"; PR #1285 fixed `removeAll`
because held meters "kept writing to the sub-registries that had been removed". The usage is the documented one:
`Spectator.java:37-80` (meters in fields, registries added to the global composite by the application).

**Evidence.** Classic re-runs FAIL with the agent's results: `out/verify-logs/com.netflix.spectator.api.
FindingCompositeRegistryAddTest.classic.log` (`incDelta(): r1+1 r2+1 r3+0`; trace: `versionSupplier.getAsLong(): 2`,
`currentVersion = 2`, `registries.get()`, switch, T2 `addR3()` and `inc()`, then `underlying = CompositeCounter#2`),
`out/verify-logs/com.netflix.spectator.api.CompositeRegistrySwapTest.classic.log` (`removeR2()` variant:
`incDelta(): r1+1 r2+1 r3+0`, `r2+0` expected; same trace shape), and the stale-binding test above. The agent's v1
classic log also shows the transient sibling (an update between lines 125 and 127 of another thread skips its lookup:
`counts(): r1=3 r2=2 r3=2`), checked in `out/logs/v1-constructor-setup/…classic.log`.

**Checker artefacts — none affect the verdict.**
- *L16*: with the registries built in the test constructor (v1), sc and jmm ended in `Wow! You've caught a bug in
  Lincheck` / `Expected to replay event with label [0, 19] Write(SwapCounter@5::currentVersion, 2) but got … 3`, after
  `[WARN] Failed to get object field offset for field arg$1`: the capturing lambda `version::get`
  (`CompositeRegistry.java:62`) of a hidden class, the L16 root cause. Building everything in a `setup()` operation of
  the initial part is sound: the initial part runs before, and happens-before, the parallel part, exactly like the
  constructor; the classic results do not depend on it (v1 classic failed too, on the sibling interleaving).
- *L16 → L29*: even with the lambda created inside the run, its captured `AtomicLong` is read in the uninstrumented
  hidden class (the `arg$1` warning remains), so the version read comes from real memory. In both sc logs this shows
  as one replay divergence, `[ERROR] Expected to replay event with label [0, 681] Write(SwapCounter@117::currentVersion,
  2) but got Write(SwapCounter@117::currentVersion, 3)` (in `SwapMeter.<init>`, line 51), plus two follow-up errors,
  printed just before the report; the report then has the results and the execution graph but no trace, which is
  the trace-collecting replay diverging (L29). The results of that replay equalled the recorded ones (otherwise
  `Non-determinism found` would be printed), and they equal classic's. The jmm logs have no such error and carry a
  trace. The verdict rests on the classic runs, where every read comes from real memory.
- No JDK-internal racing reads decide the outcome (the classic switch inside `ConcurrentHashMap.putVal` is only where
  T1 is paused), no static state (each invocation builds its own registries), hash code 1 not involved
  (`DefaultId` hashes; r1/r2 counts are consistent).

**Upstream.** Not found: issue/PR search for `SwapMeter`, `SwapCounter`, `CompositeRegistry` finds the 2026 rework
(#1277, #1281, #1285, #1286, #1290, #1292-#1294) and older PRs; none covers two threads resolving at once. `main` =
tested commit `405c7389`; `SwapMeter.java`, `CompositeRegistry.java`, `CompositeMeter.java` identical to `sources/`.

**Severity: high.** Updates are lost for the added registry (or misdirected to the removed one) — every later update
through the held counter until the composite changes again, as the stale-binding test shows. Lost metric updates
fit "an update is lost"; nothing in the registries themselves is corrupted.

**Explanation and story.** `explanations/F2.md` checked against the source and the classic log; added the upstream
quote (#1281) and the stale-binding result. `stories/F2.json` checked: 0 problems.
