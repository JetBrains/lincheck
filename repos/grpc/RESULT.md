# grpc/grpc-java — io.grpc:grpc-core:1.85.1, io.grpc:grpc-api:1.85.1

Scout pass: 9 of the 12 allowed `hunt-*` calls were used (1 fetch, 2 compiles, 6 `hunt-run-class`).
JDK 17. No jcstress, no herd7 (all three candidates fail under plain interleavings, nothing to cross-check).
`grpc-okhttp` 1.85.1 was *read* (GitHub tag `v1.85.1`, copies in `upstream/`), not fetched and not executed.

## Scope
Four structures, chosen after reading the sources of both artifacts.

1. `io.grpc.internal.MaxConnectionIdleManager` — six plain fields and no synchronization
   (`MaxConnectionIdleManager.java:40-45`). The Javadoc says nothing about threads. grpc-netty calls it only from
   the channel's event loop, but `io.grpc.okhttp.OkHttpServerTransport` shares it between two threads:
   the idle task runs on the `grpc-timer` scheduled executor without any lock
   (`OkHttpServerTransport.java:254`: `maxConnectionIdleManager.start(this::shutdown, scheduledExecutorService)`;
   the default pool is `SharedResourcePool.forResource(GrpcUtil.TIMER_SERVICE)`, `OkHttpServerBuilder.java:130-131`),
   while `onTransportActive()` / `onTransportIdle()` are called by the frame-reader and by stream-closing threads under
   `OkHttpServerTransport.lock` (lines 816-818, 1094-1096, 461-466). The tests model exactly this calling pattern.
2. `io.grpc.internal.KeepAliveEnforcer` — three plain fields, no synchronization (`KeepAliveEnforcer.java:36-38`).
   Same situation: in `OkHttpServerTransport` the frame reader calls `pingAcceptable()` without the lock (line 958),
   threads that write HEADERS/DATA call `resetCounters()` under the lock (lines 197, 203, 210; application threads
   reach it through `OkHttpServerStream.Sink.writeHeaders/writeFrame/writeTrailers`). In grpc-netty both run on the
   event loop.
3. `io.grpc.SynchronizationContext` (`@ThreadSafe`, public API) — the only class in the artifacts that *documents* a
   happens-before guarantee, built on a flag-then-check drain loop.
4. `io.grpc.internal.SerializingExecutor` — same protocol with a volatile `runState`, plus a plain non-final
   `executor` field that tasks may replace (`setExecutor`).

Read and left out (not run):
- `Context.CancellableContext`: every mutable field is accessed under `synchronized (this)`; the one unlocked read
  (`cancellationCause`, `Context.java:934`) follows the lock acquisition in `isCancelled()`. Lock-only, `sc` ≡ `jmm`.
- `DelayedStream`, `DelayedClientCall`, `DelayedClientTransport`: pass-through switches; the plain fields
  (`realStream`/`realCall`, `listener`, `preStartPendingCalls`) are read outside the lock only after a lock
  acquisition or a volatile `passThrough` read that follows the write. One race seen by reading, without observable
  effect: `DelayedClientCall.internalStart` (`DelayedClientCall.java:200-201`) reads and clears `startHeaders`
  without the lock when called from `cancel` (line 276, e.g. by the deadline timer) while `start()` writes it under
  the lock (line 218); the value only reaches the no-op call. They need fakes of `ClientStream`/`ClientCall`; the
  four-structure cap was spent elsewhere.
- `RetriableStream`: plain `savedCloseMasterListenerReason` is published through the `inFlightSubStreams` atomic
  (lines 840-842 → 916-925), `cancellationStatus` through the volatile `state` (545-547 → 372-373), `isClosed` and
  `masterListener` are confined to a `SynchronizationContext`. No unprotected access found by reading; too large
  for a scout scenario.
