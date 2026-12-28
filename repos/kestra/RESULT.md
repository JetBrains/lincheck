# kestra-io/kestra — github:kestra-io/kestra@a7e1237dce6388208ba10146fd3d91dfa4c29a68 (compiled against io.kestra:core:1.3.50, io.kestra:model:1.3.50)

Upstream sources at the pinned commit on `develop` (the sparse clone's `HEAD` was that commit).
The newest release cannot be loaded here: the Kestra classes of every 2.x release (2.0.0 to 2.1.0, checked in
`io.kestra:worker:2.1.0`) are class-file version 69 (Java 25), and no JDK 25 is installed.
The newest release a JDK 21 can load is 1.3.50, but its worker code is older than the pinned code (see F1).
So the four tested source files are copied from the pinned commit into `java-src/` and compiled by `bin/hunt-javac`
against the published `io.kestra:core:1.3.50` and `io.kestra:model:1.3.50` jars (fetched with
`HUNT_INTRANSITIVE=1`, see `fetch-commands.txt` and `coordinates.txt`).
The core classes the tested code uses were compared between 1.3.50 and the pinned commit: `Exceptions`,
`TimeoutExceededException`, `WorkerJob`, `TraceUtils` and `ServiceStateChangeEvent` are identical, `Service` only
gains a default method at the pinned commit, `ServiceType` only gains constants, and 1.3.50's `State.Type` lacks
`PAUSING` and `isTerminatedInError()`, which the tested classes do not use.

**JDK 21** (not the default 17): `core-1.3.50.jar` is class-file version 65. Every call ran with
`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`.
12 of the 18 `hunt-*` calls used (2 `hunt-fetch`, 2 `hunt-javac`, 2 `hunt-compile`, 6 `hunt-run-class`);
no jcstress, no herd (the only finding needs no reordering).

Files under `java-src/` (all from the pinned commit; `lib/local-src.jar`, 6 classes):
- `io/kestra/worker/WorkerLoop.java`: byte-identical.
- `io/kestra/worker/processors/internals/AbstractWorkerCallable.java`,
  `io/kestra/core/server/AbstractService.java`, `io/kestra/core/server/ServiceLifecycleGuard.java`:
  identical except for a **hand-delombok**. `hunt-javac` compiles with `-proc:none`, so Lombok does not run.
  The members Lombok would generate are appended to the class declaration line, so every line number stays the same:
  - `AbstractWorkerCallable.java:27`: the getters of `runContext`, `type`, `uid`, `exception` and the setter of
    `exception` (`@Getter`/`@Setter`). `@Synchronized` on the no-argument `kill()` (lines 64-67) is not expanded:
    that method loses Lombok's private lock. Neither the tests nor the worker call it (the processors call
    `kill(State.Type)`).
  - `AbstractService.java:16` and `ServiceLifecycleGuard.java:33`: the `log` field of `@Slf4j`.

No stubs. Every collaborator is a fake in `tests/`, listed with its test.

## Scope
Kestra is an orchestration server: executor, scheduler, worker, worker controller (gRPC), queues over JDBC (H2,
Postgres, MySQL), a webserver and an AI assistant. The pinned commit has 3415 JVM source files
(`upstream-files.txt`); the sparse checkout kept the 2166 production `.java` files of `*/src/main` (no Kotlin or
Scala). The survey grep of `GUIDE-RUN3.md` §2 matches 311 production files. The top of the list is
the JDBC repositories, but their matches are jOOQ `Condition`s, not locks. The files with real coordination are
the worker (`WorkerJobFetcher`, `WorkerJobExecutor`, `GrpcWorkerIOSender`, the job processors and callables), the
worker controller (`WorkerJobDispatcher`, `WorkerStreamContext`), the scheduler (`TriggerSchedulingLoop`,
`DefaultScheduler`) and the service lifecycle of `core` (`AbstractService`, `ServiceLifecycleGuard`,
`ServiceLivenessManager`).

What the search found:
- No relaxed accesses: no `lazySet`, `setRelease`/`getAcquire`, `VarHandle`, `Unsafe` or field updater in production
  code. There are 75 `volatile` fields; every double-checked locking reads a `volatile` field.
- No own lock-free data structure and no own in-memory queue. The "memory" runner keeps its queues in H2;
  `io.kestra.worker.queues.InMemoryWorkerQueue` only delegates to a `LinkedBlockingQueue` (not a row).
- The code worth testing is lock-based and CAS-based coordination: the hand-off of a kill to a running job,
  start/stop guards, and the pause/resume/stop protocol of the worker loops.

