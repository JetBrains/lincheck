# Verification of the spotube tool gaps (step 4a)

The testing agent reported no candidate, so only the two entries of `tool_gaps` were re-checked.

| Tool gap | Verdict | What was re-checked |
|---|---|---|
| G1. The wall clock read through `java.time` breaks the replay of `sc`/`jmm` | genuine Lincheck defect; not in the catalogue; it is the §6 clock pitfall (written from this report), and wider than `java.time` | new `tests/ToolGapClockSourceTest.kt` under `sc` (six clock sources); the agent's reproducer under `jmm` and `classic`; `DeterministicTimeMethodDescriptor.kt:15-22`, `TransformationProfile.kt:488-497`, `TrackAnalysisRepository.kt:63` |
| L1. 120 s timeout on the `GitHubClient` litmus (Ktor, DataStore, serialization) under `sc`/`jmm` | genuine limitation; L26 | the agent's logs only (no re-run, as asked) |

## G1. A clock read in uninstrumented code makes the experimental checker diverge on replay

**Verdict: genuine Lincheck defect, not in the catalogue (L01–L37). It is the §6 item "The clock … `java.time` …
is not intercepted at all" (spotube), and it is one defect with that item's keycloak and spring-cloud-alibaba
cases: Lincheck makes a clock deterministic only when instrumented code calls `System.currentTimeMillis()` or
`System.nanoTime()` itself.**

