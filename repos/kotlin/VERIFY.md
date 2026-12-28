# Verification of the kotlin tool gaps (step 4a)

The testing agent reported no `BUG-*` candidate (F1 is JMM-SPEC-ONLY, F2 and F3 are the tool gap below),
so only the three entries of `tool_gaps` were re-checked.
All three are one Lincheck limitation seen through three checkers:
classes under `kotlin.*` are not instrumented, so the synchronisation they perform makes no events.
It is the `GUIDE-RUN3.md` §6 pitfall "`kotlin.*` is not instrumented", which was written from this repository's report.
It is not in the catalogue (L01–L37).

| Tool gap | Verdict | What was re-checked |
|---|---|---|
| G1a. classic hangs in `lazy {}` (`ToolGapLazyMonitorTest`) | genuine; pitfall `kotlin.*` not instrumented; not catalogued | re-ran `classic` (FAIL, hang, same thread dump); read `TransformationProfile.kt:397-405`, `LazyJVM.kt:81-90` |
| G1b. sc "Check failed" at `EventStructure.addObjectAllocationEvent` (`ToolGapLazyPublicationTest`) | genuine; same root cause as G1a/G1c, not a separate defect; not catalogued | re-ran `sc` (FAIL, same errors and result); read `EventStructure.kt:1403-1405`, `TransformationProfile.kt:523-531`, `LazyJVM.kt:114-133` |
| G1c. jmm false failure, a final field read as its default (`ToolGapLazyPublicationTest`) | genuine; same root cause; not catalogued | re-ran `jmm` (FAIL, same graph); read the execution graph and `LazyJVM.kt:116, 126` |

## G1a. Two first accesses of `lazy {}` hang the classic checker

**Verdict: genuine Lincheck limitation, the §6 pitfall "`kotlin.*` is not instrumented". Not in the catalogue.**

- The filter.
  `ModelCheckingDefaultTransformationProfile.shouldTransform` (the classic checker's profile) returns `false` for every
  `kotlin.*` class except `kotlin.concurrent.ThreadsKt`, `kotlin.collections.*`, the array iterators,
  `kotlin.ranges.*`, `kotlin.random.*` and `kotlin.coroutines.*` without `kotlin.coroutines.jvm.internal.*`
  (`lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:397-404`, then
  `return false` at :405).
  The experimental checker's profile has the same block (:523-530, `return false` at :531).
  `FilteredTransformationProfile` asks the base profile first (:241), so include options cannot undo it.
  The agent's citation is right.
- What happens.
  `kotlin.SynchronizedLazyImpl.getValue` enters `synchronized(lock)` (`LazyJVM.kt:81`) and calls the initializer inside
  it (:86).
  The monitor is a real JVM monitor in uninstrumented code, so the classic checker does not know it is held.
  The initializer is the test's lambda, which is instrumented, so the checker parks its thread at a switch point while
  it holds the monitor; the other thread then blocks on the real monitor at :81, where the checker cannot switch.
  Nothing can run, and the invocation times out.
- Re-run (`out/verify-logs/ToolGapLazyMonitorTest.classic.log`): "The execution has hung", `syncValue(): <hung> ‖
  syncValue(): <hung>`; thread 0 at `SynchronizedLazyImpl.getValue(LazyJVM.kt:81)`, thread 1 parked in
  `Injections.beforeReadField` inside the lambda called from `LazyJVM.kt:86`. Same as the agent's log.
- Not a wrong test: the class is a textbook double-checked lock, and the agent's verbatim copy under `hunt.relocated`
  passes the same scenarios (`RelocatedLazyTest`).
- The `sc`/`jmm` passes of this test are vacuous (1 invocation, "exploration exhausted"): the second thread never
  reaches an instrumented access, the §6 "`exhausted=true` with a tiny number of executions" shape.

## G1b. `lazy(PUBLICATION)` makes the sc checker report "Check failed", then a false result

**Verdict: genuine, same root cause as G1a. Not a separate defect, and not in the catalogue.**

- What the checker sees.
  `kotlin.SafePublicationLazyImpl` is not instrumented either (`TransformationProfile.kt:523-531`).
  The checker sees the `Token` allocated and its final field written inside the instrumented initializer
  (`LazyJVM.kt:125`), but not the CAS that publishes it (:126) nor the volatile read of `_value` that hands it to the
  other thread (:116).
  So, for the checker, thread 1 can read `Token#5.name` at any point after the allocation.
- What goes wrong under `sc`.
  The exploration accepts an execution in which thread 1 reads `name` from the allocation (`read=null`, `rf: T0:10`),
  which is sequentially consistent only if thread 1 runs before thread 0's constructor write `T0:11`.
  That execution is impossible: thread 1 can get the `Token` only after thread 0's CAS, which comes after `T0:11`.
  When Lincheck replays it to collect the trace, thread 1 really runs earlier, finds `_value` still uninitialised,
  calls the initializer itself, and allocates a second `Token` where the replay expects the read.
  The replay check fails: `check(event.label is ObjectAllocationLabel)` in the replay branch of
  `EventStructure.addObjectAllocationEvent` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructure.kt:1403-1405`;
  the agent's line 1405 is right).
  "Expected to replay event … Read^rsp(Token@8::name, 0) but got ActorLabel(End)" and "Non-determinism found" follow.
- What the user gets.
  "Wow! You've caught a bug in Lincheck", and still "Invalid execution results" with `pubValue(): P ‖ pubValue(): null`
  and "The execution trace is unavailable".
  The result printed is the one of the impossible execution: the fallback of L29's fix (the experimental change) reports a failure whose
  trace replay diverged, assuming the failure itself is real.
  Here it is not. A report "without execution trace" after "Non-determinism found" is not evidence.
- Separate defect? No.
  The internal error is the replay noticing that the execution the model accepted cannot happen; the cause is the
  missing events of G1a/G1c, and instrumenting (or modelling) the `kotlin.*` synchronisation removes it.
  It is worse for the user than G1c (it looks both like a Lincheck crash and like a library bug), but it needs no fix
  of its own.
  Nearest catalogue entries: L15 (objects created in uninstrumented code change identity on replay) and L29 (trace
  replay errors).
  Neither covers synchronisation inside an excluded package; here every object is allocated in instrumented code.
- Re-run (`out/verify-logs/ToolGapLazyPublicationTest.sc.log`): `[ERROR] Check failed.` at `EventStructure.kt:1405`
  under `Token.<init>` ← `SafePublicationLazyImpl.getValue(LazyJVM.kt:125)`, the two replay errors, the false result,
  graph with `T1:6 … Token#5.name final read=null`, `rf: T0:10`. Same as the agent's log. `classic` passes (agent's log,
  6 invocations, exhausted).

