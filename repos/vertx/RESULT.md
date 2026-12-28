# eclipse-vertx/vert.x — io.vertx:vertx-core:5.2.3

Scout pass (brief `selection/prompts/vertx.md`): 12 `hunt-*` calls were available and all 12 were used
(list in Notes). JDK 17. Every entry under "Findings" is a *candidate* for the lead to re-verify;
each one states what is verified and what is not. No jcstress run, no hardware reproduction.

## Scope
The sources were read first (749 files); relaxed access modes are rare in vert.x
(`grep` finds exactly one: `VarHandle.setRelease` in `ConcurrentAccessMode`), most shared state is
`synchronized`, `ConcurrentHashMap` or atomics. Four structures were chosen where plain or release accesses are
shared between threads (GUIDE §3a):

1. `io.vertx.core.spi.context.storage.AccessMode.CONCURRENT` (`ConcurrentAccessMode`), behind
   `Context.getLocal/putLocal/removeLocal`: `put` is `setRelease`, `get` is `getVolatile`, `getOrCreate` is
   `getVolatile` + `compareAndSet` on the context's `Object[] locals`.
2. `io.vertx.core.internal.concurrent.OutboundMessageQueue` over `io.vertx.core.streams.impl.MessagePassingQueue.MpSc`
   (the queue behind `VertxConnection.writeToChannel`): a `wip` counter (volatile, field updater), the plain field
   `overflow` whose "visibility is ensured with the ownership flag" (`MessagePassingQueue.java:127-134`), and Netty's
   shaded JCTools `MpscChunkedArrayQueue` with chunks of 16, whose producer publishes with ordered stores.
3. `io.vertx.core.impl.TaskQueue` (ordered `executeBlocking`, worker and virtual-thread contexts): fields declared
   `// @protectedby tasks` (line 39), two of which the runner writes outside the lock.
4. `io.vertx.core.eventbus.impl.clustered.DefaultNodeSelector`: per address an `AtomicInteger wip`, an MPSC queue and a
   plain field `value` that is read without ownership ("wip == 0 implies we can safely read a value", line 111).

Threading contracts were taken from the Javadoc where there is one and from the code otherwise
(these are `internal`/`impl` classes); the sentences are quoted with each finding.

Left out, with the reason:

- `io.vertx.core.internal.pool.CombinerExecutor` (starting point): its normal path uses only volatile/CAS accesses;
  the one path that publishes with a release write needs 1023 queued actions and cannot be explored
  (see Notes, "Read but not run").
- `SimpleConnectionPool`: its state is only touched inside `CombinerExecutor` actions; `size()/waiters()/capacity()/requests()`
  are documented "the program should not use the value to take decisions"; it needs a `ContextInternal` (a running Vert.x).
- `InboundMessageQueue`: same `MessagePassingQueue` core (`SpSc` flavour); its `close()` closes the producer side
  before the consumer clears, both through the executors. Not tested (cap of four structures).
- `FutureImpl`, `PromiseImpl`, `CompositeFutureImpl`, `CloseFuture`, `CloseSequence`: all state under `synchronized`.
- `ConcurrentCyclicSequence`: immutable (final array, copy-on-write) plus an `AtomicInteger`.
- `LocalMapImpl`, `LocalAsyncMapImpl`, `LocalAsyncLocks`, `AsynchronousCounter`, `ResourceManager`/`ManagedResource`:
  `ConcurrentHashMap`, atomics and `synchronized`; most need a `ContextInternal`.
- `VertxImpl` timers and sticky event loops (`VarHandle` volatile/CAS only), `WorkerTask.onCompletion`
  ("Rely on atomic integer happens-before to publish waiter": read, sound), `HybridJacksonPool.StripedLockFreePool`
  (Treiber stack on an `AtomicReferenceArray`, nodes published by CAS; striping by thread id),
  the racy caches `HttpUtils.positiveLongToString` and `Http1ServerRequest.authority()` (immutable values).
- Named in the brief but absent from 5.2.3: `MessageChannel` (renamed to `MessagePassingQueue`),
  `io.vertx.core.impl.ConcurrentHashSet`, `io.vertx.core.net.impl.pool`.

