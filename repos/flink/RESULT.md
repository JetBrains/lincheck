# apache/flink — org.apache.flink:flink-runtime:2.3.1, flink-streaming-java:2.3.1, flink-core:2.3.1

## Scope
JDK 17. Flink 2.3.1 is the newest release on Maven Central; the brief's pinned commit `ca85e88b` is `master`.
Fetched with `HUNT_INTRANSITIVE=1 bin/hunt-fetch` (`fetch-commands.txt`): flink-core, flink-core-api,
flink-annotations, flink-runtime, flink-streaming-java, flink-metrics-core, flink-shaded-guava, flink-shaded-netty,
commons-lang3, jsr305, and in a second call slf4j-api (class loading asked for it). In 2.x the streaming runtime
(`StreamTask`, the mailbox, the processing-time services) lives in **flink-runtime**, not flink-streaming-java.
The release tag `release-2.3.1` points at commit `ae887b4ee203565e859a7008a23dd4b86a6bbcfc`.

Survey: the grep of `GUIDE-RUN3.md` §2 over the sources jars (`sources/org/apache/flink`, 4680 Java files with
commons-lang3). Most hits are RPC endpoints and coordinators (`Dispatcher`, `JobMaster`, `TaskExecutor`,
`ResourceManager`, `CheckpointCoordinator`, `Execution`) that run on one main-thread executor and use
`CompletableFuture`s, not own coordination. The classes with their own coordination are the task-side runtime: the
mailbox, the network buffer pools and their availability futures, the input channels and subpartitions, the
copy-on-write state map, the processing-time services, the channel-state writer, and a few schedulers and registries
(inventory below).

Chosen, most valuable first (4 structures; all four hints of the brief are covered or explained):

- `org.apache.flink.streaming.runtime.tasks.mailbox.TaskMailboxImpl` — the mailbox of every task: many writers, one
  reader; a lock-guarded queue plus a batch deque private to the mailbox thread and two volatile flags. Tested with a
  litmus program in which another thread puts an urgent mail while the mailbox thread grows the batch (F1).
- `org.apache.flink.runtime.io.network.buffer.LocalBufferPool` over the real `NetworkBufferPool` — the network buffer
  pools: one monitor per pool, availability through `AvailabilityHelper` (a plain future field read outside the
  monitor) and global-pool notifications that run on the recycling thread. Tested for linearizability
  (`LocalBufferPoolTest`) and for lost wakeups of the blocking request (`LocalBufferPoolBlockingLitmusTest`).
- `org.apache.flink.runtime.state.heap.CopyOnWriteStateMap` — the HashMap state backend's map: copy-on-write against
  an asynchronous snapshot read on another thread, with version counters read without a lock.
- `org.apache.flink.streaming.runtime.tasks.ProcessingTimeServiceImpl` — the quiesce protocol (volatile flag,
  `AtomicInteger` of running timers, a double check) between the timer thread and the quiescing thread.

