# linkedin/parseq — com.linkedin.parseq:parseq:4.0.1

JDK 17. 4.0.1 is the newest release on Maven Central (2020-04-23). On the default branch (`master`, read on
2026-12-08) `SettablePromiseImpl`, `SerialExecutor` and `Continuations` are identical to 4.0.1. `BaseTask` differs only
in its tracing code (`isTracingEnabled`, `setNative*Nanos`), not in the state machine.

## Scope
ParSeq's shared-memory code has no relaxed accesses at all. The grep of `GUIDE.md` §3a finds no `lazySet`, `putOrdered*`,
`VarHandle`, `Unsafe` or field updaters. Every cross-thread field is `volatile`, an `Atomic*`, or guarded by a monitor
or a `CountDownLatch`. The only plain mutable fields are thread-confined: `Continuations.Continuation`
(a `ThreadLocal`), `IdGenerator.Chunk` (a `ThreadLocal`), and `FusionTraceContext._surrogate` and the
`ExecutionMonitor` counters, both used by a single thread. `ShallowTraceBuilder._attributes` is guarded by
`synchronized`. So `jmm` could only differ from `sc` through a missing happens-before edge that a *client's* plain data
depends on. The tests were built to catch exactly that: the executor's runnables use plain fields.
I tested three structures, in order of how much other code depends on them:

1. `com.linkedin.parseq.promise.SettablePromiseImpl` (created by `Promises.settable()`). Every task's result is one of
   these. It is resolved under a monitor and has volatile `_value`/`_error` and a `CountDownLatch` as the "done" flag.
   Listeners are notified outside the lock. Contracts: `Promise.addListener` says "If the promise has already been
   resolved then the listener is notified immediately" (`Promise.java:105-106`). `Settable.done/fail` say
   "@throws PromiseResolvedException if the promise already has a value set" (`Settable.java:12`, `:24`).
   `Promise.get` "raises a PromiseUnresolvedException" when unresolved (`Promise.java:38-39`).
2. `com.linkedin.parseq.internal.SerialExecutor`, the per-plan executor that runs all tasks of a plan. Its Javadoc says
   "1. Only one Runnable may be executed at a time 2. The completion of a Runnable happens-before the execution of the
   next Runnable" (`SerialExecutor.java:28-29`). The deactivation listener "is executed sequentially with respect to
   other Runnables executed by this Executor" (`SerialExecutor.java:215`). I tested it with both loops
   (`DrainingExecutorLoop`, the Engine default, and `NonDrainingExecutorLoop`) and both task queues
   (`LIFOBiPriorityQueue`, the Engine default, and `FIFOPriorityQueue`). A direct executor runs the loop in the
   submitting thread.