## G1c. `lazy(PUBLICATION)` makes the jmm checker read a frozen final field as its default

**Verdict: genuine, same root cause as G1a. Not a separate defect, and not in the catalogue.**

- Graph (`out/verify-logs/ToolGapLazyPublicationTest.jmm.log`): `T0:11 Write … Token#5.name final write="P"`,
  `T0:12 Freeze Token#5.name`, then in thread 1 `T1:6 Read^rsp Plain Token#5.name final read=null`, `rf: T0:10` (the
  allocation), with `hb: T-1:0, T0:6` only.
- Why the model allows it: thread 1 gets the reference through the uninstrumented volatile read of `_value`
  (`LazyJVM.kt:116`), which synchronises with the uninstrumented CAS (:126).
  Neither is an event, so there is no happens-before edge and no reads-from chain from the freeze to the read of the
  reference, and the final-field rule does not apply.
  In the real program the volatile read gives happens-before, and the read must return "P".
- It is the same missing-event problem as G1b, shown by the relaxed model instead of by a replay.
  The `jmm` result of any library that publishes through `lazy(PUBLICATION)` is not evidence.

## Notes for the lead

- Suggested catalogue entry (one, with three symptoms): "Synchronisation inside the uninstrumented `kotlin.*` classes
  (the stdlib's `lazy {}` monitor, `lazy(PUBLICATION)`'s CAS and volatile read) is invisible: `classic` hangs, `sc`
  replays an impossible execution ('Check failed' at `EventStructure.kt:1405`) and reports its result, `jmm` reads a
  frozen final field as its default." Seen in: kotlin (run 3).
- Suggested §6 addition: a failure reported "without execution trace" after "Non-determinism found" may be an execution
  the program cannot produce (the experimental change fallback prints its results anyway).
- The agent's workaround (a verbatim copy of the class under another package, checked against the class file) is sound
  and is what §6 recommends.

## Runs

3 of the 4 `hunt-*` calls, logs in `out/verify-logs/`:

| Call | Result |
|---|---|
| `hunt-run repos/kotlin ToolGapLazyMonitorTest classic 120` | FAIL, "The execution has hung" (41 s) |
| `hunt-run repos/kotlin ToolGapLazyPublicationTest sc 120` | FAIL, "Check failed" at `EventStructure.kt:1405`, then `pubValue(): P ‖ pubValue(): null` without trace (9 s) |
| `hunt-run repos/kotlin ToolGapLazyPublicationTest jmm 120` | FAIL, `pubValue(): P ‖ pubValue(): null`, `read=null` of a frozen final field (12 s) |