Left out (details in the inventory): `CloseableRegistry` (every operation under one monitor), the input channels,
subpartitions and input gates (they need the network stack: partition managers, Netty-side views, credit
announcements), the channel-state writer and the sort-merge and disk IO schedulers (own threads and file IO), the RPC
endpoints and coordinators (main-thread executors), and statistics classes (approximate by nature).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `o.a.f.streaming.runtime.tasks.mailbox.TaskMailboxImpl` | queue | `ReentrantLock` + `Condition` around `queue`; mailbox-thread-only `ArrayDeque batch` without a lock; volatile `hasNewMail`/`hasNewUrgentMail` | `tests/FindingMailboxPutUrgentDuringBatchGrowTest.kt` (F1) |
| `o.a.f.streaming.runtime.tasks.mailbox.MailboxProcessor` | state machine | mailbox-thread fields; other threads act only through urgent control mails (`sendControlMail`) | no: its cross-thread entry points (`resume`, `reportThrowable`) are urgent puts, covered by F1 |
| `o.a.f.runtime.io.network.buffer.LocalBufferPool` | pool | `synchronized (availableMemorySegments)`; `AvailabilityHelper`; futures completed outside the monitor; `thenRun` on the global pool's future | `tests/LocalBufferPoolTest.kt`, `tests/LocalBufferPoolBlockingLitmusTest.kt` |
| `o.a.f.runtime.io.network.buffer.NetworkBufferPool` | pool | `synchronized (availableMemorySegments)` + `factoryLock`; `AvailabilityHelper` completed outside the monitor | as the global pool of the `LocalBufferPool` tests |
| `o.a.f.runtime.io.AvailabilityProvider.AvailabilityHelper` | future | plain `CompletableFuture` field swapped by the owner under its lock, read without it | through the `LocalBufferPool` tests |
| `o.a.f.runtime.state.heap.CopyOnWriteStateMap` | map | copy-on-write by entry/state versions; `snapshotVersions` `TreeSet` under its monitor; plain `highestRequiredSnapshotVersion` | `tests/CopyOnWriteStateMapSnapshotTest.kt` |
| `o.a.f.runtime.state.heap.CopyOnWriteStateMapSnapshot` | other | reads the copied table on the snapshot thread | through `CopyOnWriteStateMapSnapshotTest` (its iteration as a plain loop) |
| `o.a.f.streaming.runtime.tasks.ProcessingTimeServiceImpl` | state machine | volatile `quiesced` + `AtomicInteger numRunningTimers` + `CompletableFuture` | `tests/ProcessingTimeQuiesceTest.kt`, `tests/ProcessingTimeQuiesceLitmusTest.kt` |
| `o.a.f.streaming.runtime.tasks.SystemProcessingTimeService` | scheduler | `ScheduledThreadPoolExecutor` with one thread + CAS on `AtomicInteger status` | no: a JDK scheduled executor (timed waits, L34); status CAS read |
| `o.a.f.util.AbstractAutoCloseableRegistry` / `o.a.f.core.fs.CloseableRegistry` | registry | every operation under one `synchronized (lock)` | no: one monitor around a map, nothing relaxed |
| `o.a.f.runtime.io.network.partition.PipelinedSubpartition` | buffer | `synchronized (buffers)` + volatile `isReleased` + `PrioritizedDeque` | no: needs a result partition, buffer builders and a Netty-side view |
| `o.a.f.runtime.io.network.partition.consumer.BufferManager` | pool | `synchronized (bufferQueue)` + `wait`/`notifyAll` + `ArrayDeque` | no: needs a `RemoteInputChannel` and an input gate |
| `o.a.f.runtime.io.network.partition.consumer.RemoteInputChannel` | buffer | `synchronized (receivedBuffers)` + `AtomicInteger`/`AtomicBoolean` + volatile client | no: Netty partition request client and credit protocol |
| `o.a.f.runtime.io.network.partition.consumer.LocalInputChannel` | buffer | `synchronized (requestLock)` + volatile view and flags | no: needs a partition manager and a subpartition view |
| `o.a.f.runtime.io.network.partition.consumer.SingleInputGate` | queue | `synchronized (requestLock)`, `synchronized (inputChannelsWithData)` + `notifyAll`; availability futures | no: needs the whole network stack |
| `o.a.f.runtime.io.network.partition.UnionResultSubpartitionView` | other | `synchronized (lock)` | no: needs subpartition views |
| `o.a.f.runtime.checkpoint.channel.ChannelStateWriteRequestExecutorImpl` | work queue | `synchronized (lock)` + `wait`/`notifyAll` + `ArrayDeque`; `registerLock` | no: runs its own thread and writes checkpoint files |
| `o.a.f.runtime.io.network.partition.SortMergeResultPartitionReadScheduler` | scheduler | `synchronized (lock)` + futures + `ArrayDeque` | no: file IO through an IO executor |
| `o.a.f.runtime.io.network.partition.hybrid.tiered.tier.disk.DiskIOScheduler` | scheduler | `synchronized (lock)` + `ArrayDeque` | no: file IO through an executor |
| `o.a.f.runtime.highavailability.nonha.embedded.EmbeddedLeaderService` | state machine | `synchronized (lock)` + `notifyAll` + futures + volatile flags | no: leader election of the MiniCluster, executor-driven; out of budget |
| `o.a.f.runtime.checkpoint.DefaultCheckpointStatsTracker` | cache | `ReentrantLock` + volatile snapshot/dirty flag | no: statistics |
| `o.a.f.runtime.checkpoint.filemerging.FileMergingSnapshotManagerBase` | registry | `synchronized (lock)`, `synchronized (notifyLock)`, `ConcurrentHashMap`, `AtomicLong` | no: needs a checkpoint file system |
| `o.a.f.runtime.metrics.MetricRegistryImpl` | registry | `synchronized (lock)` + futures | no: reporters, executors and scheduled tasks |
| `o.a.f.runtime.taskmanager.Task` | state machine | CAS on `executionState` (`AtomicReferenceFieldUpdater`) + volatile fields | no: needs a TaskManager environment (network, memory, invokable) |
| `o.a.f.util.concurrent.FutureUtils` (`ResultConjunctFuture`, `WaitingConjunctFuture`) | future | `AtomicInteger` completion counter + `CompletableFuture` | no: one `incrementAndGet` per input, correct by reading |
| `o.a.f.runtime.checkpoint.CheckpointCoordinator` | state machine | `synchronized (lock)` + timers + futures | no: needs an execution graph, timers and checkpoint storage |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingMailboxPutUrgentDuringBatchGrowTest` | `org.apache.flink.streaming.runtime.tasks.mailbox.TaskMailboxImpl` | init: 16 × put(normal), createBatch(); put(urgent) on another thread ‖ put(urgent) on the mailbox thread; then size() | FAIL | FAIL (exhausted, 1 of 8 executions) | FAIL (exhausted, 1 of 12 executions) | BUG-SC (F1) |
| `LocalBufferPoolTest` | `org.apache.flink.runtime.io.network.buffer.LocalBufferPool` (+ real `NetworkBufferPool`) | request(t), recycle(t), available(), resize(n), otherTakes(), otherReturns(); 6 random + 2 custom scenarios | PASS (8 scenarios, 3542 invocations) | not run | PASS (exhausted in 8 of 8 scenarios, 24 invocations) | NO-FINDING |
| `LocalBufferPoolTest` (first version, logs in `out/logs/wrong-test/`) | same | same, with shared deques for the held segments | FAIL | FAIL | FAIL | WRONG-TEST (fixed) |
| `LocalBufferPoolBlockingLitmusTest` | `LocalBufferPool.requestMemorySegmentBlocking` | blocking request ‖ recycle; request + blocking request ‖ another pool's return to the global pool | not run | PASS (exhausted: 14 and 56 executions) | TIMEOUT (first program exhausted, 63 executions; second unfinished at 120 s) | NO-FINDING |
| `CopyOnWriteStateMapSnapshotTest` | `org.apache.flink.runtime.state.heap.CopyOnWriteStateMap` | put, append, remove, snapshot (task thread) ‖ read + releaseSnapshot (snapshot thread) | not run | not run | PASS (exhausted in 6 of 6 scenarios, 115 invocations) | NO-FINDING |
| `ProcessingTimeQuiesceTest` | `org.apache.flink.streaming.runtime.tasks.ProcessingTimeServiceImpl` | two timers fired in turn on one timer thread ‖ quiesce() | not run | not run | PASS (exhausted, 27 executions) | NO-FINDING |
| `ProcessingTimeQuiesceLitmusTest` | same | 1 or 2 timers, each fired on its own thread ‖ quiesce() | FAIL | FAIL | FAIL | WRONG-TEST (two timer threads; Flink fires timers on one) |

`hunt-run-class` runs `jmm` first and `sc`/`classic` only after a failure; `LocalBufferPoolTest.classic` was run
separately with `hunt-run` because of the small `jmm` execution count (one scenario has only `isAvailable()` reads).

## Findings

### F1. An urgent `TaskMailbox.put` from another thread throws `ArrayIndexOutOfBoundsException` while the mailbox thread grows the batch — BUG-SC
- Test: `tests/FindingMailboxPutUrgentDuringBatchGrowTest.kt`; logs:
  `out/logs/FindingMailboxPutUrgentDuringBatchGrowTest.{classic,sc,jmm}.log` (the first classic run, with default loop
  settings, is in `out/logs/first-run/`, see TG1). Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results: the calling thread creates the mailbox (it is the mailbox thread), puts 16 normal mails and
  calls `createBatch()`; then a second thread puts an urgent mail while the mailbox thread puts one. Expected
  `ok ok 18` (both puts return, 18 mails). `sc`: `values={ok ok 18=7, ok ArrayIndexOutOfBoundsException 17=1}`,
  `jmm`: `values={ok ok 18=11, ok ArrayIndexOutOfBoundsException 17=1}`, both exhausted; `classic`:
  `outcome 'ok ArrayIndexOutOfBoundsException 17'` with the trace below.
- Explanation: `putFirst` reads `batch.peek()` (`TaskMailboxImpl.java:318`) before the `isMailboxThread()` check
  (line 319). `batch` is a plain `ArrayDeque` (line 71) that the mailbox thread changes without the lock
  (`batch.addFirst`, line 326; `createBatch`, lines 193-196 → `addLast`, line 272). `ArrayDeque.peekFirst` reads the
  plain fields `elements` and then `head` (JDK 17 `ArrayDeque.java:418`); `addFirst` → `grow` publishes a 36-slot copy
  (line 149) and then moves `head` from 16 to 35 (lines 151-158). Classic trace: the other thread loads `elements`
  (the 17-slot array) and is switched out; the mailbox thread runs `grow` to the end (`head = 35`); the other thread
  loads `head` and calls `elementAt(17-slot array, 35)`. A plain interleaving, no reordering involved. The same
  happens when `createBatch` moves the 17th mail into the batch (`addLast` → `grow`, `head` 0 → 19; reasoning, not
  run). The other thread's value of `peek` is never used (it always takes the locked branch, lines 327-338); a fix is
  to test `isMailboxThread()` before reading the batch.
- Contract: "Write operations ({@link #put(Mail)} can be executed by any thread." (`TaskMailbox.java:36`) and
  "Mails can be added from any thread." (line 176); the class is `@ThreadSafe` (`TaskMailboxImpl.java:47`).
  Impact: urgent mails from other threads are `MailboxProcessor.sendControlMail` (`MailboxProcessor.java:336-345`),
  used by `reportThrowable` (lines 292-305) and by `DefaultActionSuspension.resume()` off the mailbox thread
  (lines 517-527, which catches only `MailboxClosedException`), plus urgent unaligned-checkpoint triggers
  (`StreamTask.java:1312-1315`). `resume()` runs on whichever thread completes the input/output availability future
  (`StreamTask.java:705-707`, `assertNoException(resumeFuture.thenRun(new ResumeWrapper(...)))`); an exception there
  reaches `FatalExitExceptionHandler` (`FutureUtils.java:1180-1182`), which calls
  `FlinkSecurityManager.forceProcessExit` (`FatalExitExceptionHandler.java:41-50`): the TaskManager process exits.
  Elsewhere the exception replaces the reported error or fails the checkpoint trigger.
- Hardware: not applicable (an interleaving; the classic checker reproduces it on real memory).
- Upstream: not reported (JIRA search for `TaskMailboxImpl`, and for `mailbox` with `ArrayIndexOutOfBoundsException`:
  nothing related). Introduced in 2.1 by FLINK-35051 (commit f612013421, #26660: `putFirst` in `release-2.0` checks
  `isMailboxThread()` first and has no peek). Removed on `master` as a side effect of commit 33dab9959a (FLINK-41442,
  "Keep urgent mails FIFO with a dedicated urgent queue", committed 2026-11-30, in the pinned commit `ca85e88b`), whose
  `put` takes the lock before touching any deque. `release-2.3` and `release-2.2` still carry the 2.3.1 file
  unchanged; FLINK-41442 (Open, about an unaligned checkpoint trigger overtaking an `AddSplitEvent`) lists fix
  versions 2.4.0, 2.2.3 and 2.3.2.
- Confidence: high that it happens (all three checkers, a minimal trace, the JDK code). Frequency is low: the batch
  must grow (17, 36, … mails pending at `createBatch`, or an urgent mail added on the mailbox thread to a full batch)
  in the few instructions between the other thread's two field reads.

## Tool gaps and limitations met
- **TG1: the classic checker with the default loop settings cannot replay its interleavings.** The first
  `FindingMailboxPutUrgentDuringBatchGrowTest.classic` run (20 000 invocations) printed 3276 "[WARN] Cannot
  reproduce the interleaving: cannot walk along the given interleaving path in the interleaving tree" and timed out
  at 120 s (`out/logs/first-run/`). The program runs bounded loops of 16-20 iterations (the 16 puts,
  `moveUrgentMailsToBatchIfNeeded`'s move loop, `ArrayDeque.grow`'s clearing loop). With
  `loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }` and 5 000 invocations the same test
  fails in 31 s with no warning and a clean trace. Same symptom as shizuku's TG1 (not reduced there); this run
  points at the forced switch every 10th loop iteration (`GUIDE-RUN3.md` §6, shizuku `ToolGapLoopSwitchTest`) rather
  than the await-loop heuristic. Effect: timeout (classic). Not reduced further (budget).

## Notes
- WRONG-TEST, fixed: the first `LocalBufferPoolTest` kept the test's segments in shared deques and called the global
  pool outside any test lock, so `otherTakes` (take from the global pool, then add to the deque) was not atomic
  against `otherReturns` (poll the deque): `otherReturns(): false` while `otherTakes(): true` had already taken the
  segment, reported by all three checkers as non-linearizable (`out/logs/wrong-test/`). The rewrite keeps each
  thread's segments in its own deque (`ThreadIdGen`) and makes the other pool's operations atomic under a test
  monitor; both custom scenarios had passed already in the first version.
- WRONG-TEST, kept for the record: `ProcessingTimeQuiesceLitmusTest` fires two timers of one
  `ProcessingTimeServiceImpl` on two threads. All three checkers then find the future of `quiesce()` completed while
  a callback is still running (2 timers: 14 of 819 exhausted executions under `sc` and `jmm`): timer A's wrapper
  decrements `numRunningTimers` to 0 (`ProcessingTimeServiceImpl.java:134`), timer B's wrapper increments it, passes
  both `quiesced` checks (lines 120, 130) and runs its callback, `quiesce()` sets the flag and sees one running timer
  (lines 102-107), then A's wrapper reads the flag and completes the future. The protocol is only built for one
  timer thread against the quiescing thread, and Flink fires all timers of a task on one thread: the only
  `TimerService` of the streaming runtime is `SystemProcessingTimeService`, whose executor has one thread
  (`new ScheduledTaskExecutor(1)`, `SystemProcessingTimeService.java:77-79`; `StreamTask.java:497, 613, 1724`). In
  that shape (`ProcessingTimeQuiesceTest`) the protocol passes. A latent race, not reachable in Flink.
- `TaskMailboxImpl.size()` (lines 105-114) reads `batch.size()` under the lock, but the mailbox thread changes `batch`
  without it; `size()` is the task's mailbox-size metric (`StreamTask.java:421`), read by metric reporter threads.
  It can return a wrong count; statistics, not a finding.
- `LocalBufferPoolBlockingLitmusTest.jmm` hit the 120 s limit in the second program (about 1000 events per
  execution graph); `sc` explored both programs exhaustively. Not a hang: the first program completed under `jmm`.
- `CopyOnWriteStateMapSnapshotTest` uses the default capacity (128 buckets), so the incremental rehash is not
  covered; all keys share one bucket to exercise the chain copy-on-write paths.
- slf4j-api is not in Flink's POM closure under `HUNT_INTRANSITIVE=1`: the first `LocalBufferPoolTest` run failed
  with `NoClassDefFoundError: org/slf4j/LoggerFactory` (`out/logs/first-run/`); fetched separately.
- Budget: 15 of 18 `hunt-*` calls (2 fetch, 3 compile, 8 run-class, 2 run), no jcstress (F1 is an interleaving),
  4 structures. No `upstream/` clone was made (single files were read with GET requests).