Picked, most valuable first (three structures):
1. `AbstractWorkerCallable` (worker): the kill of a job that is starting, which the brief's "runner" hint points
   to. Two `volatile` flags and a `CountDownLatch`, written by the thread that handles a kill and read by the
   job's thread.
2. `AbstractService` + `ServiceLifecycleGuard` (core): a start racing a stop. CAS state machine, a timed latch wait.
3. `WorkerLoop` (worker): pause/resume/stop with `ReentrantLock` + `Condition`. The same protocol is copied in
   `io.kestra.queue.AbstractSubscriber` and `io.kestra.scheduler.TriggerSchedulingLoop`.

Left out: everything that needs gRPC streams, a database, Reactor sinks, the plugin class loaders or a Micronaut
context (see the inventory). The brief's other hints: the `io.kestra.core.utils` caches are `QueueCache` (not used
in the open-source code) and `JsonSchemaCache` (lives in `io.kestra.core.docs`, correct by reading). There is no
in-memory executor state map: the executor state lives in the JDBC repositories. `AbstractWorkerJobProcessor` was
read, not tested: `callJob` calls `State.Type.isTerminatedInError()` (line 97), which `core-1.3.50` does not have.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| io.kestra.worker.processors.internals.AbstractWorkerCallable | state machine | `volatile` `killRequested` + `volatile` `killedState` + `volatile` `currentThread` + `CountDownLatch` | tests/WorkerCallableKillTest.kt, tests/FindingKilledJobReportsFailedTest.kt |
| io.kestra.worker.processors.AbstractWorkerJobProcessor | state machine | Dekker hand-off: `AtomicReference` `currentWorkerCallable` against `AtomicReference` `pendingInterruptState` + `AtomicBoolean` `pendingTimeoutKill` | no: calls `State.Type.isTerminatedInError()` (line 97), missing in core 1.3.50; hand-off read, correct under SC; used for the reachability of F1 |
| io.kestra.core.server.AbstractService | state machine | `AtomicReference` state with `updateAndGet`, `AtomicBoolean` `stopped` | tests/ServiceLifecycleTest.kt, tests/ServiceLifecycleSmallTest.kt |
| io.kestra.core.server.ServiceLifecycleGuard | state machine | CAS on `AtomicReference<Phase>`, `AtomicBoolean`, timed `CountDownLatch.await` | tests/ServiceLifecycleTest.kt, tests/ServiceLifecycleSmallTest.kt |
| io.kestra.worker.WorkerLoop | other (loop lifecycle) | `ReentrantLock` + `Condition`, `AtomicBoolean` `running`/`paused`, `CountDownLatch` | tests/WorkerLoopTest.kt, tests/WorkerLoopSmallTest.kt |
| io.kestra.queue.AbstractSubscriber | other (loop lifecycle) | `ReentrantLock` + `Condition`, `AtomicBoolean`, `CountDownLatch` | no: same pause/resume/stop protocol as `WorkerLoop`; needs a queue backend |
| io.kestra.scheduler.TriggerSchedulingLoop | scheduler | `ReentrantLock` + two `Condition`s, `AtomicBoolean`, `CountDownLatch`, `LinkedBlockingQueue`, `CompletableFuture`, `volatile` | no: `setAssignments` racing the loop's start would lose the reset, but `DefaultScheduler` calls it only on stopped loops or on the loop thread (read); needs trigger repositories and queues |
| io.kestra.scheduler.DefaultScheduler | scheduler | `CopyOnWriteArrayList`, `CompletableFuture`, `AtomicInteger`, `volatile` | no: drives scheduling loops on real threads with repositories |
| io.kestra.core.vnodes.internals.DefaultVNodesAssigner | registry | `ConcurrentHashMap`, `AtomicBoolean`, `volatile` | no: `onAssignmentRequest` always revokes before it assigns (read); needs the liveness service |
| io.kestra.controller.grpc.services.WorkerStreamContext | counter | `synchronized`, `ConcurrentHashMap`, `AtomicInteger`, `volatile` | no: a release of all in-flight buckets racing `trackInFlight`/`completeJob` can leak or double-release a slot, but only on a context `unregisterWorker` already removed (read); its operations call `Instant.now()`, which breaks `sc`/`jmm` replay |
| io.kestra.controller.grpc.services.WorkerJobDispatcher | scheduler | `ConcurrentHashMap`, `ReentrantLock`, `AtomicBoolean`, `synchronized`, `volatile` | no: needs gRPC stream observers and dispatch queue subscriptions |
| io.kestra.controller.grpc.services.SinglePoolCapacityPolicy | counter | CAS loop on `AtomicInteger` (bounded increment), `updateAndGet` decrement | no: correct by reading |
| io.kestra.controller.grpc.services.StickyJobVNodeSubscriber | registry | `ConcurrentHashMap`, `volatile` | no: queue subscriptions per vnode |
| io.kestra.controller.GrpcChannelManager | state machine | `AtomicBoolean`, `AtomicReference`, `volatile` | no: real gRPC channels |
| io.kestra.worker.fetchers.WorkerJobFetcher | queue | `ConcurrentLinkedQueue`, atomics, `CountDownLatch`, `synchronized`, `volatile` | no: gRPC stream client, needs a controller |
| io.kestra.worker.senders.GrpcWorkerIOSender | buffer | `LinkedBlockingQueue`, `AtomicBoolean`/`AtomicInteger`, `synchronized`, `volatile` | no: gRPC stream |
| io.kestra.worker.WorkerJobExecutor | pool | `AtomicBoolean`, `AtomicInteger` counters, `AtomicReference` per consumer | no: the counters are metrics (no exactness promised); consumers run on real threads |
| io.kestra.worker.services.ExecutionKilledManager | registry | `ConcurrentHashMap`s and cache maps (`asMap().remove`) | no: a kill puts the execution in `killedExecutions` and then scans `runningJobs`; a job registers in `runningJobs` and then checks `isExecutionKilled` (WorkerTaskProcessor): a Dekker over concurrent maps, correct under SC (read) |
| io.kestra.core.server.ServiceLivenessManager | state machine | `ReentrantLock` | no: needs the service-instance repository and a clock |
| io.kestra.core.docs.JsonSchemaCache | cache | `ConcurrentHashMap.computeIfAbsent`, `AtomicLong` registry hash | no: correct by reading (the map's bin lock) |
| io.kestra.core.utils.QueueCache | cache | `ConcurrentHashMap`, `synchronized`, `volatile` | no: not used in the open-source code |
| io.kestra.core.runners.RunContextLogger | lazy init | double-checked locking on a `volatile` field | no: correct pattern |
| io.kestra.core.services.IgnoreExecutionService | other (config snapshot) | `synchronized` setters publishing immutable lists in `volatile` fields | no: correct by reading |
| io.kestra.core.notification.AsyncOperationAggregator | state machine | `synchronized` start/stop, `volatile` fields | no: needs the lock service and a broadcast queue |
| io.kestra.core.async.AsyncEventStreamingService | listeners | `synchronized` + `ConcurrentHashMap` of Reactor `FluxSink`s | no: needs Reactor sinks; the add/remove check-then-act is under one lock |
| io.kestra.core.plugins.DefaultPluginRegistry | registry | `ReentrantLock`, `ConcurrentHashMap`, `AtomicBoolean`, `synchronized` | no: loads plugins from the file system and class loaders |
| io.kestra.core.plugins.PluginInstallJobRegistry | registry | `ConcurrentHashMap`s, `synchronized`, `volatile` executors | no: runs jobs on real executors |
| io.kestra.core.scheduler.SchedulerClock | other (clock holder) | `volatile` `Clock`, `synchronized` singleton | no: static singleton |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| io.kestra.worker.processors.internals.WorkerCallableKillTest | io.kestra.worker.processors.internals.AbstractWorkerCallable | `kill(KILLED)`, `kill(null)` (timeout kill), `call()`; 3 custom scenarios × 10000 | FAIL | FAIL | FAIL | BUG-SC (F1) |
| io.kestra.worker.processors.internals.FindingKilledJobReportsFailedTest | io.kestra.worker.processors.internals.AbstractWorkerCallable | `kill(KILLED)` ‖ `call()` × 10000 | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ServiceLifecycleTest | io.kestra.core.server.AbstractService + ServiceLifecycleGuard | `start`, `stop`, `check`; 3 custom + 6 random scenarios × 1000 | FAIL | TIMEOUT | TIMEOUT | BY-DESIGN |
| ServiceLifecycleSmallTest | io.kestra.core.server.AbstractService + ServiceLifecycleGuard | `start` ‖ `stop`; `start` ‖ `stop, start`; post `check`; × 100 | not run | not run | PASS | NO-FINDING |
| WorkerLoopTest | io.kestra.worker.WorkerLoop | litmus: `run` ‖ `stop(30s)`; `run` ‖ `resume, stop(30s)`; × 3000 (classic × 2000) | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| WorkerLoopSmallTest | io.kestra.worker.WorkerLoop | the same litmus programs × 200 | not run | not run | PASS | NO-FINDING |

Logs: `out/logs/<test class>.<method>.log`. No `VerifyError` and no `Failed to retransform` in any log.

- `WorkerCallableKillTest`: scenarios 1 (`kill` ‖ `timeoutKill`, then `call`) and 2 (`timeoutKill` ‖ `call`) pass
  in all three checkers; scenario 3 (`kill` ‖ `call`) fails in all three with `call(): FAILED`.
- `ServiceLifecycleTest`: `classic` passes the three custom scenarios and fails on a random one (see Notes).
  `sc` and `jmm` time out within the first custom scenario (`start` ‖ `stop`) at 1000 invocations.
- `ServiceLifecycleSmallTest` `jmm`: "No failure found: 2 scenarios, 200 invocations (fewest in one scenario: 100);
  exploration exhausted in 0 of 2 scenarios". `sc` and `classic` did not run (`hunt-run-class` stops after a `jmm`
  pass).