- `AtomicBackoff`, `AtomicLongCounter`, `RetriableStream.Throttle`: single-atomic CAS loops (cannot differ between
  `sc` and `jmm`). `MethodDescriptor.rawMethodNames` (`lazySet`, `MethodDescriptor.java:73`, the only relaxed-order
  write in both artifacts) is an idempotent cache read with a volatile `get`.
- Not thread-safe by contract: `ConnectivityStateManager`, `Rescheduler`, `InUseStateAggregator`, `Metadata`,
  `MessageDeframer`, `TransportTracer` (except `reportMessageReceived`). `ReflectionLongAdderCounter` uses
  reflection. `MigratingThreadDeframer` is not wired in (`AbstractStream.java:179`, TODO #7168).
  `ManagedChannelImpl`, `InternalSubchannel`, `ServerImpl`, `ClientCallImpl` need a running channel or server.

## Results
Lincheck-style classes: one custom scenario each (`iterations(0)`, up to 10 000 executions).
Litmus classes (`explore`): three programs each, executions capped at 8 000 / 8 000 / 3 000; they have no
`classic` method.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| MaxConnectionIdleActiveCloseTest | io.grpc.internal.MaxConnectionIdleManager, called as io.grpc.okhttp.OkHttpServerTransport calls it | custom scenario: onTransportActive ‖ idle timer task | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| MaxConnectionIdleLostTimerTest | same | custom scenario: onTransportIdle ‖ idle timer task | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| io.grpc.internal.KeepAliveEnforcerOkHttpTest | io.grpc.internal.KeepAliveEnforcer, called as OkHttpServerTransport calls it | custom scenario: pingAcceptable ‖ resetCounters | FAIL | FAIL | FAIL | BUG-SC candidate, low severity (F3) |
| SynchronizationContextLitmusTest | io.grpc.SynchronizationContext | execute, executeLater, drain; tasks write plain state | not run | not run | PASS | NO-FINDING |
| SerializingExecutorLitmusTest | io.grpc.internal.SerializingExecutor | execute, setExecutor from a task; tasks write plain state | not run | not run | PASS | NO-FINDING |
| SerializingExecutorLitmusTest, first version | same | same | no such method | FAIL | FAIL | WRONG-TEST (fixed) |

Litmus outcomes under `jmm` (decimal rendering of the plain task log):

| Program | Executions (consistent / explored) | Exhausted | Outcomes |
|---|---|---|---|
| SynchronizationContext: two threads `execute` one task each | 196 / 243 | yes | 12 ×98, 21 ×98 |
| SynchronizationContext: `executeLater(1)`, then `execute(2)` ‖ `drain()` | 40 / 54 | yes | 12 ×40 |
| SynchronizationContext: `execute(1); execute(2)` ‖ `execute(3)` | 2268 / 3000 | no (cap) | 123 ×552, 132 ×1716 |
| SerializingExecutor: two threads `execute` one task each | 196 / 243 | yes | 12 ×98, 21 ×98 |
| SerializingExecutor: task 7 calls `setExecutor(2)` ‖ `execute(8)` | 202 / 239 | yes | 1728 ×71, 17282 ×33, 187 ×9, 1872 ×9, 1817 ×55, 18172 ×25 |
| SerializingExecutor: `execute(1); execute(2)` ‖ `execute(3)` | 2268 / 3000 | no (cap) | 123 ×552, 132 ×1716 |

No lost task, no lost update of the unsynchronized log, submission order kept, and after `setExecutor` no dispatch
through the replaced delegate (no `1` after the `7`). For the first two SerializingExecutor programs the `sc` run of
the first test version gave the same histograms as `jmm`.

## Findings
All three are *candidates*: they fail `classic`, `sc` and `jmm` alike, so they are races under plain interleavings,
not relaxed-memory bugs. F1 and F2 have one root cause.

### F1. OkHttp server: the max-connection-idle timer closes a connection that has an active call — BUG-SC (candidate)
- Test: `tests/MaxConnectionIdleOkHttpTests.kt` (class `MaxConnectionIdleActiveCloseTest`),
  logs: `out/logs/MaxConnectionIdleActiveCloseTest.{classic,sc,jmm}.log`.
- Scenario and results (identical in all three reports):

  | Part | Thread 1 | Thread 2 |
  |---|---|---|
  | initial | streamStarted(): void | |
  | initial | lastStreamClosed(): void | |
  | parallel | streamStarted(): void | timerFires(): connection kept |
  | post | timerFires(): connection closed | |

  `streamStarted` = `onTransportActive()` and `lastStreamClosed` = `onTransportIdle()` (transport side, under the
  transport lock), `timerFires` = the grpc-timer thread runs the next scheduled idle task (the post row is the *next*
  firing; it is in thread 1 only because Lincheck runs the post part there). Sequentially the last result is
  "connection kept" (timer first: the re-armed task finds an active connection) or "no timer armed" (stream first),
  never "connection closed".
- Explanation (`MaxConnectionIdleManager.java`, all fields plain, lines 40-45): the timer task reads
  `shutdownDelayed == true` (line 70) and `isActive == false` (line 71), re-arms itself (lines 73-74) and then
  writes `shutdownDelayed = false` (line 75). If `onTransportActive()` (`isActive = true; shutdownDelayed = true`,
  lines 92-93) runs between line 71 and line 75, its `shutdownDelayed = true` is overwritten. The re-armed task then
  takes the `else` branch (line 78) and calls `closeJob.run()` (line 79) although `isActive` is true. The `classic`
  trace shows exactly this switch, inside the `schedule` call of lines 73-74. In the `jmm` graph the accesses are
  `Plain` and the reported execution is a variant no interleaving has (the timer thread reads `shutdownDelayed`
  from the concurrent `onTransportActive` but `isActive` from the older write); the outcome is the same.
- Why two threads: `OkHttpServerTransport.java:254` hands the task to `scheduledExecutorService`; the task takes no
  lock before reading the fields. `onTransportActive()` is called at lines 818 and 1096 inside
  `synchronized (lock)`. In grpc-netty the scheduler is `ctx.executor()` (`NettyServerHandler.java:423-432`), i.e. the
  same thread, so the race does not exist there.
- Contract: `ServerBuilder.maxConnectionIdle` (and `OkHttpServerBuilder.maxConnectionIdle`): "Sets the maximum
  connection idle time, connections being idle for longer than which will be gracefully terminated. Idleness
  duration is defined since the most recent time the number of outstanding RPCs became zero or the connection
  establishment." Class Javadoc: "Monitors connection idle time; shutdowns the connection if the max connection idle
  is reached." Here the GOAWAY goes to a connection that is not idle (or, if the new call ends before the re-armed
  timer fires, to one that has been idle for less than the configured time).
