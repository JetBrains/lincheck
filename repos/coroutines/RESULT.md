# Kotlin/kotlinx.coroutines — org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0

Scout pass: 12 `hunt-*` calls (1 fetch, 4 compiles, 7 class runs), JDK 17, no extra JVM flags.
No candidate finding; two tool gaps; one timeout.

## Scope
kotlinx-coroutines-core is built almost entirely from atomicfu atomics (volatile fields with field updaters),
which cannot behave differently under `sc` and `jmm`.
A grep over `sources/` finds `lazySet` in four files and plain fields that the sources themselves mark as racy in three more places.
Four structures were tested, the rest is listed under "Left out":

- `kotlinx.coroutines.scheduling.WorkQueue` — a task is published with `buffer.lazySet(nextIndex, task)` followed by
  `producerIndex.incrementAndGet()` (`WorkQueue.kt:104-105`).
  Contract: "has only one producer (worker owning this queue) and any amount of consumers" (`WorkQueue.kt:25-26`),
  `poll`/`add` "called only by the owner of the queue" (71, 76): `add` and `poll` share a non-parallel group, `trySteal` is free.
  "[WorkQueue] provides semi-FIFO order" (30): an unfair `add` moves the previous task from the "last scheduled" slot
  to the buffer in two steps, so only fair adds are checked for linearizability;
  unfair adds are checked for "every task is handed out exactly once".