- `WorkerLoopTest`: `classic` passes 2 × 2000 invocations; `sc` and `jmm` time out inside the first exploration.
  `WorkerLoopSmallTest` `jmm`: `stopPausedLoop` completed 179 of 199 invocations (20 inconsistent), all
  `stop-saw-cleanup=true`; `resumeThenStop` completed 179, all `iterations=1 cleanup=true`; no failure, no exception,
  not exhausted. That test accepts `stop-saw-cleanup=false` too, because `stop(30s)` waits with a timed
  `CountDownLatch.await` (WorkerLoop.java:221), and a timeout that runs out may miss the cleanup ("If the loop does
  not complete within the timeout, a warning is logged", lines 204-205). That outcome did not occur.
  The outcomes `iterations=0` and `iterations=2` are allowed but were not reached in 179 executions.

## Findings
### F1. A job killed while it starts reports FAILED instead of KILLED — BUG-SC
- Test: `tests/FindingKilledJobReportsFailedTest.kt` (also scenario 3 of `tests/WorkerCallableKillTest.kt`).
  Logs: `out/logs/io.kestra.worker.processors.internals.FindingKilledJobReportsFailedTest.{classic,sc,jmm}.log`.
- Scenario and results (the same table in all three checkers):
  ```
  | kill(): void | call(): FAILED |
  ```
  `kill()` is `job.kill(State.Type.KILLED)`; `call()` runs the job, whose `doCall()` returns `SUCCESS`.
  In a sequential run `call()` returns `KILLED` (kill first) or `SUCCESS` (job first), never `FAILED`.
  Times: classic FAIL 9612 ms, sc FAIL 5585 ms, jmm FAIL 8995 ms.
- Explanation: `kill(state)` writes the `volatile` flag `killRequested` (AbstractWorkerCallable.java:123) before the
  `volatile` field `killedState` (line 127). `call()` reads `killRequested` (line 78) and then `killedState`
  (line 79), and maps a missing state to `FAILED`. A thread switch between lines 123 and 127 lets `call()` see the
  flag without the state. The classic trace: `killRequested = true` (123), switch; `call()` runs lines 72, 73, 78
  (`true`), 79 (`null`), 90 and returns `FAILED`; then `killedState = KILLED` (127) and
  `shutdownLatch.getCount()` is 0 (132), so there is no interrupt either. No reordering is needed.
- Reachable in the worker: `AbstractWorkerJobProcessor.callJob` publishes the callable (line 80) and then reads
  `pendingInterruptState` (line 83). A kill command calls `interrupt(KILLED)` (`ExecutionKilledManager.java:109`,
  through `interruptAction = this::interrupt`, line 37), which writes `pendingInterruptState` (line 135) and then
  reads the callable (line 136). When the job's thread reads `null` at line 83, the killing thread sees the callable
  at line 136 and calls `kill(KILLED)` on it, while the job's thread goes on to `call()` (line 96, through
  `WorkerSecurityService.callInSecurityContext`). `WorkerTaskProcessor` stores the returned state in the attempt
  (`state = callJob(workerTaskCallable)`, WorkerTaskProcessor.java:399; `.withState(state)`, line 410), and
  `allowFailure` and retries act on `FAILED` (line 242). The same race turns a fail-fast interrupt with
  `CANCELLED` (the Javadoc at AbstractWorkerJobProcessor.java:129-133) into `FAILED`.