## Results
No random scenarios: two Lincheck custom scenarios (`ConcurrentAccessModeTest`, up to 10 000 executions each) and
litmus programs explored with `explore` (`sc`, `jmm`; up to 20 000 executions, 3 000 for `burstVsDrain`) and with
`Lincheck.runConcurrentTest` (`classic`, 10 000 invocations, bounded: it does not report exhaustiveness).
Every `sc` and `jmm` exploration of a litmus program below was exhausted.
"not run" means no JVM was started for that cell (`hunt-run-class` stops after a `jmm` pass, and runs `classic`
only when `sc` does not pass).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ConcurrentAccessModeTest | io.vertx.core.spi.context.storage.AccessMode.CONCURRENT (ConcurrentAccessMode) | 2 custom scenarios: `oneSlot` (getOrCreate, get ∥ getOrCreate, put; get), `twoSlots` (put, get ∥ put, get) | not run | PASS (both) | FAIL (`twoSlots`; `oneSlot` passes) | BY-DESIGN (F1: JMM-only store buffering, deliberate upstream; documentation silent) |
| OutboundMessageQueueLitmusTest | io.vertx.core.internal.concurrent.OutboundMessageQueue (over MessagePassingQueue.MpSc) | litmus `writeVsWrite` (event-loop write ∥ foreign write), `closeVsWrite` (close ∥ foreign write) | FAIL (`closeVsWrite`; `writeVsWrite` passes) | FAIL (`closeVsWrite`: 2 of 4 executions; `writeVsWrite` passes, 7 executions) | FAIL (`closeVsWrite`: 3 of 5 executions; `writeVsWrite` passes, 7 executions) | BUG-SC (F2) |
| FindingMessageQueueClearTest | io.vertx.core.streams.impl.MessagePassingQueue.MpSc | litmus `clearVsAdd` (clear ∥ add, then clear) | FAIL | FAIL (1 of 3 executions) | FAIL (6 of 8 executions) | BUG-SC (F2, minimized); the JMM-only outcomes are JMM-SPEC-ONLY / practically unobservable (see F2) |
| MessageQueueResizeLitmusTest | io.vertx.core.streams.impl.MessagePassingQueue.MpSc | litmus `burstVsDrain` (drain ∥ two adds across the 16-slot chunk boundary) | not run | not run | PASS (451 executions) | NO-FINDING |
| TaskQueueCloseLitmusTest | io.vertx.core.impl.TaskQueue | litmus `closeVsRunner` (close ∥ the runner executing one task) | FAIL | FAIL (7 of 13 executions) | FAIL (10 of 17 executions) | BUG-SC (F3) |
| DefaultNodeSelectorLitmusTest | io.vertx.core.eventbus.impl.clustered.DefaultNodeSelector | litmus `selectVsInitialization`, `selectVsUpdate` (two threads each), `selectThenEmptyUpdate` (single thread) | FAIL (`selectThenEmptyUpdate`; the two concurrent programs pass) | FAIL (same) | FAIL (same; concurrent programs: 4 and 5 executions, same outcomes as `sc`) | BUG-SC (F4, sequential); concurrent protocol NO-FINDING |

## Findings

### F1. Candidate: `AccessMode.CONCURRENT.put` is a release write, so two context locals show store buffering — BY-DESIGN (provisional)
- Test: `tests/ConcurrentAccessModeTest.kt` (scenario `twoSlots`), logs: `out/logs/ConcurrentAccessModeTest.jmm.log`
  (FAIL), `out/logs/ConcurrentAccessModeTest.sc.log` (PASS); herd7: `herd/AccessModeSb.java.litmus`.
- Scenario and results (one `locals` array with two slots, `jmm`):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(0, 1): void | put(1, 2): void |
  | get(1): null | get(0): null |

  No sequential order explains two `null`s: each `get` would have to precede the other thread's `put`.
- Explanation: `ConcurrentAccessMode.put` is `LOCALS_UPDATER.setRelease(locals, idx, value)`
  (`ConcurrentAccessMode.java:23`; graph: `T0:11: Write Release Object[]#3[0]`, `T1:9: Write Release Object[]#3[1]`),
  `get` is `LOCALS_UPDATER.getVolatile(locals, idx)` (line 18; graph: `T0:21: Read^rsp Volatile Object[]#3[1] read=null`,
  `T1:19: Read^rsp Volatile Object[]#3[0] read=null`, both `rf: T-1:0`, the initial state).
  Store buffering: a release write is not followed by a StoreLoad barrier, so each thread may read the other slot
  before the other thread's store is visible.
  The single-slot scenario (`oneSlot`: two `getOrCreate`, a `put`, reads) passes under `jmm`.
