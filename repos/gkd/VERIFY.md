# gkd-kit/gkd — verification of the tool gaps (step 4a)

No `BUG-*` candidate, so only the agent's three `tool_gaps` entries were re-checked.
Lincheck build: `lincheck-libs/LINCHECK_COMMIT` the third-run Lincheck build; sources read in `./lincheck-src`.
The line numbers below match the build's stack traces, for example `EventStructure.kt:1058` in the log.

| Tool gap | Verdict | What was re-checked |
|---|---|---|
| G1. A timed `Object.wait` returns at once without releasing the monitor (and a timed `Thread.join` does not wait) | Genuine, **new**. It is the §6 pitfall "Timed `Object.wait`", recorded there from this report and verified now. Not in L01–L37, and not L34 (timed park) | Cited lines read in `MonitorTransformers.kt`, `Injections.java`, `ManagedStrategy.kt`, `ThreadTransformers.kt`, `EventStructureStrategy.kt`. New `tests/ToolGapTimedWaitMonitorTest.kt` re-runs the agent's reproducer under all three checkers, adds a program that observes the monitor not being released, and measures the timed join |
| G2. `sc`/`jmm` "Concurrent test has hung" with no trace on `FileLogWriterDrainTest` | Genuine limitation, **L26**, most likely. The "hang" is the invocation timeout (`TimeoutFailure`) of the **first** execution, still unfinished after 25 s of execution time and 3,939 events. Not L33, not G1, and not caused by the self-wakeup. The report without a trace is a separate report defect (below) | New `tests/ToolGapDrainTimeoutTest.kt` explores the agent's "slots" program with the agent's settings and prints, for each execution, the elapsed time, the statistics and the thread dump of a timeout (`sc`, clean run) |
| G3. `java.nio.file` calls are faked and throw | Confirmed: a deliberate limitation (`DeterministicFileMethodDescriptor.kt:49-53`). It is the same mechanism as the §6 `Principal` pitfall (vhr) | Agent's log `out/logs/first-run/FileLogWriterDrainTest.classic.nio-crash.log` and the descriptor's source read; not re-run |

## G1. A timed `Object.wait` keeps the monitor; a timed `Thread.join` does not wait for the thread

**Source (confirmed).**
- `MonitorTransformers.kt:264-289` (`wait(J)V`) and `:291-316` (`wait(JI)V`): the transformer drops the timeout
  (`pop2()` at 270, `pop()`/`pop2()` at 297-298). It then calls `Injections.waitWithTimeout` (285, 313), which calls
  `tracker.wait(descriptor, monitor, true)` (`Injections.java:670-673`).
- `ManagedStrategy.wait` (`ManagedStrategy.kt:1221-1237`) starts with `if (withTimeout) return // timeouts occur
  instantly` (line 1226). That return comes before `monitorTracker.waitOnMonitor` (line 1232), the only place where
  the waiter gives up the modelled monitor.
- `beforeWait` (line 1187) has already added a switch point, so the thread can be switched out at that point, but it
  still holds the lock.
- `EventStructureStrategy` does not override `wait`, so the classic and the experimental checkers share this path.

In a JVM, `wait(t)` always releases the monitor and must take it back before it returns, even when the timeout
expires at once (JLS §17.2.1). So "returns at once" would be a legitimate model of an expired timeout; keeping the
lock is not.

**Re-check** (`tests/ToolGapTimedWaitMonitorTest.kt`, log
`out/verify-logs/ToolGapDrainTimeoutTest.timedWaitThenJmm.log`, first part).
The real-thread runs are in the class initialiser's `HUNT_JVM` line.

| Program | Real threads | `classic` | `sc` | `jmm` |
|---|---|---|---|---|
| agent's `timedWaitHandoff(true)`: `while (!ready) lock.wait(1000)` ‖ set + `notifyAll` | 100/100 return 1 | **livelock** ("Concurrent test has hung", waiter loops 5001 times while main is blocked at `MONITORENTER`) | **livelock** | **livelock** |
| control: the same with `wait()` | 100/100 | PASS, 200 invocations | exhausted, 2 completed | exhausted, 2 completed |
| `waitOnce(true)`: W `b = x; lock.wait(50); a = x` in the monitor ‖ M `x = 1; notifyAll` in the monitor; looking for `0,1` (M ran while W waited) | `0,1` in 81 of 100 | **never**: 200 invocations PASS | **never**: exhausted, `{0,0; 1,1}` | **never**: exhausted, `{0,0; 1,1}` |
| control: W `while (x == 0) lock.wait()` | `0,1` in 82 of 100 | found (`check` fails) | `{0,1; 1,1}` | `{0,1; 1,1}` |
| `timedJoin`: start a trivial thread, `join(500)`, return `isAlive` | `false` in 20/20 | **`true`** (the trace shows the joined thread only at `run()`) | internal error `IllegalStateException: Check failed` thrown into the tested code; 1 execution `false`, 1 exception | not run |