- Hardware: not run (scout mode). No weak memory is needed; the window is lines 71-75, which include a
  `ScheduledExecutorService.schedule` call, and it must coincide with the first stream of an idle connection.
- Upstream: not found (issues and PRs searched for MaxConnectionIdleManager, maxConnectionIdle + okhttp).
  `MaxConnectionIdleManager.java` and the calls in `OkHttpServerTransport.java` are unchanged on `master`
  (1346efce6, 2026-11-17). The class was moved from netty to core for the OkHttp server in #9491; the reviews of
  #9494/#9533 do not discuss threads.
- Verified: the racing lines and the two calling threads, by reading both sources; the outcome, by `classic`, `sc`
  and `jmm` on the real `MaxConnectionIdleManager` bytecode; the trace matches the explanation.
- Not verified: nothing was run against `OkHttpServerTransport` or a real `ScheduledThreadPoolExecutor` — the test
  uses a hand-written scheduler and future; no stress or jcstress run; whether the maintainers regard a graceful
  GOAWAY on an active connection as a bug worth fixing.
- Confidence: high that the interleaving exists in grpc-okhttp 1.85.1; medium that it matters in practice (narrow
  window, graceful shutdown). A stress test of an OkHttp server with a small `maxConnectionIdle` would raise it.

### F2. OkHttp server: the idle timer is lost, an idle connection is never closed — BUG-SC (candidate)
- Test: `tests/MaxConnectionIdleOkHttpTests.kt` (class `MaxConnectionIdleLostTimerTest`),
  logs: `out/logs/MaxConnectionIdleLostTimerTest.{classic,sc,jmm}.log`.