- Contract: `AccessMode.CONCURRENT` (`AccessMode.java:21`): "This access mode provides concurrent access to context
  local storage with thread safety and atomicity."; `Context.putLocal` (`Context.java:282`): "Associate local data with
  {@code key} using the concurrent access mode." Nothing is said about ordering or visibility, in either direction.
- Classification: provisional BY-DESIGN. Per-slot atomicity (the documented word) holds, the weaker write was chosen
  on purpose, and the outcome needs a Dekker-style protocol over two context locals.
  If "thread safety" is read as sequential consistency of `putLocal`/`getLocal`, the label would be BUG-JMM-SB
  (documentation imprecision); that is the lead's call.
- Hardware: store-buffering shape; in principle observable on x86 (`setRelease` is a plain store, `getVolatile` a plain
  load). Not run on hardware (no jcstress in scout mode).
  herd7/JAM21: `AccessModeSb` Sometimes; with `setVolatile` (`AccessModeSbVolatileTwin`) Never.
- Upstream: `ConcurrentAccessMode.java` on `master` is identical. The first version of the code used `setVolatile`;
  in the review of PR #5048 ("Context local storage SPI") franz1981 wrote on that line
  "This can uses setRelease which is way cheaper" (2023-12-21) and it was changed. Nothing in the issue tracker.
- Verified: `sc` passes and `jmm` fails for the same class; the failing execution is explained from the two library
  lines and their access modes; contract quoted; JAM21 agrees.
  Not verified: hardware; `classic` was not run (not needed after the `sc` pass).
- Confidence: high that the JMM allows it; low that anyone would call it a bug.

### F2. Candidate: a write that races with `OutboundMessageQueue.close()` is neither written nor disposed, or `close()` disposes `null` instead of it — BUG-SC
- Tests: `tests/OutboundMessageQueueLitmusTest.kt` (program `closeVsWrite`),
  logs `out/logs/OutboundMessageQueueLitmusTest.{classic,sc,jmm}.log`;
  minimized on the inner queue: `tests/FindingMessageQueueClearTest.kt` (program `clearVsAdd`),
  logs `out/logs/FindingMessageQueueClearTest.{classic,sc,jmm}.log`
  (`*.run1.log`: first run of the same program, whose witness step crashed, see "Tool gaps").
- Program `closeVsWrite`: the event-loop thread calls `close()` while another thread calls `write("m")`; the event
  loop then runs the task the writer may have scheduled. Outcomes (all explorations exhausted):

  | Outcome | sc (4 executions) | jmm (5 executions) | allowed |
  |---|---|---|---|
  | `disposedByWriter=[m]` (the writer saw the queue closed) | 1 | 1 | yes |
  | `disposedByLoop=[m]` (`close()` released it) | 1 | 1 | yes |
  | nothing written, nothing disposed: **the message is lost** | 1 | 1 | no |
  | `disposedByLoop=[null]`: **`handleDispose(null)`, the message is lost** | 1 | 2 | no |

  Interleaving printed by the classic checker for the lost message:

  | Event loop | Writer |
  |---|---|
  | `queue.close()`: `closed ➜ false` | |
  | | `queue.write("m")`: `consumer.inThread(): false`, `eventuallyClosed ➜ false` |
  | `closed = true`, `eventuallyClosed = true`, `draining ➜ 0`, `releaseMessages()` | |
  | | `mqp.add("m"): 4` (DRAIN_REQUIRED), `consumer.execute(Lambda#2)` |
  | `loop.runPending()` (runs `drain()`), outcome `written=[] disposedByLoop=[] disposedByWriter=[]` | |

- Program `clearVsAdd` (inner queue only): the consumer thread calls `clear()` while a producer calls `add("m")`;
  after the join a second `clear()` shows what is left. `sc` (3 executions): `first=[m] second=[]`,
  `first=[] second=[m]`, and `first=[null] second=[m]`. Classic checker:
  `clear()`: `overflow ➜ null`, switch, `add("m"): 4`, switch back, `wipGet(): 1`, loop at `MessagePassingQueue.java:332`.