- `kotlinx.coroutines.channels.BufferedChannel`, through `Channel(UNLIMITED)` and `Channel(RENDEZVOUS)` —
  elements are stored with `lazySet` (`BufferedChannel.kt:2802-2804`, "following the safe publication pattern", 414-419);
  a suspended iterator keeps `receiveResult` and `continuation` in plain fields (1578, 1590, the latter `@BenignDataRace`)
  that the resuming thread reads and writes (`tryResumeHasNext`, 1686-1697);
  a cancelled sender's handler reads the element before it CASes the cell state (2831-2832).
  Contracts (`Channel.kt`): `trySend` "If this channel is currently full and cannot receive new elements at the time
  or is closed, this function returns a result that indicates a failure" (204);
  `tryReceive` "When the channel is non-empty, a successful result is returned … When the channel is empty,
  a failed result is returned" (607-609); `close` "Returns `true` if the channel was not closed previously and
  the call to this function closed it" (231); `onUndeliveredElement` "is called once for each element that was sent …
  but failed to be delivered", "Resources are never lost" (1228, 1253).
  Upstream's own Lincheck test (`ChannelsLincheckTest.kt`, tag 1.11.0, copy in `upstream/`) enables `trySend`, `isEmpty` and
  `isClosedForReceive` only for unlimited and conflated channels ("`trySend()` is not linearizable as it can fail due to
  postponed buffer expansion or make a rendezvous with `tryReceive`", lines 108-109, 148, 154),
  so these are checked for linearizability on `Channel(UNLIMITED)` only;
  the rendezvous channel is covered by assertion-style litmus blocks whose allowed outcomes follow from the contracts above.
- `kotlinx.coroutines.internal.LockFreeLinkedListHead` / `LockFreeLinkedListNode` — `_prev` and `_next` of a new node and
  the cached `Removed` marker are written with `lazySet` (`LockFreeLinkedList.kt:36, 63-64, 126-127`).
  Contract: "linearize all operations (both insert and remove) on the update of the next pointer" (15-17),
  `addLast` "Returns `false` if the list is closed" (79), `remove` "Returns `true` when removed successfully, or `false`
  if the node was already removed" (137).
  Tested directly and through its only user, the completion handlers of a `Job`: "Registers handler that is synchronously
  invoked once on completion of this job. When the job is already complete, then the handler is immediately invoked"
  (`Job.kt:300-302`).
- `kotlinx.coroutines.flow.StateFlowImpl` (`MutableStateFlow`) — "All methods of state flow are thread-safe and can be safely
  invoked from concurrent coroutines without external synchronization" (`StateFlow.kt:111-112`).
  A new value is written under the lock, but the updater walks the array of collector slots outside of it
  ("Benign race on element read from array", 352) while a subscriber stores a new slot into that array under the lock
  (`AbstractSharedFlow.kt:54`); the slot's state is reached through a final field (`StateFlow.kt:264`).

Left out:
- `selects.SelectImplementation` (two `@BenignDataRace` fields, `Select.kt:389, 430`): needs suspension, several clauses and
  cancellation at once. By reading only, not tested: the racing writers clear the fields (646, 751-752, 773-774)
  and the reader retries on `null` (636).
- `ConcurrentLinkedList` segments, `cleanPrev()` with `lazySet` (`ConcurrentLinkedList.kt:128`): reached only when an operation
  crosses a segment boundary. The one run with one cell per segment timed out; all other runs use the default 32 cells,
  so segment transitions were **not** exercised.
- `LockFreeTaskQueue`, `ResizableAtomicArray`, `OnDemandAllocatingPool`, `Mutex`, `Semaphore`, `CompletableDeferred`
  (volatile and CAS only, cannot differ between `sc` and `jmm`; budget),
  `ThreadSafeHeap` and `SharedFlowImpl` (their mutable state is guarded by a lock or is an atomic),
  `CoroutineScheduler` (own threads, parking, wall-clock time).

## Results
"Executions" are consistent executions the event-structure checker completed; "exhausted" means it reported
that nothing was left to explore. Every log starts with
`kotlinx.coroutines.Job loaded from …/lib-first/kotlinx-coroutines-core-jvm-1.11.0.jar, Implementation-Version=1.11.0`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| WorkQueueTest | kotlinx.coroutines.scheduling.WorkQueue | `add(task, fair = true)`, `poll` (owner group), `trySteal(STEAL_ANY)`: 2 custom + 8 random scenarios, up to 1000 executions each; 2 litmus blocks "every task handed out exactly once" with unfair adds, `STEAL_ANY` and `STEAL_BLOCKING_ONLY`: exhausted, 62 and 34 executions | not run | not run | PASS | NO-FINDING |
| ChannelTest | kotlinx.coroutines.channels.BufferedChannel | `Channel(UNLIMITED)`: `trySend`, `tryReceive`, `close`, `cancel`, `isClosedForSend`, `isClosedForReceive`, `isEmpty`, 4 custom + 4 random scenarios, **only up to 15 executions each**; `Channel(RENDEZVOUS)`: 5 litmus blocks, 13 to 214 executions each, none exhausted | not run | not run | PASS | NO-FINDING (samples) |
| ChannelRendezvousTest | kotlinx.coroutines.channels.BufferedChannel, `Channel(RENDEZVOUS)` | 6 litmus blocks, 4 to 37 executions under `jmm` and 4 to 48 under `sc`, one exhausted: all PASS under both; suspending `send`, `receive` + `tryReceive`, `close` in 4 custom scenarios: internal error of the checker under both | PASS | FAIL | FAIL | TOOL-GAP (T2) |
| ChannelRendezvousTest, first version (one cell per segment, up to 3000 executions per block) | same | 4 litmus blocks + the same 4 scenarios | PASS | TIMEOUT | TIMEOUT | limitation (L1) |
| LockFreeLinkedListTest | kotlinx.coroutines.internal.LockFreeLinkedListHead / LockFreeLinkedListNode | `addLast`, `remove`, `close`, and a traversal after the parallel part: 7 custom scenarios, up to 960 executions each; 2 litmus blocks on `Job.invokeOnCompletion` / `dispose` / `complete`: 222 and 52 executions, not exhausted | not run | not run | PASS | NO-FINDING |
| StateFlowCollectorTest | kotlinx.coroutines.flow.StateFlowImpl | 3 litmus blocks: second subscriber vs `value = 1`, first subscriber vs `value = 1`, two updaters with one collector: exhausted, 34, 32 and 6 executions | not run | not run | PASS | NO-FINDING |
| StateFlowCollectorTest, first version (`startCoroutine`) | same | the same 3 litmus blocks | PASS (real threads only) | FAIL | FAIL | TOOL-GAP (T1) |

What the parts are and what they returned:

- **WorkQueueTest** (`out/logs/WorkQueueTest.jmm.log`). Linearizability of the FIFO part against the test class run sequentially.
  Litmus: the owner thread does `add(1)`, `add(2)`, `poll()`, `add(3)` through the "last scheduled" slot (`WorkQueue.kt:79-83`),
  a second thread calls `trySteal` twice, the rest is drained after both joined; the only outcome in every execution is `111`
  (each task handed out once). Tasks carry a submission time far in the past, so the slot is always old enough to be stolen
  (Lincheck's managed strategies replace `System.nanoTime()` by a constant, `DeterministicTimeMethodDescriptor.kt`).
- **ChannelTest** (`out/logs/ChannelTest.jmm.log`).
  Unlimited channel: the 8 scenarios passed with at most 5 and then at most 15 executions per scenario (7.5 s and 16.1 s),
  then the time budget stopped the escalation.
  Litmus blocks on a rendezvous channel, coroutines without a dispatcher:
  `hasNext()`/`next()` vs `trySend(7)` — 214 executions, all `sent=1 received=7`;
  `receive()` vs `trySend(7)` — 210, all `sent=1 received=7`;
  `send(7)` vs `tryReceive()` — 213, all `got=7`, send completed;
  suspended `send(7)` with `onUndeliveredElement`, then `job.cancel(..)` vs `tryReceive()` — 15, all `got=-1 undelivered=1`, send cancelled;
  suspended `hasNext()`, then `trySend(7)` vs `close()` — 13: 2 × "sent, received 7", 11 × "trySend closed, hasNext false".
  In the first three blocks the second legal outcome (`trySend` fails, receiver stays suspended) was **never reached**
  by the checker, although 2000 real-thread runs of the same blocks show both (`ChannelRendezvousTest.classic.log`);
  in the cancellation block only "cancel wins" was reached.
- **ChannelRendezvousTest** (`out/logs/ChannelRendezvousTest.{jmm,sc,classic}.log`).
  Litmus blocks under `jmm` / `sc`: cancelled `send` vs `tryReceive` 5 / 5 executions;
  suspended `hasNext()`, `trySend` vs `close` 5 / 48; suspended `receive()` vs two `trySend` 4 / 4, exhausted
  (exactly one `trySend` succeeds and is received); `hasNext()`/`next()` vs `trySend` 37 / 37; `receive()` vs `trySend` 36 / 36;
  `send()` vs `tryReceive` 36 / 36. No forbidden outcome.
  The Lincheck part with `@Operation suspend fun send / receive` fails in its first scenario (`send(1)` in one thread, `receive()` in another)
  with an internal error of the checker under `sc` and `jmm` (T2).
  `classic`: 2000 real-thread runs of each of the 6 blocks, only allowed outcomes, and the classic checker passes the 4 scenarios
  with 1000 invocations each.
- **LockFreeLinkedListTest** (`out/logs/LockFreeLinkedListTest.jmm.log`).
  Seven custom scenarios (concurrent adds; remove of the last node vs add; a node removed while it is being added;
  two neighbours removed vs add; two nodes removed while each remover adds one; close vs adds; close vs removes vs add),
  each followed by a traversal of the list.
  `remove(v)` is a wrapper: it finds the first node holding `v` by following `nextNode` and calls `remove()` on it.
  Litmus on `Job()`: two threads call `invokeOnCompletion`, a third `complete()` — each handler ran exactly once in all 222 executions;
  a handler is disposed while another is registered and the job completes — the second handler ran exactly once in all 52 executions
  (the disposed one 0 times in 48 and once in 4).
- **StateFlowCollectorTest** (`out/logs/StateFlowCollectorTest.jmm.log`).
  A collector (or a second collector, whose slot goes into the existing slot array) subscribes while another thread sets `value = 1`:
  every collector ends with 1 in all 32 (34) executions. Two threads set 1 and 2 while a collector is subscribed:
  the collector ends with the final value in all 6 executions.

## Findings
None. No test failed for a reason that lies in kotlinx.coroutines.

The `jmm` passes agree with reading the sources: every `lazySet` is followed, in the same thread, by a volatile write or CAS
that the reader observes before it reads the lazily set location
(`producerIndex.incrementAndGet()` after the buffer `lazySet`; the cell-state CAS after the element `lazySet`;
the linking CAS after the node's `lazySet`s).
In `StateFlowImpl` the updater's unlocked read of a slot either follows the subscriber's critical section or really races
with the slot store; in the second case the slot's final field and the atomic behind it keep the read safe,
and the subscriber reads the new value after its own critical section.
The passes are weak evidence for `BufferedChannel` (samples of 13 to 214 executions, one of two outcomes reached, 15 executions
per scenario for the unlimited channel), and strongest where the exploration was exhausted (StateFlow, WorkQueue litmus);
for the Lincheck parts of `WorkQueueTest` and `LockFreeLinkedListTest` it is not known whether the scenarios were exhausted (L3).

## Tool gaps and limitations met
- **T1 — a coroutine started with `startCoroutine` inside checked code crashes the checker.**
  `[ERROR] java.lang.NullPointerException at MemoryLocationKt.getFieldAccessMemoryLocation(MemoryLocation.kt:61)` at the first
  field read in the suspend lambda's `invokeSuspend`; the NPE is thrown inside the code under test, where the coroutine machinery
  catches it and completes the coroutine with it. Same under `sc` and `jmm`, the block passes on real threads
  (`out/logs/StateFlowCollectorTest.{jmm,sc,classic}.run1-startCoroutine.log`,
  sources as run: `out/logs/StateFlowCollectorTest.kt.run1-startCoroutine.txt`, `HuntSupport.kt.run1-startCoroutine.txt`).
  Cause, from the Lincheck sources: calls into `kotlin.coroutines.intrinsics.IntrinsicsKt` are wrapped in an ignored section
  (`MethodCallTransformer.kt:58-63`, `isCoroutineInternalClass`), `createCoroutineUnintercepted` creates the coroutine object there
  (`create(probeCompletion)`), so the object tracker never sees it and `get(obj)!!` fails.
  Workaround used: `startCoroutineUninterceptedOrReturn`, which is inline and creates the coroutine through the lambda's `invoke`
  in analyzed code (`huntStart` in `tests/HuntSupport.kt`). No separate reproducer was written.
- **T2 — Lincheck's own suspending operations do not work under the event-structure checker.**
  Scenario `send(1)` in one thread and `receive()` in another on a rendezvous channel:
  `Expected to replay event with label [0, 46] Write(CancellableContinuationImpl@14::delegate, 15) but got
  Write(CancellableContinuationImpl@14::delegate, 47)`, then "Wow! You've caught a bug in Lincheck",
  under `sc` and `jmm`; the classic checker passes (`out/logs/ChannelRendezvousTest.{jmm,sc,classic}.log`).
  Likely cause, from reading only: the written delegate is `uCont.intercepted()`, and Lincheck's
  `ExecutionScenarioRunnerInterceptor.interceptContinuation` (`ExecutionScenarioRunner.kt:153-155`) allocates a new continuation
  in an ignored section on every (re)execution, so its object number differs on replay. Not reduced further.
- **L1 — explorations of channel code are slow, and a timed-out exploration leaves no information.**
  The first version of `ChannelRendezvousTest` (one cell per segment, up to 3000 executions) did not finish its first block,
  `receive()` vs `trySend`, in 180 s under `jmm` or `sc`; the log is empty because `explore` reports only at the end.
  With the default segment size the same block takes 6.4 s for 240 executions, and its longest execution grows from 324 to 690 events:
  a receiver and a sender can make each other retry on the next cell (the receiver poisons the cell of a sender that has taken it
  but not filled it yet, `BufferedChannel.kt:1054-1061`). Whether that exploration is finite was not determined.
  Unlimited channel, Lincheck part: 8 scenarios × 15 executions take 16 s. The first exploration in a JVM costs 4 to 10 s of start-up.
- **L2 — a bounded sample covers a narrow part of the executions.** The checker explores depth-first, the latest unvisited
  backtracking point first (`EventStructure.kt:168-176, 216-223` in the patched Lincheck):
  240 executions of `receive()` vs `trySend` all end with the same outcome; on real threads the other legal outcome appears
  in 2.5 to 13 % of 2000 runs of the three hand-off blocks (`ChannelRendezvousTest.classic*.log`).
- **L3** — a PASS of a Lincheck check under the event-structure checker carries no statistics, so for the Lincheck parts
  it is unknown whether "up to N executions" were exhausted (already reported by other agents).
- `[WARN] Failed to get object field offset for field arg$1` for the lambdas of the litmus blocks, and
  `[WARN] Irreducible CFG detected for kotlinx.coroutines.flow.StateFlowImpl::collect`; no effect seen.

## Notes
- **Jar.** Lincheck ships kotlinx-coroutines-core 1.7.3; the 1.11.0 jar from the coursier cache was copied to `lib-first/`
  and every test prints the code source of `kotlinx.coroutines.Job` (see above). The jar asks for kotlin-stdlib 2.2.20,
  the runs used Lincheck's 2.2.0; no linkage error occurred.
- **The 12 calls.** (1) `hunt-fetch`; (2) `hunt-compile`; (3) `StateFlowCollectorTest`: jmm FAIL, sc FAIL, classic PASS — T1;
  (4) `hunt-compile` with `huntStart`; (5) `StateFlowCollectorTest`: jmm PASS;
  (6) `ChannelRendezvousTest`, first version: jmm TIMEOUT, sc TIMEOUT, classic PASS; (7) `hunt-compile` with time budgets;
  (8) `WorkQueueTest`: jmm PASS; (9) `ChannelRendezvousTest`: jmm FAIL, sc FAIL, classic PASS — T2;
  (10) `LockFreeLinkedListTest`: jmm PASS; (11) `hunt-compile` of `tests/ChannelTest.kt` alone; (12) `ChannelTest`: jmm PASS.
  All runs with `hunt-run-class … 180`. Nothing was re-run to confirm a result.
- **Internal classes.** `WorkQueue` and `Task` are `internal`; `WorkQueueTest.kt` reaches them with
  `@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")` (compiles with kotlinc 2.2.0).
  `LockFreeLinkedListHead/Node` are public with `@InternalCoroutinesApi`.
- **Segment size.** The first version of `ChannelRendezvousTest` set `kotlinx.coroutines.bufferedChannel.segmentSize=1`
  (upstream's test runs set it to 1 or 2, `upstream/core-build.gradle.kts:194, 220-235`); every later run uses the default 32.
- **Helper versions.** `tests/HuntSupport.kt` changed between runs.
  `StateFlowCollectorTest` (call 5) and the first `ChannelRendezvousTest` (call 6) ran with one exploration of at most 6000 / 3000
  executions per block (`out/logs/HuntSupport.kt.run2.txt`); calls 8 to 12 ran with the current version, which repeats an exploration
  with 5, 15, 60, 240, … executions under a time budget. Its rule "stop when the longest execution grows 1.7 times from one step
  to the next" wrongly stopped the second Job block of `LockFreeLinkedListTest` at 52 executions (executions of different length,
  not growing ones); `ChannelTest` uses a looser rule.
- **Litmus blocks and coroutines.** The coroutines are started without a dispatcher, so a resumed coroutine runs on the resuming thread;
  `HuntCompletion` rethrows `Error`s because the checker aborts a thread by throwing one.
  In the cancellation block the job is cancelled with an explicit `CancellationException`, which avoids
  `JobCancellationException.fillInStackTrace` → `Throwable.setStackTrace` (`Exceptions.kt:40-52`) inside checked code; this was a precaution,
  the default path was not tried.
- **Not a wrong test, but by design:** the linearizability tests leave out what the sources or upstream's tests declare
  non-linearizable — unfair `WorkQueue.add`, `trySend` / `isEmpty` / `isClosedForReceive` on a rendezvous channel,
  a traversal of the linked list concurrent with updates.
- `ChannelUnlimitedTest` was written and compiled but never run; `ChannelTest` contains the same operations and scenarios, and the file was removed.
- `upstream/` holds the four files fetched read-only from GitHub (tag 1.11.0) that the comments cite.