- Contract: AbstractWorkerCallable.java:117-121: "Interrupts the running job. If {@code state} is non-null, the job
  is marked to eventually report that state as its outcome instead of the one {@link #doCall()} would otherwise
  produce." AbstractWorkerJobProcessor.java:129-133: "Interrupts the currently running job, marking it to report
  {@code state} as its outcome." The comment at AbstractWorkerCallable.java:124-125 names this exact outcome as the
  one to avoid: "writing it would clear a concurrent real kill and make a KILLED job report FAILED."
- Hardware: not needed. This is an interleaving bug (`classic` finds it), so any JVM can show it when the killing
  thread is descheduled between two adjacent volatile writes. The window is short.
- Release: `io.kestra:worker:2.1.0` (Java 25, not runnable here) has the same order. A small class-file reader
  (Python, not a JVM) shows `kill(State$Type)` doing `putfield killRequested` before `putfield killedState`, and
  `call()` doing `getfield killRequested` before `getfield killedState`. In 1.3.50 the code is different: a
  `volatile boolean killed` in `io.kestra.worker.AbstractWorkerCallable`, and no guard in `call()`. There, a kill
  that arrives before `currentThread` is set is lost. F1 sits in the guard (lines 76-80) that closed that loss.
- Upstream: not found. Related, not reporting it: #16147 ("close race between kill event and callable
  registration", merged 2026-05-20) added the guard at the start of `call()`; #19537 (merged 2026-09-18, the
  trigger timeout kill) is the only pull request whose text mentions `killedState`. Searched with GitHub's issue
  search (GET) for `killRequested`, `killedState`, "killed FAILED instead of KILLED" and "kill before
  currentThread".