- Explanation, lost message (`OutboundMessageQueue.java`): a writer that is not the event loop tests the volatile flag
  and then adds, `if (eventuallyClosed) { handleDispose(message); return true; } flags = mqp.add(message);`
  (lines 81-85), without anything that excludes `close()` in between. `close()` sets `closed = true; eventuallyClosed = true`
  and releases what is queued (lines 154-159). A message added after that makes the writer schedule `drain`
  (line 87), but `drain()` starts with `if (closed) { return; }` (lines 125-127), and nothing releases the queue
  a second time. `sc` graph: `T1:9 eventuallyClosed read=false` (line 81), `T0:60/61` the two flag writes,
  `T0:73 overflow read=null`, `T0:77 wip read=0` (`clear()`), then `T1:16 wip 0→1`, `T1:17 overflow = "m"`,
  and after the join `T0:119 closed read=true` in `drain()`.
- Explanation, `null` (`MessagePassingQueue.java`): `add` takes the ownership with `wipCompareAndSet(0L, 1L)` and stores
  the element into the plain field `overflow` (lines 193-194); such an element is never in the inner queue.
  `clear()` ("// From event loop thread") reads `overflow` first (line 325) and `wip` afterwards
  (`for (long pending = wipGet(); …) … elts.add(queue.poll());`, lines 332-334), without owning the queue.
  If the CAS of line 193 falls between the two reads, `clear()` polls the empty inner queue, returns `[null]`
  and resets `wip` to 0, while the element stays in `overflow` (`sc` graph of `clearVsAdd`:
  `T0:32 overflow read=null rf: T0:17` (allocation), `T0:36 wip read=1 rf: T1:8`, `T1:8 wip 0→1`, `T1:9 overflow = "m"`;
  the second `clear()` then drives `wip` to -1 at line 328).
  `OutboundMessageQueue.releaseMessages` passes every returned element to `handleDispose` (lines 170-173).
- Contract: there is no sentence "every message is consumed or disposed"; it follows from
  `handleDispose`: "Release a message, this is called when the queue has been closed and message resource cleanup."
  (`OutboundMessageQueue.java:189`), `clear()`: "Clear the queue and return all the removed elements."
  (`MessagePassingQueue.java:317`), the class Javadoc "A concurrent back-pressured queue fronting a single consumer …
  multiple producer / single consumer" (lines 21-24), and the code: `write` has a branch for callers that are not the
  event loop, `close()` asserts `consumer.inThread()`.
  Read in the only production subclass (`VertxConnection.InternalMessageChannel`, not run):
  `handleDispose(MessageWrite write)` is `if (channel.isActive()) write.write(); else write.cancel(CLOSED_EXCEPTION);`
  (`VertxConnection.java:622-627`), so a lost message is a write whose promise is never completed (and whose buffer is
  never released), and `null` is a `NullPointerException` inside `close()`, called from `writeClose`/`handleClosed`
  (lines 260, 276).
- Under `jmm` only (program `clearVsAdd`, 8 executions; one graph per outcome class in
  `out/logs/FindingMessageQueueClearTest.jmm.log`); neither is counted as a finding:
  - `first=[null] second=[]`: the two plain reads of `overflow` in `clear()` see the element and then the initial
    `null` (`T0:36 … overflow read="m" rf: T1:9` at line 325, `T0:38 … overflow read=null rf: T0:18` at line 326):
    read-read incoherence on a plain field. JAM21 allows it (`herd/ClearDoubleReadCorr.java.litmus`: Sometimes);
    x86, Arm and POWER keep two loads of one location by one thread in order and a JIT would merge the loads,
    so it is not observable in practice (BUG-JMM-WEAK shape; the second `[null]` execution of `closeVsWrite` under
    `jmm` is presumably this one — not checked on a graph).
  - `first=[m] second=[m]` and `first=[m] second=[null]` (graphs in the log): after the join the second `clear()`
    reads the producer's `overflow = "m"` although the first `clear()` overwrote it with `null` after reading it
    (`T0:73 … read="m" rf: T1:9`, with `T0:58 Write Plain … overflow write=null` earlier in the same thread):
    overwrite-after-read coherence, which the checker does not enforce for plain accesses.
    JAM21 forbids it (`herd/ClearOverwriteAfterReadCorw.java.litmus`: Never): JMM-SPEC-ONLY.
    `first=[null] second=[null]` (one execution, no graph printed) needs the same read in its second `clear()`.