- The cited lines are right.
  `getDeterministicTimeMethodDescriptorOrNull` returns a descriptor only for owner `java.lang.System` and the names
  `nanoTime` and `currentTimeMillis`, and answers the constant 1337
  (`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/nativecalls/DeterministicTimeMethodDescriptor.kt:15-22`).
  It is consulted for the method calls of instrumented code (`DeterministicMethodDescriptor.kt`,
  `getDeterministicMethodDescriptorOrNull`).
  Of `java.*`, the experimental checker instruments only `java.lang.Thread`, `java.lang.Throwable` and `java.util.*`
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:488-497`), and `kotlin.time` falls
  under the `kotlin.*` exclusion (:523-531).
  `TrackAnalysisRepository.put` stamps records with `Clock.System.now().toEpochMilliseconds()`
  (`kotlin-src/org/spotube/spotube/core/audioplayer/analysis/TrackAnalysisRepository.kt:63`), as the agent says.
  The JDK sources are not on this machine (`src.zip` is a dangling link), so the agent's `VM.getNanoTimeAdjustment`
  path inside `Instant.now()` was not re-read; the run below makes it unnecessary.
- New test `tests/ToolGapClockSourceTest.kt` (`sc`; log `out/verify-logs/ToolGapClockSourceTest.sc.log`): the agent's
  litmus shape (one thread stores a time into a plain field, another reads it; both outcomes expected), one program
  per clock source, each primed once in the same instrumentation install.

  | Clock source | Where the clock is read | `sc` |
  |---|---|---|
  | `System.currentTimeMillis()` | the test (instrumented) | PASS, exhausted, both outcomes |
  | `System.nanoTime()` | the test | PASS, exhausted, both outcomes |
  | `java.util.Date().time` | `System.currentTimeMillis()` inside `java.util` (instrumented) | PASS, exhausted, both outcomes |
  | `java.time.Clock.systemUTC().millis()` | `System.currentTimeMillis()` inside `java.time` (not instrumented) | FAIL: `Expected to replay event with label [1, 6] Write(Stamp@2::at, 1797099276803) but got Write(Stamp@2::at, 1797099276853)`, "Concurrent test has hung" |
  | `java.time.Instant.now()` | inside `java.time` | FAIL, the same (`…290271` vs `…290334`) |
  | `kotlin.time.Clock.System.now()` | inside `kotlin.time` and `java.time` | FAIL, the same at `[1, 8]` |

  So the rule is not "`java.time` is special": even `System.currentTimeMillis()` escapes when uninstrumented JDK code
  calls it (`Clock.systemUTC().millis()`), while the same call inside instrumented `java.util.Date` is pinned.
  The same rule explains the other two §6 cases: a `SimpleDateFormat` built in an operation reads the clock inside
  `java.text` (spring-cloud-alibaba), and a test constructor runs outside the invocation (keycloak).
- The agent's reproducer under the other checkers:
  `jmmInstant` FAIL with the same replay error (`[1, 6] Write(Stamp@2::at, 1797099766053)` vs `…766227`), one execution
  completed, "Concurrent test has hung" (`out/verify-logs/ToolGapWallClockReplayTest.jmmInstant.log`);
  `classicInstant` PASS, 200 invocations (`…classicInstant.log`).
  `classic` does not compare a replay with the recorded execution, so it is unaffected while it finds nothing.
- Why the run ends as "hung": the replay error is thrown in the writer thread (`onThreadFinish`, "Expected to replay …
  but got ThreadFinish"), the thread dies, and the main thread waits in `join` until the invocation timeout; in the
  operation-style `TrackAnalysisRepositoryTest` the run went on until the 120 s limit (`out/logs/run2-clock-replay/`).
  No result of the library comes out of it.
- Relation to the catalogue: L15 has the same symptom (a value that changes between an execution and its replay), but
  its cause is objects allocated by uninstrumented code; L20 is static state. No entry covers time sources.
  Suggested entry: "Clocks are made deterministic only for `System.currentTimeMillis()`/`nanoTime()` called by
  instrumented code inside the invocation: a clock read in `java.time`, `java.text`, `kotlin.time` or the test
  constructor breaks the experimental checker's replay ('Expected to replay event … Write(…, <time>)')".
  Seen in: spotube, keycloak, spring-cloud-alibaba (run 3).

## L1. The `GitHubClient` litmus times out under `sc`/`jmm`

**Verdict: genuine performance limitation, L26 ("Lock-based code and CAS retry loops are slow under the experimental
strategy", partly fixed). Not a hang, not L33, not a wrong test. Confirmed from the logs without re-running.**

- `out/logs/GitHubClientRateLimitLoadTest.jmm.log`: `HUNT_PRIME firstRequests [JMM]: 1 invocation in 92971 ms,
  failure=null`, then TIMEOUT at 120 s. The one execution finished, with no failure: slow, not stuck.
- `…sc.log`: TIMEOUT at 120 s before the first execution ended.
- `out/logs/run2-mock-client/GitHubClientRateLimitLoadTest.jmm.log`: the first execution has 6261 events
  (`#Events in exec graph (max) = 6261`) and runs past the 30 s invocation timeout ("Concurrent test has hung" after
  74 s, `#Restarted = 0`). Here "hung" is the invocation timeout, not a deadlock.
- `…classic.log`: 104 programs in 98.6 s, about 1 s each, the first one included, so instrumenting the Ktor,
  serialization and DataStore classes (the L33 shape, fixed) cannot account for 93 s; the time goes to the event
  structure of one large execution.
- The agent reports a load average of 12–24 at the time; that cannot be checked now, and it only stretches the times.
- Effect: no `sc`/`jmm` verdict for `GitHubClient`; the agent's classic pass (not exhausted) is the only checker
  evidence, and its herd7 analysis is labelled as not a candidate. Nothing more to reduce.

## Runs

4 of the 4 `hunt-*` calls; logs in `out/verify-logs/`.

| Call | Result |
|---|---|
| `hunt-compile repos/spotube repos/spotube/tests/ToolGapClockSourceTest.kt` | compiled |
| `hunt-run repos/spotube ToolGapClockSourceTest sc 120` | FAIL as expected: the three pinned sources PASS, the three uninstrumented ones diverge (55 s) |
| `hunt-run repos/spotube ToolGapWallClockReplayTest jmmInstant 120` | FAIL, replay divergence, then "Concurrent test has hung" (71 s) |
| `hunt-run repos/spotube ToolGapWallClockReplayTest classicInstant 120` | PASS, 200 invocations (13 s) |