So the gap has two faces:
- A guarded `while (!c) m.wait(t)` loop is a false livelock under every checker, which is the agent's finding.
- Every interleaving in which another thread enters the monitor during a timed wait is missed: a false negative,
  shown by `waitOnce`.
gkd's `FileLogWriter.flush()` (`TimeUnit.NANOSECONDS.timedWait(lock, remaining)`, `FileLogWriter.kt:160`) has the
first shape, and `System.nanoTime` is constant inside operations, so its deadline never expires either.

**Timed join (the agent's code reading, now run).**
- `ThreadTransformers.kt:126-185` puts `Injections.onThreadJoin(thread, withTimeout)` (line 162) before the original
  call and keeps the original `join(millis)` (line 185). Line 194 says
  `// TODO: add support for thread joins with time limit`.
- `ManagedStrategy.onThreadJoin` returns at once when timed (line 755), and the native `join(500)` then blocks the JVM
  thread while the joined thread waits for its turn. Under `classic`, `isAlive` is `true` after `join(500)`, and each
  call costs the full timeout in real time.
- Under `sc`, `EventStructureStrategy.onThreadJoin` (`:595-599`) adds a join event right after the early return, for
  a thread that has not finished. `addThreadJoinEvent` (`EventStructure.kt:1390-1400`, "TODO: handle case when
  ThreadJoin is not ready yet") then fails at `check(syncLab.isResponse)` (`EventStructure.kt:1058`). The exception
  surfaces in the tested code.
- So `FileLogWriter.close()` (`worker.join(5000)` then `if (worker.isAlive) throw IOException(...)`, lines 179-180)
  would throw under `classic` and crash under `sc`/`jmm`. The agent was right to keep it out.

**Catalogue.** Not in `data/lincheck-issues.json`. L34 is the timed `LockSupport.parkNanos`, which waited forever
(listed as fixed in `GUIDE-RUN3.md` §1). This path (`Object.wait(t)`, `Thread.join(t)`) returns at once instead.
The concurrency-limits remark in the agent's notes was not checked.

## G2. The `sc`/`jmm` "hang" is the 30 s invocation timeout of an execution the experimental checker is too slow to finish

**Why there is no trace.** In the lambda form (`Lincheck.runConcurrentTest(settings) { … }`), the report of a
`TimeoutFailure` is its title alone, "= Concurrent test has hung =" (`Reporter.kt:361-376`). The failure has no
trace and no execution graph, and the general-purpose branch never prints its thread dump. A livelock or deadlock
found by the strategy, by contrast, prints "All unfinished threads are in …" with a trace and an execution graph, as in
G1. The agent's two "hangs" are therefore timeouts (`DEFAULT_INVOCATION_TIMEOUT_MS = 30_000`,
`LincheckSettings.kt:947`). On top of that, the dump keeps only Lincheck's own test threads (`Runner.kt:106-108`), so
threads the tested code starts never appear in it.

**Probe** (`tests/ToolGapDrainTimeoutTest.kt`, method `sc`, log `out/verify-logs/ToolGapDrainTimeoutTest.sc.log`).
It uses the agent's program "slots" and the agent's settings (`ignoringJdkIo().model(SC)`), with the invocation
timeout set to 25 s. It runs the event-structure strategy directly, so it can print the statistics and the dump that
the report drops.
- The first invocation timed out after 116 s of wall time. Only 25 s of that counted against the deadline: the
  executor moves the deadline by the time spent transforming classes (the L33 fix, `ActiveThreadPoolExecutor.kt:137-156`),
  and lazy instrumentation of the classes the worker uses for the first time took the rest.
- At the timeout, the execution graph had **3,939 events** and was consistent (`inconsistent = 0`), with no internal
  error and no restart.
- The dump shows the main thread in `LogDirectory.awaitStopped` (`Support.kt:48`), in the modelled untimed `wait`: it
  has appended `<stop>` and waits for the worker. The worker itself is not in the dump (see above).
- The agent's own `sc` run fits the same picture: it failed after 102 s with a 30 s timeout and logged no `StopWorker`,
  so its first execution never finished either. Its `jmm` run logged two worker ends (`StopWorker`) before an invocation timed out.

**Attribution.**
- **Not L33.** The transformation time was excluded from the deadline, as the fix intends; the timeout is 25 s of
  execution time.
- **Not G1.** The program has no timed wait: `drain` waits with `lock.wait()` (`FileLogWriter.kt:196`),
  `awaitStopped` with `signal.wait()`, and `flush`/`close` are not called.
- **Not the self-wakeup as the cause.** A wait answered by its own notify makes the `sc` graph inconsistent, but
  this one was consistent. Under `jmm`, a self-woken spin would be cut by the loop detector and reported as a
  livelock with a trace, not as a timeout. However, the worker does have that shape: `notifyAll` in the `finally` at
  line 243, then `lock.wait()` at line 196 on the next pass. So even a faster `sc` run of this class would lose
  executions to the canal defect (termux's verification shows the effect), and an `sc` pass of it would not be evidence.
- **L26.** This matches canal's G3 (about 4,300 events, no dump, attributed to L26). termux's verified run gives the
  scaling: about 390 events per execution, 175 explorations in well under a minute. A cost per event that grows with
  the graph puts 3,939 events in the tens of seconds. The worker's path cannot block in the JVM: its monitors and
  waits are modelled, and the only code run as ignored sections (date formatting) is used by the worker alone.
- **Not established.** A run long enough to see one `sc` execution of "slots" finish was not made (budget). Since
  the worker is absent from the dump, where it spent the 25 s was not observed directly.

**The `jmm` probe is not evidence** (`out/verify-logs/ToolGapDrainTimeoutTest.timedWaitThenJmm.log`, second part).
It ran in the same JVM after the `sc` timed-join exploration, which had thrown internal errors.
- Its worker thread then died of internal `IllegalStateException: Check failed` errors in
  `EventStructure.inReplayPhase`, raised from `FileLogWriter.drain` (lines 222, 226, 240) and from
  `onThreadFinish`. `drain`'s `catch (error: Exception)` caught the first ones.
- The main thread was then left waiting for a dead worker until the timeout: 3,556 events.
- The agent's clean `jmm` log has no such error (`grep -c "Check failed"` = 0). This run may have been corrupted by
  the earlier errors, so it is not used for G2.

## G3. `java.nio.file` in analysed code throws "File operations are not supported in Lincheck"

Confirmed as a deliberate limitation: `notSupportedInLincheck()`/`throwUnsupportedFileError()`
(`DeterministicFileMethodDescriptor.kt:49-53`) are the fakes that the descriptors return for `java.nio.file`
providers and paths. The agent's log shows the exception from `ManagedStrategy.processDeterministicMethodCall`
(`ManagedStrategy.kt:2105`) at the test's own directory listing. The report wraps it in "Wow! You've caught a bug in
Lincheck", which is misleading for an intended limitation. It is the same descriptor family that makes
`java.security.Principal` methods throw (the §6 vhr pitfall). It does not touch `FileLogWriter`, which uses only
`java.io.File`. Not in the catalogue.

## Other observations for the lead

- **Report defect (new, kind *report*).** In the lambda form, a `TimeoutFailure` prints only "= Concurrent test has
  hung =" and drops its thread dump (`Reporter.kt:361-376`), and the dump is limited to Lincheck's `TestThread`s
  (`Runner.kt:106-108`). This is why every "hang without a trace" of this run (gkd G2, canal G3) told nothing. Related
  to L27, but not described there.
- **Timed `Thread.join` crashes the experimental checker** with `Check failed` (`EventStructure.kt:1058`, via
  `EventStructureStrategy.onThreadJoin:599`): part of G1 above, worth its own line in the catalogue.

## Runs (4 of 4 `hunt-*` calls, no jcstress)

| # | Call | Result |
|---|---|---|
| 1 | `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -Xfriend-paths=<lincheck jar>" hunt-compile repos/gkd <2 new tests>` | compile error: naming `EventStructureStrategy` needs `EventTracker` (`bootstrap.jar`, not on the test classpath) |
| 2 | the same, after the probe was changed to read the statistics reflectively | compiled |
| 3 | `HUNT_LOG_DIR=repos/gkd/out/verify-logs hunt-run repos/gkd ToolGapDrainTimeoutTest sc 150` | PASS (the probe prints, it does not assert), 119 s: `TimeoutFailure` of the first invocation, 3,939 events |
| 4 | `HUNT_LOG_DIR=repos/gkd/out/verify-logs hunt-run repos/gkd ToolGapDrainTimeoutTest timedWaitThenJmm 240` (G1 re-check, then the `jmm` probe, in one JVM to save a call) | PASS (prints only), 143 s: G1 table above; `jmm` probe not evidence (see G2) |