- Hardware: ordinary interleavings; the classic checker reproduces both outcomes on real memory. No stress run.
- Upstream: `OutboundMessageQueue` on `master` (fetched 2026-11-18) has the same check-then-add and the same
  `drain()` (the method is now called `add`), so the lost message is still there.
  `MessagePassingQueue.clear()` was rewritten on `master` on 2026-11-04 (commit c22676065e, "clear() waits
  overflow-aware: a racing producer whose increment selected the overflow path publishes to the overflow slot"),
  as part of a rework for another purpose; the 5.2 branch and 5.2.3 (2026-11-03) have the code tested here.
  Nothing about either race in the issue tracker (searches: OutboundMessageQueue, MessagePassingQueue clear).
- Verified: `classic`, `sc` and `jmm` fail for both programs; both outcomes are explained from the library lines and
  graphs; the control program `writeVsWrite` passes under all three.
  Not verified: the consequences inside a real connection (read from `VertxConnection`, needs a running Vert.x);
  how often the two windows are hit (a few instructions wide on each side).
- Confidence: high that both outcomes happen under plain interleavings; medium on the contract (implied, internal API).

### F3. Candidate: `TaskQueue.close()` racing with the runner throws `NullPointerException` or returns an active thread without its task — BUG-SC
- Test: `tests/TaskQueueCloseLitmusTest.kt` (program `closeVsRunner`), logs `out/logs/TaskQueueCloseLitmusTest.{classic,sc,jmm}.log`.
- Program: one task is queued, a worker thread runs the queue's runner (`TaskQueue.run()`), another thread calls `close()`.
  Outcomes (exhausted):

  | Outcome of `close()` | sc (13) | jmm (17) | allowed |
  |---|---|---|---|
  | `activeThread=false activeTask=false` | 5 | 6 | yes |
  | `activeThread=true activeTask=true` | 1 | 1 | yes |
  | `activeThread=true activeTask=false` | 2 | 2 | no |
  | `activeThread=false activeTask=true` | 2 | 2 | no |
  | `NullPointerException in close()` | 3 | 6 | no |

  Classic checker: the worker executes `currentThread = Thread#1`, switch, `queue.close(): CloseResult#1` with
  `activeThread(): Thread#1`, `activeTask(): null`, then the worker executes `currentTask = ExecuteTask#1`.
- Explanation (`TaskQueue.java`): the fields are declared `// @protectedby tasks` (line 39), but `run()` writes two of
  them after it has left `synchronized (tasks)`: `currentThread = Thread.currentThread(); currentTask = execute;`
  (lines 85-86) before the task and `currentThread = null; currentTask = null;` (lines 94-95) in the `finally`.
  `close()` reads them under the lock: `activeThread = currentThread;` (line 235) and
  `activeTask = currentTask != null ? currentTask.runnable : null;` (line 236, two reads of `currentTask`).
  The lock does not order these reads against the runner's writes, so `close()` can see the pair half-written or
  half-cleared, and the second read of `currentTask` can return `null` after the first returned the task
  (`jmm` graph: `T0:144 … currentTask read=ExecuteTask#10`, `T0:146 … currentTask read=null`, both at line 236;
  `T1:32 Write Plain … currentTask write=ExecuteTask#10` at line 86, `T1:36 … write=null` at line 95; all Plain).
- Contract: "// @protectedby tasks" (line 39); `CloseResult`: "Structure holding the queue state at close time."
  (line 159), `activeThread()`: "@return the thread that was active" (line 179).
  The caller relies on the pair: `WorkerTaskQueue.shutdown` does `if (activeThread != null) { activeThread.interrupt();
  WorkerTask activeTask = (WorkerTask) closeResult.activeTask(); activeTask.onCompletion(…)` (`WorkerTaskQueue.java:41-45`),
  a `NullPointerException` for "thread without task"; with "task without thread" it does not wait for the running task
  ("Maintain context invariant: serialize task execution while interrupting tasks", line 36).
  `close()` is meant to run while a task is active on another thread: `ContextImpl.close()` calls
  `executeBlockingTasks.shutdown(…)` and `workerExec.taskQueue().shutdown(…)` (`ContextImpl.java:82, 85`).
- Hardware: ordinary interleavings; the classic checker reproduces it on real memory. `jmm` adds executions, no outcome.
- Upstream: `TaskQueue.java` and `WorkerTaskQueue.java` on `master` are identical (fetched 2026-11-18).
  Not found in the tracker (the closest hit, #6349, and the last change of the file, e99de0044b of 2026-09-07,
  are about interrupting a suspended virtual thread).
- Verified: `classic`, `sc` and `jmm` fail; all three outcomes are explained from the library lines and the graph.
  Not verified: what `ContextImpl.close()` does with the exception in a running Vert.x (read only).
- Confidence: high that it happens; medium that it is hit in practice (the task must start or finish while the
  context is being closed).

### F4. Candidate: `DefaultNodeSelector` never answers a select when an empty registration update arrives before an empty `getRegistrations` answer — BUG-SC (sequential)
- Test: `tests/DefaultNodeSelectorLitmusTest.kt` (program `selectThenEmptyUpdate`, single-threaded),
  logs `out/logs/DefaultNodeSelectorLitmusTest.{classic,sc,jmm}.log`.
- Program and result (one execution; also printed by the warm-up on the plain JVM, first lines of each log):

  | Step | control | with the update |
  |---|---|---|
  | `selectForSend("addr", promise)` (creates the node, calls `getRegistrations`) | pending | pending |
  | `registrationsUpdated(RegistrationUpdateEvent("addr", []))` | — | delivered |
  | the cluster manager answers `getRegistrations` with `[]` | promise succeeds with `null` | **promise never completed** |

  Outcome `plain=none afterEmptyUpdate=pending`.
- Explanation (`DefaultNodeSelector.java`): an update with no accessible registration removes the address
  unconditionally, `entries.remove(address);` (line 253), also while the node is still waiting for its
  `getRegistrations` answer (`wantsUpdatesFor` is `entries.containsKey(address)`, line 174, so the selector asks for
  updates from the moment the node is created). When the answer is empty too, `succeed` signals the queued selects only
  `if (entries.remove(address, node))` (lines 146-148), which is now false. `fail` (lines 153-154) signals
  unconditionally; a non-empty answer does too (line 144).
- Contract: `NodeSelector.selectForSend` (`NodeSelector.java:40-42`): "The provided {@code promise} succeeds with a node
  id of selected node among the list of nodes available for the provided {@code address}, the value is {@code null}
  when the list of nodes is empty or is not know by the cluster manager."
  Read in `ClusteredEventBus.sendOrPub` (lines 222-236, not run): the callback is the only thing that sends the message
  or fails its write promise.
- Hardware: not a concurrency effect; it needs only this order of two cluster-manager callbacks.
- Upstream: `DefaultNodeSelector.java` on `master` is identical. `DefaultNodeSelectorTest` covers an update before the
  answer only with registrations (`testRegistrationUpdateBeforeGetResolution`) and an empty answer only without an
  update (`testEmptyRegistrations`). Not found in the tracker (the three issues that mention the class, #4411, #4686
  and #4922, are from 2022–2023, before the rewrite of 2025-05-14, commit e45336ed77).
- The concurrent protocol showed nothing: `selectVsInitialization` (a second select ∥ the answer; 4 executions, always
  both selects answered) and `selectVsUpdate` (fast-path select ∥ update; 5 executions; the racing select sees the old
  or the new node, a later one the new node) have the same outcomes under `sc` and `jmm`, and pass `classic`.
- Verified: fails deterministically under all three checkers and without a checker; explained from the library lines;
  contract quoted. Not verified: that a real cluster manager delivers this order (argued from `wantsUpdatesFor` and
  from the upstream test that delivers an update before the answer); the effect on a real clustered event bus.
- Confidence: high on the behaviour; medium that the order occurs (last consumer of an address unregisters while the
  first send to it is being resolved).

## Tool gaps and limitations met
- An explored block that reads a captured variable fails the checker: `NullPointerException` in
  `getFieldAccessMemoryLocation` (`MemoryLocation.kt:61`), "Wow! You've caught a bug in Lincheck".
  Here the block was the body of a `crossinline` lambda of an `inline` helper, which Kotlin compiles to a named class
  with a field (`$stopAt`, an `Int`); `out/logs/FindingMessageQueueClearTest.{sc,jmm}.run1.log`. Known family
  ("lambda capture"); worked around with constants (`witness` in `tests/VertxSupport.kt`).
- Overwrite-after-read coherence is not enforced for plain accesses: in library code (`MessagePassingQueue.clear`)
  it yields `first=[m] second=[m]` under `jmm`, which JAM21 forbids (F2). No reproducer written (scout mode).
- `[WARN] Failed to get object field offset for field arg$N` for every capturing lambda (the tests' and vert.x's);
  no effect seen.
- A `jmm`/`sc` FAIL of a litmus prints the graph of the first rejected execution only; one graph per outcome class
  needs one more exploration per class (done for `clearVsAdd`).
- Not explorable: `CombinerExecutor` on the chunk-resize path of its queue (1023 queued actions, see Notes).

## Notes
- Calls (12 of 12): 1 `hunt-fetch`; 3 `hunt-compile` that succeeded and 1 that failed
  (`Predicate<Int>.test` must take `Int`, not `Int?`); 7 `hunt-run-class`: the six classes of the table, and
  `FindingMessageQueueClearTest` a second time after the fix of the witness helper (first-run logs kept as `*.run1.log`).
  `hunt-herd` (no JVM slot) was used for the five files in `herd/`.
- Read but not run (candidates from code reading only, nothing verified):
  - `CombinerExecutor.submit` (`CombinerExecutor.java:54-83`) relies on "enqueue, then read `s`" against "`s.set(0)`, then
    `q.isEmpty()`". The queue is Netty's `MpscUnboundedArrayQueue` with chunks of 1024
    (`PlatformDependent.newMpscQueue()`, JCTools 4.0.7 shaded in Netty 4.2.20). An `offer` that finds the chunk full
    publishes with `soProducerIndex(pIndex + 2)` (JCTools `BaseMpscLinkedArrayQueue.java:764`, an ordered store,
    after `casProducerIndex(pIndex, pIndex + 1)` at line 393), and `isEmpty()` (line 218,
    `(lvConsumerIndex() - lvProducerIndex()) / 2 == 0`) and `poll()` (line 303) treat the odd index as empty.
    Store buffering between that ordered store and `s.set(0)` would leave the action in the queue until the next `submit`.
    The distilled shape is allowed by JAM21 (`herd/CombinerResizeSb.java.litmus`: Sometimes).
    It needs 1023 queued actions and a combiner that drains them all during one `offer`: too large for the checker,
    and a very narrow window in practice.
    `MessagePassingQueue.MpSc` uses the same queue family with chunks of 16 but counts elements with a volatile
    `wip` increment after the inner `add`; `MessageQueueResizeLitmusTest` explores a drain racing with the offer that
    crosses the chunk boundary: 451 executions under `jmm`, always all 17 elements in order.
  - `ResourceManager.withResource` checks the status and then inserts (`checkStatus()`, then `resources.compute`),
    while `shutdown()`/`close()` set the status and then iterate: a resource created in between is never shut down or
    closed ("Close the resource manager, all resource are closed forcibly."). Plain check-then-act, not tested
    (fifth structure).
- All logs start with `NETTY_ENV …` (where Netty is involved): `hasUnsafe=true`, the chunked MPSC queue is
  `io.netty.util.internal.shaded.org.jctools.queues.MpscChunkedArrayQueue` (the `Unsafe` variant).
- Every test class runs its code paths once on the plain JVM before a checker is attached (companion `init`,
  `WARMUP …` lines), so static initialisers are not part of the explored executions. Assertions are disabled
  (`$assertionsDisabled read=true` in the graphs).
- The litmus programs model the event loop with `LoopExecutor` (`tests/OutboundMessageQueueLitmusTest.kt`): the
  program's main thread is the event loop, tasks from other threads go through a `ConcurrentLinkedQueue` and are run
  by the main thread, which gives the happens-before edge a real executor gives.
- Not tested: the reworked `MessagePassingQueue` of `master` (after 5.2.3: `add()` increments `wip` before it
  publishes the element, `drain`/`clear` wait for the producer in a loop).
- `tests/VertxSupport.kt` gained two helpers (`litmusByCategory`, `witness`) after the first four classes had run;
  the helpers those classes use are unchanged, but line numbers of `VertxSupport.kt` in their stack traces are
  those of the earlier version.
- `out/upstream/` holds the `master` files fetched for comparison (2026-11-18, `master` at be9ef73df85c) and Netty's
  `PlatformDependent.java` of 4.2.20.Final.
- herd7/JAM21 (`herd/*.java.litmus`): `AccessModeSb` Sometimes, `AccessModeSbVolatileTwin` Never,
  `CombinerResizeSb` Sometimes, `ClearDoubleReadCorr` Sometimes, `ClearOverwriteAfterReadCorw` Never.