- Fix (not applied): write `killedState` before `killRequested` in `kill(state)`, or keep both in one atomic field.
- Confidence: high. Three checkers, a two-step trace, and the reachability argument through the processor's
  hand-off. It would be higher with a worker-level reproduction, which needs the 2.x worker on a JDK 25.

## Tool gaps and limitations met
- No new tool gap, and no pitfall of `GUIDE-RUN3.md` §6 met.
- L26 (lock-heavy code is slow under `sc`/`jmm`, partly fixed): `ServiceLifecycleTest` and `WorkerLoopTest` time
  out under `sc` and `jmm` at 1000 and 3000 invocations. With 100 and 200 invocations both pass under `jmm` with
  real execution counts (the Small tests).
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` appears in every `WorkerLoop` log (all three
  checkers). These are the captured fields of the hidden lambda classes of the litmus programs' `thread { … }`
  blocks. They are final and written before the threads start, and the explored outcomes are correct, so the
  warning had no visible effect.

## Notes
- **JDK 21 and a mixed classpath** (see the top): the tested classes come from the pinned commit; the `core` classes
  they use come from release 1.3.50 (compared above).
- **ServiceLifecycleTest `classic` failure: BY-DESIGN.** Minimized history: Thread 1 runs `stop(); start()`,
  Thread 2 runs `stop()`, and afterwards `check()` gives `TERMINATED_GRACEFULLY created=true teardown=resource`.
  Thread 2's `stop()` wins the CAS on `stopped` (AbstractService.java:132) and is preempted in
  `setState(TERMINATING)` (line 133), before `lifecycleGuard.beginStop` (line 138). Thread 1's `stop()` fails the
  same CAS and returns at once. Its `start()` then passes `beginStart` (ServiceLifecycleGuard.java:53), because no
  stop has reached the guard yet. The startup creates the resource; `onStarted`'s `RUNNING` is dropped by
  `setState`, because `stopped` is set (line 48). Thread 2 then runs `beginStop` (phase `STARTED`, no wait), and
  `doStop()` sees the resource. In every sequential order a completed `stop()` refuses the later `start()`, so the
  history is not linearizable. But nothing leaks: the teardown sees the resource, and `RUNNING` is never published,
  which is what the guard documents (ServiceLifecycleGuard.java:15-31, AbstractService.java:73-89). The only thing
  that breaks is that an idempotent second `stop()` returns before the first one refuses startups, and nothing
  promises that `stop()` blocks (`Service.close()`: "Closes this service.").
- Not tested, read only: `WorkerTaskCallable.kill(state)` calls `task.kill()` (WorkerTaskCallable.java:48) before
  `super.kill(state)` (line 52). A task that reacts to its plugin's kill by throwing (a killed Docker container makes
  the job thread see a non-zero exit) reaches `exceptionHandler` (AbstractWorkerCallable.java:141) before
  `killedState` is written, and reports `FAILED`. That window is wider than F1's and has the same fix direction:
  record the state before anything observable happens.
- `tests/KestraWorkerSupport.kt` holds the fakes: `FakeRunContext` (only `logger()` works, a NOP logger; every
  other method throws) and `InstantJob`, a callable whose `doCall()` returns `SUCCESS` and whose `interrupt()` does
  nothing. The real `interrupt()` would interrupt a Lincheck thread, and a job that finishes at once ignores an
  interrupt anyway.
- `upstream/` and `upstream-dl/` are deleted (the commit is in `coordinates.txt`).