- Scenario and results (identical in all three reports):

  | Part | Thread 1 | Thread 2 |
  |---|---|---|
  | initial | streamStarted(): void | |
  | parallel | lastStreamClosed(): void | timerFires(): connection kept |
  | post | timerFires(): no timer armed | |

  Sequentially the last result is always "connection closed": either the timer runs first, finds the connection
  active and leaves re-arming to `onTransportIdle()`, or `onTransportIdle()` runs first and the timer re-arms itself.
- Explanation: the timer task reads `shutdownDelayed == true` (line 70) and `isActive == true` (line 71) and
  returns without re-arming ("if isActive, exit. Will schedule a new shutdownFuture once onTransportIdle", line 77).
  `onTransportIdle()` re-arms only `if (shutdownFuture.isDone())` (line 102); otherwise it just moves
  `nextIdleMonitorTime` (line 107), expecting the pending task to re-arm. While the task body is still on the timer
  thread `isDone()` is false (JDK 17 `FutureTask.java:160-161`: `state != NEW`; the state leaves `NEW` only in
  `set()` after the body returned, lines 228-231 and 264-272). So an `onTransportIdle()` that runs after the task
  read `isActive` (line 71) and before the future completes arms nothing, and neither does the task.
  (By reading only, not tested: taking the transport lock in the task body would not close this window, because
  the future completes after the body returns.)
- Contract: as in F1; here a connection that stays idle is not terminated. It recovers only if another call
  starts and ends on the connection (the next `onTransportIdle()` sees `isDone()`).
