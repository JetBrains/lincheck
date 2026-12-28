# apache/spark — org.apache.spark:spark-core_2.13:4.3.0 (+ spark-network-common, spark-common-utils 4.3.0; one master file)

JDK 17. 4.3.0 is the newest release on Maven Central (tag `v4.3.0`, commit `98bc0212c947`). The tested 4.3.0 files
(`BlockInfoManager.scala`, `TaskContextImpl.scala`, `KeyLock.scala`) are identical at the tag; `BlockInfoManager.scala`,
`KeyLock.scala`, `BestEffortLazyVal.java` and `TransientBestEffortLazyVal.java` are also unchanged on the pinned master
commit `8aa711ca`. `TaskContextImpl.scala` changed on master after 4.3.0 (SPARK-60222); that master file was compiled
too and tested as a second version (source "mixed"). Jars fetched with `HUNT_INTRANSITIVE=1`; the shaded Guava
(`org.sparkproject.guava`, used for `Striped` and `ConcurrentHashMultiset`) is inside `spark-network-common`.
16 of the 18 `hunt-*` calls were used, no jcstress run.

## Scope
The production JVM code of `spark-core` and `spark-network-common` (the brief's modules), plus `spark-common-utils`.
Survey: the §2 pattern over the three 4.3.0 sources jars (869 `.java`/`.scala` files); the top 70 files by count were
read or skimmed (inventory below), with a separate grep for relaxed accesses (`lazySet|setRelease|getAcquire|
getOpaque|VarHandle|FieldUpdater|putOrdered`), which finds only `BestEffortLazyVal`, `TransientBestEffortLazyVal` and
non-concurrent uses (`SerializationDebugger`, `GcmTransportCipher`, protobuf). Spark has no hand-written lock-free
data structure; its own coordination is lock-based. Four structures were tested, most valuable first:

- `storage.BlockInfoManager`: the readers-writer lock of every block of the block manager (own lock manager on a
  `ConcurrentHashMap` of wrappers and striped `ReentrantLock`s + `Condition`s; "This class is thread-safe", line 163).
  One custom scenario modelled on Spark's own `BlockInfoManagerSuite` test "removing a block causes blocked callers to
  receive None", and a random test of the whole lock protocol (each scenario thread its own task).
- `TaskContextImpl`: the task listener state machine (completion, failure, interrupt listeners; one invoking thread at
  a time). Two custom scenarios on 4.3.0. The same two scenarios on the master version (`scala-src/`, compiled as
  `TaskContextImplFixed`, only the class and companion names changed) check the upstream fix.
- `util.KeyLock`: a lock per key from `ConcurrentHashMap.putIfAbsent` and `wait`/`notifyAll`.
- `util.BestEffortLazyVal` and `util.TransientBestEffortLazyVal`: lock-free lazy values (volatile field set with
  `VarHandle.compareAndSet`), tested together in one class.

Left out (details in the inventory): classes that start their own threads (`EventLoop`, `AsyncEventQueue`,
`LiveListenerBus`, `ReadAheadInputStream`, `UninterruptibleThread`), need a running RPC environment, network or
SparkContext (`Outbox`, `Inbox`, `TransportClientFactory`, `TransportResponseHandler`, schedulers, `MapOutputTracker`,
coordinators), or are a single lock around plain state (`ExecutionMemoryPool`, `StorageMemoryPool`, `PartialResult`,
`OutputCommitCoordinator`). `ExecutionMemoryPool`'s fair-share `acquireMemory` blocks and grants amounts that depend on
timing, so it has no sequential specification. Statistics (`ExecutorMetricsPoller` peaks) are approximate by nature.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| org.apache.spark.storage.BlockInfoManager | lock | `ConcurrentHashMap` of wrappers; shaded Guava `Striped.lock(1024)` `ReentrantLock` + `Condition` per block id; per-task `ConcurrentHashMap` / `ConcurrentHashMultiset` bookkeeping | tests/FindingBlockInfoRemovedBlockReadLockTest.kt, tests/BlockInfoManagerTest.kt |
| org.apache.spark.TaskContextImpl | listeners | `synchronized` + volatile `listenerInvocationThread` (one invoking thread), `java.util.Stack`s of listeners | tests/FindingTaskContextCompletionSkippedTest.kt, tests/FindingTaskContextFailureListenerLostTest.kt; master version: tests/TaskContextFixedTest.kt, tests/TaskContextFixedLateListenerTest.kt |
| org.apache.spark.util.KeyLock | lock | `ConcurrentHashMap.putIfAbsent` of a monitor object + `wait`/`notifyAll` | tests/KeyLockTest.kt |
| org.apache.spark.util.BestEffortLazyVal, TransientBestEffortLazyVal | lazy init | volatile `cached` + `VarHandle.compareAndSet`, volatile `compute` | tests/BestEffortLazyValTest.kt |
| org.apache.spark.util.LazyTry | lazy init | Scala `lazy val` (compiler-generated locking) + volatile `materialized` flag | no: the flag only decides whether a suppressed exception is added (documented); the rest is a Scala `lazy val` |
| org.apache.spark.memory.ExecutionMemoryPool | pool | `synchronized` on the MemoryManager + `wait`/`notifyAll` | no: fair-share heuristic whose grants depend on timing (no sequential specification); blocking acquire; one lock |
| org.apache.spark.memory.StorageMemoryPool, UnifiedMemoryManager | pool | `synchronized` on the MemoryManager | no: one lock around counters; eviction needs MemoryStore and BlockManager |
| org.apache.spark.memory.TaskMemoryManager | pool | `synchronized` + `BitSet` page table | no: needs a MemoryManager, MemoryConsumers and (off-)heap pages |
| org.apache.spark.storage.memory.MemoryStore | cache | `synchronized` `LinkedHashMap` + memory-manager lock; evicts through BlockInfoManager | no: needs BlockManager, SerializerManager; its eviction (lines 499-521) is one of the removers of F1 |
| org.apache.spark.util.EventLoop | event bus | `LinkedBlockingDeque` + own thread + `AtomicBoolean` | no: starts its own thread |
| org.apache.spark.scheduler.AsyncEventQueue | event bus | `LinkedBlockingQueue` + dispatch thread, `AtomicLong` counters | no: starts its own dispatch thread |
| org.apache.spark.scheduler.LiveListenerBus | event bus | `AtomicBoolean` started/stopped, `CopyOnWriteArrayList` of queues, `synchronized` buffering before start | no: starts AsyncEventQueue threads |
| org.apache.spark.rpc.netty.Outbox | queue | `synchronized` + `draining` flag over a `LinkedList` | no: needs NettyRpcEnv and its connection executor |
| org.apache.spark.rpc.netty.Inbox | queue | `synchronized` message list and active-thread count | no: needs Dispatcher and RpcEndpoint |
| org.apache.spark.network.client.TransportResponseHandler | registry | `ConcurrentHashMap`s of callbacks, volatile `streamActive`, `AtomicLong` | no: needs a Netty `Channel`; delegates to CHM |
| org.apache.spark.network.client.TransportClientFactory | pool | `synchronized` per pool slot, volatile client array, `ConcurrentHashMap` | no: opens real connections |
| org.apache.spark.network.server.OneForOneStreamManager | registry | `AtomicLong` ids, `ConcurrentHashMap` of streams, plain `curChunk` | no: chunks of a stream are fetched on its one Netty channel; no promise for concurrent `getChunk` |
| org.apache.spark.executor.ExecutorMetricsPoller | counter | `ConcurrentHashMap.compute` + `AtomicLongArray` peaks | no: metric peaks are statistics (approximate) |
| org.apache.spark.partial.PartialResult | future | `synchronized` + `wait`/`notifyAll` | no: every access under the instance lock |
| org.apache.spark.scheduler.JobWaiter | future | `AtomicInteger` + `Promise`, `synchronized` result handler | no: delegates to the Scala `Promise` |
| org.apache.spark.io.ReadAheadInputStream | buffer | `ReentrantLock` + `Condition` + `AtomicBoolean`s, own read-ahead executor | no: starts its own single-thread executor |
| org.apache.spark.util.UninterruptibleThread | lock | `synchronized` interrupt lock in a `Thread` subclass | no: is a thread |
| org.apache.spark.util.ManualClock | other | `synchronized` + `notifyAll` | no: test utility |
| org.apache.spark.util.IdGenerator | id generator | one `AtomicInteger` | no: a single atomic |
| org.apache.spark.MapOutputTracker | cache | `ConcurrentHashMap`s, `ReentrantReadWriteLock`, `LinkedBlockingQueue` + thread pool | no: needs RPC endpoints and the broadcast manager |
| org.apache.spark.scheduler.OutputCommitCoordinator | registry | `synchronized` per-stage state | no: one lock; RPC endpoint |
| org.apache.spark.scheduler.TaskSchedulerImpl, DAGScheduler, CoarseGrainedSchedulerBackend | scheduler | `synchronized`, event loops, thread pools | no: need a SparkContext and cluster backend |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm`, then `sc` if `jmm` does not pass, then `classic` if `sc` does not
pass; for the master `TaskContextImpl` scenario that passed `sc`, `classic` was run explicitly (addendum B2).
Custom scenarios: one per class, up to 5000 invocations. Random tests: 2 threads × 3 operations, 1 before, 1 after,
10 × 1000 (`BlockInfoManagerTest`); 3 threads × 2 operations, 0 before, 1 after, 8 × 1000 (`KeyLockTest`,
`BestEffortLazyValTest`).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingBlockInfoRemovedBlockReadLockTest | org.apache.spark.storage.BlockInfoManager | lockNewBlockForWriting(0); removeBlock(0) ‖ lockForReading(1); taskLockCount(1), blocks() | FAIL | FAIL (internal NPE, then "hung"; tool gap G2) | FAIL | BUG-SC (F1) |
| BlockInfoManagerTest | org.apache.spark.storage.BlockInfoManager | lockNewBlockForWriting, lockForReading, lockForWriting, unlock, downgradeLock, removeBlock (per-task, non-blocking), exists | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1, found again) |
| FindingTaskContextCompletionSkippedTest | org.apache.spark.TaskContextImpl (4.3.0) | markTaskCompleted ‖ markInterrupted (failing interrupt listener); listenersRun | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingTaskContextFailureListenerLostTest | org.apache.spark.TaskContextImpl (4.3.0) | markTaskCompleted (failing completion listener) ‖ addTaskCompletionListener; listenersRun | FAIL | FAIL | FAIL | BUG-SC (F3) |
| TaskContextFixedTest | org.apache.spark.TaskContextImpl (master 8aa711ca, as TaskContextImplFixed) | the scenarios of F2 and F3 | FAIL (false livelock in F2's scenario; tool gap G1) | TIMEOUT | TIMEOUT | TOOL-GAP |
| TaskContextFixedLateListenerTest | org.apache.spark.TaskContextImpl (master 8aa711ca, as TaskContextImplFixed) | the scenario of F3 | PASS | PASS | TIMEOUT | NO-FINDING (fix of F3 confirmed) |
| KeyLockTest | org.apache.spark.util.KeyLock | withLock(key) { counter++ } | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| BestEffortLazyValTest | org.apache.spark.util.BestEffortLazyVal, TransientBestEffortLazyVal | apply, applyTransient | not run | not run | PASS | NO-FINDING |
| ToolGapTimedWaitDeadlineTest | (Lincheck) timed `Object.wait` in a `System.nanoTime()` deadline loop | waitForDone ‖ setDone | FAIL | FAIL | FAIL | TOOL-GAP (G1) |

Execution counts of the passes: `BestEffortLazyValTest.jmm` 8 scenarios, 4656 invocations, exploration exhausted in 6
of 8 (fewest 22); `KeyLockTest.classic` 8 scenarios, 8000 invocations; `TaskContextFixedLateListenerTest.sc` 56
invocations, exhausted; `TaskContextFixedLateListenerTest.classic` 5000 invocations.

## Findings

### F1. `BlockInfoManager.lockForReading` racing with `removeBlock` returns a read lock on the removed block — BUG-SC
- Test: `tests/FindingBlockInfoRemovedBlockReadLockTest.kt`; logs: `out/logs/FindingBlockInfoRemovedBlockReadLockTest.{classic,sc,jmm}.log`.
  The random `BlockInfoManagerTest.classic` found the same race on its own (scenario 2 of 10, minimized to
  `lockNewBlockForWriting(1); removeBlock(1) ‖ lockForReading(2): true`). Write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (classic and jmm; sc crashed inside the checker, G2):

  | Thread 1 (task 0) | Thread 2 (task 1) |
  |---|---|
  | *init:* lockNewBlockForWriting(0): true | |
  | removeBlock(0): void | lockForReading(1): true |
  | *post:* taskLockCount(1): 1 | |
  | *post:* blocks(): 0 | |

  Every task runs with its own thread-local `TaskContext`, as in `BlockInfoManagerSuite.withTaskId`.
  `lockForReading(blocking = false)` must return `None` in both orders: before the removal task 0 holds the write
  lock, after it the block does not exist.
- Explanation: `acquireLock` looks the wrapper up (`BlockInfoManager.scala:300`) and then takes the wrapper's striped
  lock (line 304, `withLock` line 127); it never re-checks that the wrapper is still in `blockInfoWrappers`.
  `removeBlock` takes the same lock (lines 325, 329), removes the wrapper (line 642) and resets the orphaned
  `BlockInfo` to `readerCount = 0`, `writerTask = NO_WRITER` (lines 646-647). The classic trace switches right after
  task 1's lookup; task 1 waits for the lock, task 0 finishes the removal, and task 1 then finds `writerTask ==
  NO_WRITER` and takes a read lock on the orphan (lines 356-359). The striped lock is designed to outlive the info
  object (comment at lines 191-198), which is what makes the stale wrapper lockable. `lockForWriting` shares
  `acquireLock` and can return a write lock on a removed block the same way; the blocking variants are affected when
  the lookup comes before the removal and the lock after it. Consequence (from the code, not run):
  `BlockManager.getLocalValues` (line 1153) finds no data and calls `handleLocalReadFailure` → `releaseLock` →
  `unlock`, which throws "block does not exist" (`BlockInfoManager.scala:325-327, 448`); `releaseAllLocksForTask` at the
  end of the task throws again (line 560).
- Contract: "@return None if the block did not exist or was removed (in which case no lock is held), or Some(BlockInfo)
  (in which case the block is locked for reading)" (`BlockInfoManager.scala:347-348`); "This class is thread-safe"
  (line 163). Spark's own test "removing a block causes blocked callers to receive None" (master
  `core/src/test/scala/org/apache/spark/storage/BlockInfoManagerSuite.scala:346-366`) asserts `None` for a reader and a
  writer racing with `removeBlock`, and only avoids this interleaving with `Thread.sleep(300)  // Hack to try to
  ensure that both future tasks are waiting` (line 360).
- Hardware: not needed; an ordinary interleaving.
- Upstream: not found. GitHub PR search (`BlockInfoManager` with `removed`, `race`, `acquireLock`) and a JIRA search
  for `BlockInfoManager` (28 issues; the related ones are SPARK-38675 / SPARK-50771 / SPARK-53807, the
  `unlock` vs `releaseAllLocksForTask` races) find nothing about a stale wrapper. The code has been this way since the
  fine-grained locking of SPARK-37356 (apache/spark#34632, Spark 3.3) and is unchanged on master `8aa711ca`.
- Confidence: high (classic interleaving with a trace that stops at the named lines; the contract is the method's own
  Scaladoc and Spark's own test).

### F2. `TaskContextImpl`: task completion racing with a kill whose interrupt listener throws skips the completion listeners (or the failure listeners) — BUG-SC
- Test: `tests/FindingTaskContextCompletionSkippedTest.kt`; logs: `out/logs/FindingTaskContextCompletionSkippedTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (listeners: completion C, failure F, interrupt I which throws):

  | Thread 1 (task thread) | Thread 2 (kill thread) |
  |---|---|
  | markTaskCompleted(): void | markInterrupted(): void |
  | *post:* listenersRun(): C=0 F=1 I=1 overlap=false (classic) | |
  | *post:* listenersRun(): C=1 F=0 I=1 overlap=false (sc, jmm) | |

  Expected in both orders: C=1 F=1 I=1.
- Explanation: `invokeListeners` lets one thread at a time run listeners and makes any other thread return at once
  (`TaskContextImpl.scala:349-359`, `return` at line 352); the registered thread only drains the stack it was called
  for (lines 361-374). `markInterrupted` turns the failing interrupt listener into `markTaskFailed` (lines 438-447),
  which runs the failure listeners through `invokeListeners` (lines 200-205, 291-297); `markTaskCompleted` runs the
  completion listeners through it (line 237). Classic trace: the kill thread holds the slot while F runs, and the task
  thread's `markTaskCompleted` returns at line 352 without running C. The experimental checkers found the mirror
  order (the task thread holds the slot while C runs, the kill thread's failure invocation returns at line 352).
- Contract: completion listeners "will be called in all situations - success, failure, or cancellation"
  (`TaskContext.scala:117-118`); failure listeners are "executed on task failure" (line 168), and an interrupt
  listener's exception "will mark the task as failed" (line 199).
- Hardware: not needed; an interleaving of `synchronized` blocks.
- Upstream: known and fixed on master only: SPARK-60222 (apache/spark#59663, commit `ff82f3a67e`, 2026-10-31),
  whose description names this case ("`markTaskCompleted` returns without running the completion listeners, and the
  other thread only drains its own stack"). Not in 4.3.0 and not on `branch-4.3` (the branch's history of the file shows SPARK-60554, 60556,
  60567 and 60992, none of them in the 4.3.0 sources, and no SPARK-60222). The master code could not be checked on this scenario: its
  handover wait hits tool gap G1.
- Confidence: high that 4.3.0 behaves so (all three checkers, upstream's own description); the finding is a known,
  already fixed (unreleased) bug.

### F3. `TaskContextImpl`: a failing completion listener lets another thread take over the listeners — its exception goes to that thread and the task succeeds, or listeners run concurrently — BUG-SC
- Test: `tests/FindingTaskContextFailureListenerLostTest.kt`; logs: `out/logs/FindingTaskContextFailureListenerLostTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (completion listeners C0 and C1, C1 runs first and throws; failure listener F; the other
  thread adds C2):

  | Thread 1 (task thread) | Thread 2 (other task thread) |
  |---|---|
  | markTaskCompleted(): void | addTaskCompletionListener(): TaskCompletionListenerException (classic) |
  | markTaskCompleted(): TaskCompletionListenerException | addTaskCompletionListener(): void (sc, jmm) |
  | *post:* listenersRun(): C0=1 C1=1 C2=1 F=1 overlap=false (classic) / overlap=true (sc, jmm) | |

  Expected in both orders: `markTaskCompleted` throws C1's exception, `addTaskCompletionListener` returns normally,
  every listener runs once and no two run at the same time.
- Explanation: `markTaskCompleted` sets `completed` (line 225) in one `synchronized` block and claims the slot in
  another (lines 237, 349-358). `addTaskCompletionListener` pushes and reads `completed` (lines 126-135) and, seeing
  `true`, runs the completion listeners itself (lines 136-138). Classic trace: the other thread runs C2, C1 (throws),
  F and C0 and throws the `TaskCompletionListenerException` (lines 430-435); the task thread then claims an empty
  stack and returns normally, so `runTaskWithListeners` (`TaskContext.scala:257-260`) reports success. Second window
  (sc, jmm): when C1 throws, the invoking thread clears `listenerInvocationThread` without the lock (line 415), runs
  the failure listeners and re-claims only if the slot is free (lines 419-424); the other thread claims it meanwhile
  and drains the completion stack while the first thread goes on popping (line 374) — two completion listeners run at
  the same time. If the claim comes before `markTaskFailed` reaches `invokeListeners`, F is skipped (as in F2).
- Contract: "Listeners are guaranteed to execute sequentially" (`TaskContext.scala:124`); "Exceptions thrown by the
  listener will result in failure of the task" (line 128).
- Hardware: not needed; an interleaving of `synchronized` blocks.
- Upstream: known and fixed on master only by the same SPARK-60222 (its tests "a listener added from another thread as
  completion starts does not take over the listeners" and "a failing listener does not let another thread take over
  the listeners"). The master code passes this scenario: `TaskContextFixedLateListenerTest` classic PASS (5000
  invocations) and sc PASS (exhausted); jmm timed out.
- Confidence: high that 4.3.0 behaves so; known, already fixed (unreleased).

## Tool gaps and limitations met
- **G1 (new): a timed `Object.wait` in a loop with a `System.nanoTime()` deadline is reported as a livelock by all three
  checkers.** `tests/ToolGapTimedWaitDeadlineTest.kt` (logs `out/logs/ToolGapTimedWaitDeadlineTest.*.log`): the waiter
  holds the monitor, `wait(ms)` returns at once every time without the notifier (blocked on `MONITORENTER`) getting
  the monitor, and the clock is the constant 1337, so the remaining time never shrinks: "All unfinished threads are in
  livelock" after 5001 (classic) or 51-101 (sc/jmm) iterations. A real JVM releases the monitor in `wait`. This is the
  shape of master `TaskContextImpl.awaitListenerInvocationHandover` (lines 444-459), so `TaskContextFixedTest` FAILs
  under classic with the same livelock in F2's scenario, and sc/jmm time out. Perhaps a side effect of the L34 fix
  (timed waits may end as spurious wake-ups), which would need to let other threads run while the waiter is released.
- **G2 (known in this run: micrometer, metabase, ktor): sc internal `NullPointerException` in `ExecutionImpl.add`
  (`Execution.kt:198`) from `EventStructure.addThreadStartEvent` (`EventStructure.kt:1369`), then "The execution has
  hung"** in `FindingBlockInfoRemovedBlockReadLockTest.sc`. The same scenario ran to the bug under jmm and classic.
- **L26 (partly fixed): lock-heavy code is too slow under sc/jmm.** TIMEOUT at 120 s for the random
  `BlockInfoManagerTest` (stuck in scenario 2 of 10 under both), `KeyLockTest` (3 threads; scenario 1 of 8 under jmm, 2 of 8 under sc) and the master
  `TaskContextImpl` scenario of F3 under jmm. The classic results stand for them; none of these structures has a
  relaxed access (all state is under monitors, `ReentrantLock`s or `ConcurrentHashMap`), so jmm could not differ
  from an interleaving.
- Benign `[WARN] Failed to get object field offset for field arg$N` lines (captured lambda fields) appear in most logs.

## Notes
- Stubs: `java-src/javax/annotation/concurrent/GuardedBy.java` (JSR-305 annotation, `@Retention(CLASS)`), only to
  compile the master `TaskContextImpl.scala` copy. No other stub; slf4j has no provider (NOP logger), so Spark's
  `Logging` never formats a message.
- `scala-src/org/apache/spark/TaskContextImplFixed.scala` is master `core/src/main/scala/org/apache/spark/TaskContextImpl.scala`
  at `8aa711ca` with three identifiers renamed (lines 50, 67, 844), compiled with Scala 2.13.18
  (`HUNT_SCALA_VERSION=2.13.18 bin/hunt-javac`). Its catch clauses call `Utils.isFatalError`, which loads
  `org.apache.spark.util.Utils`; that object refers to Hadoop classes that are not on the classpath, so its runs used
  `HUNT_JVM_ARGS="-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote"` (no class verification) to avoid
  linkage errors. A first attempt without `-XX:+UnlockDiagnosticVMOptions` did not start the JVM (CRASH, one call;
  its logs were overwritten by the second attempt).
- The tests run every BlockInfoManager call under a thread-local `TaskContextImpl` (as `BlockInfoManagerSuite`
  does) built with `taskMetrics = null`; only `taskAttemptId` is read. Only the non-blocking acquisitions are used,
  because the sequential specification cannot run an acquisition that blocks; the race does not depend on it.
- The random `BlockInfoManagerTest` keeps per task which lock it holds and only calls `unlock`, `downgradeLock` and
  `removeBlock` when the task holds the needed lock; `releaseAllLocksForTask` is left out because it ends the task.
- Listener overlap is checked only among completion and failure listeners. Interrupt listeners run outside the
  `invokeListeners` serialization on purpose (`TaskContextImpl.scala:300-305`, SPARK-56330 follow-up), although the
  public Scaladoc says they are "guaranteed to execute sequentially with other task completion, failure, or interrupt
  listeners" (`TaskContext.scala:195-197`, unchanged on master). That doc/code mismatch was not tested.
- The shaded Guava copy in `spark-network-common` contains `Striped` and `ConcurrentHashMultiset`; the earlier runs'
  Guava finding (`ImmutableNetwork`'s lazily built multiset) concerns neither.
- `upstream-dl/` (downloaded jars and master files for the comparisons) was deleted after use.
