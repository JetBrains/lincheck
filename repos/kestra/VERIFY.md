# kestra-io/kestra — verification

Verifier's re-check of the testing agent's candidates (`RESULT.md`, `findings.json`).
Setup kept as the agent built it: the pinned `develop` commit `a7e1237dce6388208ba10146fd3d91dfa4c29a68`
compiled against `io.kestra:core:1.3.50` and `io.kestra:model:1.3.50`, every run on JDK 21
(`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. A job killed while it starts reports FAILED instead of KILLED (BUG-SC) | REAL-BUG (BUG-SC, high) | The three hand-delomboked files diffed against the pinned upstream files; the 1.3.50 core classes on the path diffed against `develop`; `kill`/`call` read line by line; `classic` and `sc` re-run (both FAIL, same trace); the reachability through `AbstractWorkerJobProcessor` and `ExecutionKilledManager` read at the pinned commit; `v2.1.0`, `v2.0.15` and `develop` head read (GET); the issue tracker searched |
| `ServiceLifecycleTest` `classic` failure (BY-DESIGN in Notes) | BY-DESIGN (agree) | The `classic` trace read against `AbstractService.stop`/`guardedStart` and `ServiceLifecycleGuard`; the documentation of both read |

## Setup checks

**The hand-delombok.** I fetched the four copied files at the pinned commit from `raw.githubusercontent.com` and
diffed them against `java-src/`:

- `io/kestra/worker/WorkerLoop.java`: byte-identical (`cmp`).
- `AbstractWorkerCallable.java`: one changed line, line 27 (the class declaration). It appends public
  `getRunContext()`, `getType()`, `getUid()`, `getException()` and `setException(Throwable)`, which is what
  `@Getter` on `runContext`, `type`, `uid`, `exception` and `@Setter` on `exception` (lines 36-47) generate.
  Lines 28-203, so `kill(State.Type)` (122-135), `call()` (71-92), `exceptionHandler` and `interrupt`, are
  unchanged. Not expanded: `@Synchronized` on the no-argument `kill()` (lines 64-67). Lombok would wrap its body
  in `synchronized ($lock)`. `call()` never takes that lock, so expanding it could not close F1's window.
  F1's test calls `kill(State.Type)`, which carries no annotation.
- `AbstractService.java` (line 16) and `ServiceLifecycleGuard.java` (line 33): one changed line each, the class
  declaration, adding `private static final org.slf4j.Logger log = LoggerFactory.getLogger(<class>.class)`, which
  is what `@Slf4j` (upstream lines 15 and 32) generates.

Line numbers in `java-src/` are therefore the upstream line numbers.

**1.3.50 core against `develop` core.** `AbstractWorkerCallable` uses from `core`: `State.Type` (`FAILED`, `KILLED`
through `import static State.Type.*`), `RunContext.logger()` (constructor), `Exceptions.throwIfFatal`,
`TimeoutExceededException`, and `WorkerJobLifecycle` (Javadoc only). Diffing the 1.3.50 sources in `sources/` with
the pinned commit: `Exceptions.java` and `TimeoutExceededException.java` are identical. `State.java` differs (develop
adds `PAUSING`, `isTerminatedInError()`, `isCancelled()`, `lastRunningDuration()`, a duration formatter), but
`FAILED`, `KILLED` and `SUCCESS` are enum constants in both, and enum constants are resolved by name at link time,
so the added constant changes nothing on F1's path. `RunContext` differs only in abstract members that the test's
fake overrides and that `AbstractWorkerCallable` does not call; `logger()` is the same.
For the second candidate, `Service.ServiceState.isRunning()` (1.3.50 `Service.java:148-150`) is what
`AbstractService.setState` (line 48) relies on.

## F1. A job killed while it starts reports FAILED instead of KILLED

**Source.** `AbstractWorkerCallable.java` (pinned commit, line numbers checked in `java-src/` and upstream):

- `kill(State.Type state)`: `this.killRequested = true;` (line 123, `volatile boolean`, line 32), then, for a
  non-null state, `this.killedState = state;` (line 127, `volatile State.Type`, line 29), then
  `if (shutdownLatch.getCount() > 0) this.interrupt();` (lines 132-133).
- `call()`: `currentThread = Thread.currentThread()` (72), `setContextClassLoader` (73), then
  `if (this.killRequested) return this.killedState != null ? this.killedState : FAILED;` (lines 78-79),
  `shutdownLatch.countDown()` in `finally` (90).

Both accesses are volatile, so no reordering is needed: a thread switch between the writes at 123 and 127 lets
`call()` read `killRequested == true` and `killedState == null` and return `FAILED`. The agent's explanation is
correct.

**Evidence (no memory model involved).** Re-run of the minimized test, both FAIL with the same result table
`| kill(): void | call(): FAILED |`:

- `classic`: FAIL, 8102 ms, `out/verify-logs/io.kestra.worker.processors.internals.FindingKilledJobReportsFailedTest.classic.log`.
  Trace: `killRequested = true` (AbstractWorkerCallable.java:123), switch; `call()` runs lines 72, 73, reads
  `killRequested ➜ true` (78), `killedState ➜ null` (79), counts the latch down (90), returns `FAILED`; then
  `killedState = KILLED` (127) and `shutdownLatch.getCount(): 0` (132), so no interrupt.
- `sc`: FAIL, 10268 ms, `out/verify-logs/io.kestra.worker.processors.internals.FindingKilledJobReportsFailedTest.sc.log`, same steps.

The agent's own runs (`out/logs/…FindingKilledJobReportsFailedTest.{classic,sc,jmm}.log`) fail the same way, and
scenario 3 of `WorkerCallableKillTest` (`kill` ‖ `call`) fails in all three checkers while scenarios 1
(`kill` ‖ `timeoutKill`, then `call`) and 2 (`timeoutKill` ‖ `call`) pass. No `VerifyError` and no
`Failed to retransform` in any log.

**Checker artefacts.** None of addendum §B1/§B3 applies: an interleaving failure found by `classic`, on an object
created in the test instance; the enum constants touched are immutable. The test's `InstantJob` overrides
`interrupt()` with a no-op, but the failing trace never reaches `interrupt()` (the latch is 0 at line 132), and
`doCall()` is never run.

**Reachability.** Read at the pinned commit:

- `AbstractWorkerJobProcessor.callJob` publishes the callable (`currentWorkerCallable.set`, line 80), then reads
  `pendingInterruptState` (line 83) and hands a pending kill to the callable on its own thread (lines 84-88), then
  calls `workerSecurityService.callInSecurityContext(workerJobCallable)` (line 96), which is
  `return callable.call();` (`WorkerSecurityService.java:12`).
- A kill command: `ExecutionKilledManager.onKillReceived` calls `killableJob.interruptAction().accept(State.Type.KILLED)`
  (line 109; line 149 passes the task-run state of an `ExecutionKilledTaskRuns`, e.g. a fail-fast cancel),
  `interruptAction` is `this::interrupt` (`AbstractWorkerJobProcessor.java:37`), and `interrupt(state)` writes
  `pendingInterruptState` (line 135) and then reads `currentWorkerCallable` and calls `kill(state)` on it (line 136).
- Both pairs are `AtomicReference` accesses (Dekker): if the job's thread reads `null` at line 83, the killing
  thread's write at 135 came later, so its read at 136 sees the callable (it is cleared only at line 113, after
  `call()` returns). The killing thread then runs `kill(KILLED)` while the job's thread enters `call()`: exactly
  the tested scenario. `WorkerTaskCallable.kill(state)` (lines 46-54) calls `task.kill()` and then
  `super.kill(state)`, so the order of the two writes is the same.
- Effect: `WorkerTaskProcessor.runAttempt` stores the returned state in the attempt (`state = callJob(...)`,
  line 399; `.withState(state)`, line 410). `State.Type.isFailed()` is true only for `FAILED` (develop
  `State.java:361-362`), so `allowFailure` turns the killed task into `WARNING` (`WorkerTaskProcessor.java:242`),
  and the executor retries a task run whose state `isFailed()` (`ExecutorService.java:638-642`).
  A `KILLED` or `CANCELLED` run is neither softened nor retried.

**Contract.** `AbstractWorkerCallable.java:117-121`: "Interrupts the running job. If {@code state} is non-null, the
job is marked to eventually report that state as its outcome instead of the one {@link #doCall()} would otherwise
produce." `AbstractWorkerJobProcessor.java:129-133`: "Interrupts the currently running job, marking it to report
{@code state} as its outcome." The comment at `AbstractWorkerCallable.java:124-125` names this outcome as the one
to avoid: "writing it would clear a concurrent real kill and make a KILLED job report FAILED."

**Upstream (GET only).**
- `develop` head is `a7e1237dce6388208ba10146fd3d91dfa4c29a68` (2026-12-11), the pinned commit.
- Tag `v2.1.0` (commit `792fa079`, the newest release, `io.kestra:worker:2.1.0` on Maven Central) and `develop`:
  `AbstractWorkerCallable.java` and `AbstractWorkerJobProcessor.java` identical to the pinned files. `v2.0.15` has
  the same `killRequested`/`killedState` code; `v2.0.0` has a single `killedState` field (no window).
- File history: the two-field order was introduced by commit `bb0c62edd6`, pull request #19537 (merged
  2026-09-18, "emit the trigger result at the timeout instead of waiting for the evaluation"). Before it,
  `kill(state)` wrote only `killedState` and `call()` read only `killedState`, which had no window (but a timeout
  kill could erase a real kill, which #19537 fixed).
- Issue search for `killRequested`, `killedState`, "killed FAILED instead of KILLED", "kill race callable": only
  #19537 and the stale open PR #15814 (May 2026, other windows). Not reported.

**Severity: high.** The job's reported outcome, a core result, is wrong: the state the kill asked for is lost, and
the task run is recorded `FAILED`, which `allowFailure` and retry policies act on.

## ServiceLifecycleTest `classic` failure (agent: BY-DESIGN)

The trace (`out/logs/ServiceLifecycleTest.classic.log`): Thread 2's `stop()` wins `stopped.compareAndSet`
(`AbstractService.java:132`) and is switched out inside `setState(TERMINATING)` (line 133), before
`lifecycleGuard.beginStop` (line 138). Thread 1's `stop()` fails the CAS and returns; its `start()` passes
`beginStart` (`ServiceLifecycleGuard.java:53`, phase still `NEW`), creates the resource, `endStart` returns `true`
(`stopRequested` not yet set, line 70) and `onStarted`'s `setState(RUNNING)` is dropped because `stopped` is set
(line 48). Thread 2 then runs `beginStop` (phase `STARTED`, no wait), `doStop()` sees the resource, and the final
state is `TERMINATED_GRACEFULLY`. The history is not linearizable: a completed `stop()` of Thread 1 precedes the
successful `start()`.

I agree with BY-DESIGN. What the guard exists for holds: the teardown sees every created resource
(`ServiceLifecycleGuard.java:15-18`, "it misses resources that the startup creates just after"), and `RUNNING` is
never published after a stop (`AbstractService.java:44-47`). The only deviation needs a *second*, idempotent
`stop()` that returns while the first is between its CAS and `beginStop`; read strictly, `guardedStart`'s first
bullet ("when {@link #stop()} was already requested ... the startup is aborted and nothing is created",
`AbstractService.java:77-78`) is not met for that caller, but the resource is torn down by the stop in flight and
nothing outlives the service. Nothing documents that `stop()` blocks until the stop is in force. At most a
documentation nit; not a finding. It is not a candidate in `findings.json`, so `verdicts.json` has no entry for it.

## Tool gaps

The agent reported none, and I found none in the logs. The `[WARN] Failed to get object field offset for field
arg$1`/`arg$2` lines in the `WorkerLoop` logs concern the litmus lambdas' captured final fields and had no visible
effect (the `WorkerLoop` tests passed with plausible outcomes); not a defect claim.

## Runs made by the verifier

2 `hunt-*` calls (budget 10), both with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` and
`HUNT_LOG_DIR=repos/kestra/out/verify-logs`, no recompilation (the agent's `out/classes` were used):

| Call | Result |
|---|---|
| `bin/hunt-run repos/kestra io.kestra.worker.processors.internals.FindingKilledJobReportsFailedTest classic 120` | FAIL, 8102 ms |
| `bin/hunt-run repos/kestra io.kestra.worker.processors.internals.FindingKilledJobReportsFailedTest sc 120` | FAIL, 10268 ms |

No jcstress and no herd (an interleaving bug). Upstream files were fetched to `/tmp/kestra-verify/` (outside the
repository directory, deleted afterwards).
Edited: `stories/F1.json` (step 3 said the job was "not published yet"; it is published at step 1) and the last
paragraph of `explanations/F1.md` (upstream facts); the story check passes (12 steps, 0 problems).