3. `com.linkedin.parseq.BaseTask`, the task state machine: an `AtomicReference<State>` moved by CAS
   (INIT → RUN → PENDING → DONE, or INIT/PENDING → DONE by `cancel`), under concurrent `contextRun`, `cancel` and
   `setPriority`. One task can be reached through several plans ("this is possible when task was cancelled or has been
   executed multiple times", `BaseTask.java:216`), and `cancel` may come from any thread. `Cancellable.cancel` says
   "@return true iff the object was successfully cancelled as a result of this invocation. Subsequent calls to cancel
   will always return false" (`Cancellable.java:26-32`).

Left out:
- `Engine` and `PlanContext`: CAS state machines of the same kind as `BaseTask`, but they need an executor, a timer, a
  `ConcurrentHashMap`-based rate limiter and the whole plan machinery.
- `CachedLoggerFactory`: a one-line wrapper over `ConcurrentHashMap.computeIfAbsent`.
- `FIFOPriorityQueue` and `LIFOBiPriorityQueue` on their own: thin wrappers over `PriorityBlockingQueue` and
  `ConcurrentLinkedDeque`, with no documented linearizability. They are covered as the queues of `SerialExecutor`.
- `IndirectDelayedExecutor`: a CAS on an `AtomicReference`. Its plain `_commandRef` field is published through the
  scheduler's queue and the final field of `IndirectCancellable`.
- `ExecutionMonitor`: starts its own thread and reads the clock.
- `ShallowTraceBuilder` and `TraceBuilder`: trace data, all volatile or `synchronized`, with `System.nanoTime`.
- `CountDownPromiseListener` and `FastFailCountDownPromiseListener`: an `AtomicInteger` and a check of `isDone()` whose
  race is caught by a `PromiseResolvedException`. I read them and found no racy path.
- `Continuations`: `ThreadLocal`, behind a static switch that is off by default.

The library holds no copy of a structure the first run tested (no JCTools, Agrona or ConcurrentLinkedHashMap code).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SettablePromiseTest | com.linkedin.parseq.promise.SettablePromiseImpl | done, fail, get, isDone, isFailed, addListener; `@Validate`: every listener notified once, after resolution, with the final value | PASS | not run | PASS | NO-FINDING |
| BaseTaskStateTest | com.linkedin.parseq.BaseTask (synchronous subclass `CountingTask`) | contextRun, cancel, setPriority, getPriority; `@Validate`: run() at most once, at most one successful cancel, final state matches | PASS | not run | PASS | NO-FINDING |
| BaseTaskStateTest, first version (custom scenario 2 had no post part) | com.linkedin.parseq.BaseTask | same | PASS | FAIL | FAIL | TOOL-GAP (F1: LINCHECK-FALSE-POSITIVE) |
| com.linkedin.parseq.internal.SerialExecutorLitmusTest | com.linkedin.parseq.internal.SerialExecutor + LIFOBiPriorityQueue / FIFOPriorityQueue | litmus: two threads each execute one runnable that updates plain fields, then join | not run (final version); PASS for the earlier versions, which include the FIFO variant | not run | PASS (both loops over LIFOBi, explored exhaustively: 138 consistent executions each) | NO-FINDING |
| SerialExecutorLitmusTest, earlier versions | same, with 3 threads (2 + 1 runnables) and nonDraining + FIFOPriorityQueue | litmus | PASS | TIMEOUT | TIMEOUT | TOOL limitation (lock-heavy PriorityBlockingQueue, L26) |

Settings:
- `SettablePromiseTest` and `BaseTaskStateTest`: custom scenarios (1 and 2), then 8 random scenarios of 2 threads × 2
  operations, 1 before and 1 after, with up to 1000 invocations each. `jmm` took 50 s and 43 s; the explicit `classic`
  runs took 90 s and 63 s. All 9 and all 10 scenarios passed.
- `SerialExecutorLitmusTest`: `explore` with at most 1000 executions per variant. Both variants were exhausted
  (161 invocations: 138 consistent, 23 inconsistent). Every consistent execution gave
  `Outcome(runs=2, mask=5, overlaps=0, deactivated=true, errors=0)`. `sc` was not run because `jmm` passed. Under `jmm`
  the number of consistent executions is the same as under `sc` in the earlier run (138), so the plain probe fields
  gave the relaxed model no extra executions.

Logs:
- Final runs: `out/logs/SettablePromiseTest.{jmm,classic}.log`, `out/logs/BaseTaskStateTest.{jmm,classic}.log` and
  `out/logs/com.linkedin.parseq.internal.SerialExecutorLitmusTest.jmm.log`.
- Earlier runs: `out/logs/toolgap-validate-without-post/` (F1), `out/logs/timeout-3threads-3000inv/` and
  `out/logs/nondraining-fifo-timeout/`.

## Findings
No library candidates.

### F1. `@Validate` runs without a join of the parallel threads when a scenario has no post part — LINCHECK-FALSE-POSITIVE (tool)
- Test: the first version of `tests/BaseTaskStateTest.kt`, whose second custom scenario had no `post { … }` part.
  Logs: `out/logs/toolgap-validate-without-post/BaseTaskStateTest.{jmm,sc,classic}.log`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | setPriority(2): true | contextRun(): void |
  | getPriority(): 2 | getPriority(): 2 |
  | consistentFinalState(): IllegalStateException ("run task not done with its value") | |

  Both `sc` and `jmm` fail this way; `classic` passes all 10 scenarios.
- Explanation: thread 2's `contextRun` finished the task. It resolved the promise in
  `SettablePromiseImpl.finalizeResult` (line 127, `_valueLatch.countDown()`), which is a CAS 1 → 0 of the AQS `state`
  (graph event `T1:174`). The validation function then runs on thread 0, right after `T0:37 ThreadFinish [0]`. It reads
  `state = 1` from the initial value (`T0:67`, `rf: T-1:0`), so `isDone()` is false. Its happens-before frontier is
  `T-1:0, T1:80`: it reaches thread 2 only through reading the `runs` counter, never through thread 2's
  `ThreadFinish` (`T1:257`). The checker therefore treats the validation function as concurrent with the parallel part.
  Cause, from the Lincheck sources at `64b0c39d`:
  - `EventStructureStrategy.beforePart` adds the thread-join event only for `ExecutionPart.POST`
    (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:475-479`).
    `VALIDATION` falls into `else -> {}`.
  - `ExecutionScenarioRunner.runInvocation` calls `beforePart(POST)` only when a post part exists
    (`runner/ExecutionScenarioRunner.kt:328-332`). It then runs the validation function on thread 0 (`:334-341`;
    `VALIDATION_THREAD_ID = 0`, `scenario/ExecutionScenario.kt:152`).
  - Random scenarios with `operationsAfter ≥ 1` and custom scenarios with a post part are not affected.
- Contract: none violated by ParSeq. On a real JVM the validation function runs after all threads have been joined.
- Fix in the test: every custom scenario now has a post part. The final `BaseTaskStateTest` passes `jmm` and `classic`.
- Confidence: high (read in the code; the graph shows the missing join edge). Not reduced to a separate reproducer
  (scout mode).

## Tool gaps and limitations met
- **F1**: a validation function with no post part has no happens-before edge from the parallel threads in the
  event-structure checker, which gives a false failure under `sc` and `jmm`. New; not in
  `LINCHECK-OPEN-DEFECTS.md`. Workaround: give every custom scenario a post part.
- **TIMEOUT on lock-heavy code (L26)**:
  - The first `SerialExecutorLitmusTest` (3 threads, 2 + 1 runnables, 3000 executions per variant) printed nothing
    within 120 s under `sc` or `jmm`.
  - With 2 threads, the draining loop over `LIFOBiPriorityQueue` was explored exhaustively in seconds, but the
    non-draining loop over `FIFOPriorityQueue` (`PriorityBlockingQueue`, a `ReentrantLock`) did not finish its
    exploration within 150 s.
  - So the FIFO queue is checked by `classic` only (PASS, `out/logs/nondraining-fifo-timeout/`), and the final
    `sc`/`jmm` runs use `LIFOBiPriorityQueue` for both loops.
- `[WARN] Failed to get object field offset for field arg$1/arg$2/arg$3` appears for capturing lambdas created inside the
  checked code: the `PromiseListener` lambda in `SettablePromiseTest.addListener` and the `thread { … }` bodies of the
  litmus test. This is the hidden-class field-offset warning of L16. It caused no failure. The fields it concerns are
  the lambdas' final captured arguments, so no relaxed behaviour of the library is hidden by it.

## Notes
- **By design, not tested:** `SettablePromiseImpl.isDone()` and `await(time, unit)` can disagree. The value latch is
  counted down inside the lock (`SettablePromiseImpl.java:127`). The await latch is counted down only after all
  listeners have run (`:117-118`). So `await(0, …)` can return `false` after `isDone()` returned `true`. Upstream
  commit `c3d6da68ec` (2012) chose this: "Updated SettablePromiseImpl to wait for all listeners to be notified before
  releasing the waiting thread." `Settable.done` documents that listeners may run after `done` returns
  (`Settable.java:7-9`).
- **By design, kept out of the linearizability check:** `BaseTask.cancel` returns `false` while the task is RUN
  ("A task in this state in not cancellable", `BaseTask.java:65`). It returns `true` in PENDING, after `run()` has
  returned (`:72`). Exposing `isDone()` or the run count as operations would turn both into non-linearizable
  histories. They are documented, so the test checks them in the validation function instead.
- `BaseTaskStateTest` cancels with an `EarlyFinishException` root reason. This keeps `traceFailure` from calling
  `printStackTrace` (`Exceptions.java:55-60`), which would be slow under the checker. Library classes are warmed up
  in each test class's companion `init`, outside the checker.
- The objects under test (`Promises.settable()`, `CountingTask`) are created in the test constructor. That constructor
  runs untracked, so `IdGenerator`'s static `ThreadLocal`/`AtomicLong` are never touched inside the checked code. The
  litmus test creates everything inside the `explore` block.
- Upstream issue search (GET, "race OR concurrency OR happens-before") found nothing about these classes.
- `hunt-*` calls used: 13 of 18 (1 fetch, 4 compiles, 8 runs).