- Hardware: not run. No weak memory needed; the window is from line 71 to the completion of the `FutureTask`.
- Upstream: not found. The nearest report is #9503 (the OkHttp test `maxConnectionIdleTimer_respondWithError`
  timing out while waiting for the graceful shutdown). The feature (#9494) was reverted and re-landed as #9533 with
  the test changed ("The test should wait until stream removed before idle connection manager kicks in"); the
  `OkHttpServerTransport` part of the two PRs is identical (`upstream/pr9494-…patch`, `upstream/pr9533-…patch`).
- Verified / not verified: as in F1. In addition the result relies on the `isDone()` behaviour of `FutureTask`,
  which the test's future copies from the JDK source quoted above rather than using the JDK class.
- Confidence: high that the interleaving exists; medium on practical impact.

### F3. OkHttp server: a PING strike reset is lost, the next PING is answered with "too_many_pings" — BUG-SC (candidate, low severity)
- Test: `tests/KeepAliveEnforcerOkHttpTest.kt`,
  logs: `out/logs/io.grpc.internal.KeepAliveEnforcerOkHttpTest.{classic,sc,jmm}.log`.
- Scenario and results (identical in all three reports; the clock is frozen, so every PING is "too early"):

  | Part | Thread 1 | Thread 2 |
  |---|---|---|
  | initial | pingReceived(): true | |
  | parallel | pingReceived(): true | frameSent(): void |
  | post | pingReceived(): false | |

  `pingReceived` = `pingAcceptable()` (the frame reader), `frameSent` = `resetCounters()` (a thread writing HEADERS
  or DATA). Sequentially the third PING finds one or two strikes and is accepted.
- Explanation (`KeepAliveEnforcer.java`, plain fields, lines 36-38): `pingStrikes++` (line 66) is a read and a
  write; `resetCounters()` (`lastValidPingTime = epoch; pingStrikes = 0`, lines 79-80) runs in between and its
  `pingStrikes = 0` is overwritten with 2. The third PING makes it 3 and `pingAcceptable()` returns false
  (line 67), on which `OkHttpServerTransport` sends GOAWAY ENHANCE_YOUR_CALM "too_many_pings" and tears the
  connection down (lines 958-961).
- Why two threads: `OkHttpServerTransport.java:958` calls `pingAcceptable()` from the frame reader outside
  `synchronized (lock)`; `resetCounters()` is called at lines 197/203/210 from whichever thread writes the frame.
- Contract: `resetCounters`: "Reset any counters because PINGs are allowed in response to something sent."
  `pingAcceptable`: "Returns false when client is misbehaving and should be disconnected." gRFC A8, Server
  Enforcement: "servers should permit receiving a PING after sending HEADERS and DATA frames"; "When a HEADERS or
  DATA frame is sent, set last_valid_ping_time = epoch; ping_strikes = 0"; "Immediately closing the connection
  fails any in-progress RPCs". `ServerBuilder.permitKeepAliveTime` itself only says the server "will try to detect
  clients exceeding this rate", which is why the severity is low: the client in the scenario does send early PINGs.
- Hardware: not run. No weak memory needed; the window is the increment at line 66.
- Upstream: not found. #12417 / #12502 (spurious GOAWAY with bidirectional keep-alive) had a different cause
  (PING acks were counted). `KeepAliveEnforcer.java` and its calls are unchanged on `master`.
- Verified / not verified: as in F1 (source lines and calling threads read, outcome model-checked on the real
  class; not run against `OkHttpServerTransport`).
- Confidence: high that the interleaving exists; low that it is observed in practice (the client must already be
  one strike from the limit).

## Tool gaps and limitations met
- None in the checker: `classic`, `sc` and `jmm` agree on every Lincheck-style class.
- `hunt-run-class` calls `classic` for litmus classes that have only `sc` and `jmm`; JUnit answers "No tests found
  matching Method classic" and the script prints `status=FAIL` (seen once, in the first SerializingExecutor run).
- `explore` logs contain `[WARN] Failed to get object field offset for field arg$1` (also `arg$2`, `arg$3`) for the
  lambdas of the litmus blocks; results were not affected.
- The third program of each litmus class was cut off at 3 000 executions and is not exhaustive (it never reached
  the legal outcome 312).

## Notes
- F1-F3 are not bugs of the two classes taken alone (neither claims thread safety) but of their use from two
  threads in grpc-okhttp. The tests respect that use: transport-side calls are one non-parallel group (they hold
  the transport lock), the timer / the frame reader is the other. Calling the classes from one thread, as grpc-netty
  does, cannot produce the outcomes.
- Under the relaxed model the same fields are `Plain` accesses with no happens-before edge between the timer (or
  reader) and the writers, so stale reads are allowed on top of the interleavings; no separate claim is made.
- WRONG-TEST (fixed): the first `SerializingExecutorLitmusTest` allowed only 1728, 187 and 1817 for the
  `setExecutor` program and failed `sc` and `jmm` on 17282, 1872 and 18172. Those are legal: a submitter whose task
  was already run by the other thread still wins `STOPPED -> RUNNING` afterwards and dispatches an empty run through
  the current delegate (`SerializingExecutor.java:93-124, 139-145`). First version and its logs:
  `out/logs/SerializingExecutorLitmusTest.v1.*`.
- The finding tests are not named `Finding…Test`; they were written as minimal custom scenarios from the start, so
  no separate minimized classes exist.
- `KeepAliveEnforcerOkHttpTest` is in package `io.grpc.internal` because the constructor with a `Ticker` is
  package-private; the public constructor uses `System.nanoTime()`.
- Upstream files read for the calling context, the JDK `FutureTask` source and gRFC A8/A9 are in `upstream/`.
