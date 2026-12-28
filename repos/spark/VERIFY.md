# apache/spark: verification

Verifier's re-check of the testing agent's three candidates (F1-F3) and its tool gaps.
Release tested: `org.apache.spark:spark-core_2.13:4.3.0` (tag `v4.3.0`, commit `98bc0212c947`), JDK 17.
The `sources/` files of `BlockInfoManager.scala` and `TaskContextImpl.scala` are identical to the `v4.3.0` tag
(fetched and compared with `diff`).
Eight `hunt-*` calls were used (one compile, seven runs), no jcstress (no relaxed-memory candidate).
The verifier's logs are in `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `BlockInfoManager.lockForReading` racing with `removeBlock` returns a read lock on the removed block (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 293-317, 324-330, 350-364, 632-652; contract lines 163, 347-348; classic re-run FAIL with the same results; trace checked step by step (the switch is inside `ConcurrentHashMap.remove`, before the bin is cleared); upstream: not found, unchanged on master HEAD and `branch-4.3` |
| F2 `TaskContextImpl` 4.3.0: completion racing with a kill whose interrupt listener throws skips the completion (or failure) listeners (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 200-206, 236-237, 334-374, 438-449; contract `TaskContext.scala:118, 168, 199`; classic re-run FAIL (`C=0 F=1 I=1`); trace checked; upstream: SPARK-60222 / apache/spark#59663, fixed on master only (fix version 4.4.0, unreleased) |
| F3 `TaskContextImpl` 4.3.0: a completion listener added from another thread takes over the listeners (BUG-SC) | REAL-BUG (BUG-SC, critical) | source lines 125-138, 221-237, 349-374, 414-435; contract `TaskContext.scala:124, 128`; classic re-run FAIL; new verifier test `FindingTaskContextListenerOverlapTest` shows two completion listeners running at once and the failure listener skipped under classic; upstream: same SPARK-60222 fix |
| G1 timed `Object.wait` in a `System.nanoTime()` deadline loop reported as a livelock (TOOL-GAP, presented as new) | genuine Lincheck defect, the same as gkd's G1 (not catalogued) | reduced in `tests/ToolGapTimedWaitMinTest.kt`: the timed wait fails without any clock, the untimed control passes, under classic and sc |
| G2 `sc` internal `NullPointerException` at thread start, then "hung" | genuine checker failure, not reduced, not catalogued | F1's `sc` re-run did not show the NPE; it hung instead with the test thread inside Lincheck's `Injections.lock`; either way the `sc` FAIL of F1 is not evidence |

## F1. `BlockInfoManager.lockForReading` racing with `removeBlock` returns a read lock on the removed block

**Source.** `acquireLock` (`BlockInfoManager.scala:293-317`) reads the wrapper from the `ConcurrentHashMap`
`blockInfoWrappers` (line 300) and then takes the wrapper's striped `ReentrantLock` (`withLock`, lines 304 and 127).
Nothing between line 300 and the grant at line 305 checks that the wrapper is still mapped.
`removeBlock` (lines 632-652) takes the same lock through `blockInfo` (lines 325, 329), unmaps the wrapper (line 642)
and resets the `BlockInfo` it keeps to unlocked: `readerCount = 0`, `writerTask = NO_WRITER` (lines 646-647).
The reader's grant function (lines 355-363) only checks `writerTask == NO_WRITER`; it raises `readerCount` and
records the lock in `readLocksByTask` (lines 358-359).
The lock outlives the wrapper on purpose (comment at lines 191-198), so the stale wrapper can still be locked.
The agent's explanation is correct, lines included.

**Contract.** "@return None if the block did not exist or was removed (in which case no lock is held), or
Some(BlockInfo) (in which case the block is locked for reading)" (`BlockInfoManager.scala:347-348`);
"This class is thread-safe." (line 163).
Spark's own test asserts the same thing for the blocking calls: "removing a block causes blocked callers to receive
None", master `core/src/test/scala/org/apache/spark/storage/BlockInfoManagerSuite.scala:346-366`, which avoids this
interleaving with `Thread.sleep(300)  // Hack to try to ensure that both future tasks are waiting` (line 360).

**Test.** The scenario respects the protocol: each thread runs under its own task's thread-local `TaskContext`
(as `BlockInfoManagerSuite.withTaskId`), both tasks are registered, and task 0 holds the write lock that
`removeBlock` requires (line 630: "This can only be called while holding a write lock").
In both sequential orders `lockForReading(1, blocking = false)` returns `None`: before the removal task 0 holds the
write lock, after it the block is unmapped.
Objects are created in the test constructor; the only static state is Spark's `TaskContext` thread-local, which every
operation sets and unsets.

**Evidence.** `classic` (real execution of the chosen interleaving) re-run: FAIL,
`lockNewBlockForWriting(0): true | removeBlock(0): void ‖ lockForReading(1): true | taskLockCount(1): 1, blocks(): 0`
(`out/verify-logs/FindingBlockInfoRemovedBlockReadLockTest.classic.log`, same as the agent's log).
I read the trace of the agent's log: task 0 is inside `ConcurrentHashMap.remove` (line 642, `replaceNode`) and the
switch comes right before `setTabAt(tab, 8, null)` stores the cleared bin; task 1's `get` (line 300) still sees the
node and returns the wrapper; task 1 blocks on the striped lock ("active lock detected"); task 0 stores the cleared
bin, sets `readerCount = 0`, `writerTask = -1` (lines 646-647) and unlocks; task 1 gets the lock, reads
`writerTask = -1`, sets `readerCount = 1` and adds the block to its `readLocksByTask` multiset.
This is a plain interleaving, so no checker-model artefact (addendum B1) applies; no B3 shape is involved.
The agent's `jmm` run fails with the same results; `sc` crashed inside the checker (G2), not evidence.

**Consequence (from the code, not run).** `BlockManager.getLocalValues` (line 1153) gets `Some`, finds no data
(`removeBlockInternal` drops memory and disk copies before `blockInfoManager.removeBlock`, lines 2396-2403) and calls
`handleLocalReadFailure` (lines 1127-1131), whose `unlock` throws "block does not exist"
(`BlockInfoManager.scala:325-327, 448`); `releaseAllLocksForTask` throws again at line 560.
If the block id is put again meanwhile, task 1's later `unlock` finds the new wrapper and, since `unlock` does not
check who holds the write lock (lines 449-454), clears another task's write lock.

**Upstream.** Not found.
JIRA (`project = SPARK AND text ~ "BlockInfoManager"`, 28 issues; `text ~ "lockForReading"` and
`text ~ "removeBlock" AND text ~ "race"` since 2021-11, none; `text ~ "acquireLock"`, 2 unrelated) and GitHub
searches (`repo:apache/spark BlockInfoManager removeBlock|lockForReading|stale wrapper`) find only the
`unlock` vs `releaseAllLocksForTask` races (SPARK-38675, SPARK-50771, SPARK-53807) and unrelated changes.
`BlockInfoManager.scala` at master HEAD `4f8c9d9087d1` (2026-12-12) and at `branch-4.3` HEAD is identical to `v4.3.0`;
the last change was SPARK-58690 (2026-08-18, typos). The look-up-then-lock shape dates from SPARK-37356
(apache/spark#34632, Spark 3.3).

**Severity: high.** A core operation returns a wrong result: a read lock on a removed block, which stays in the
task's lock bookkeeping.

## F2. `TaskContextImpl` (4.3.0): completion racing with a kill whose interrupt listener throws skips the completion listeners

**Source.** `invokeListeners` (`TaskContextImpl.scala:334-436`) lets one thread at a time run listeners: in a
`synchronized` block it returns at once if `listenerInvocationThread` is set (lines 349-352), otherwise registers the
current thread (line 357).
The registered thread drains only the stack it was called with (`getNextListenerOrDeregisterThread`, lines 361-370)
and deregisters when that stack is empty (line 365).
`markInterrupted` (lines 438-449) runs the interrupt listeners outside `invokeListeners` (lines 299-332); when one
throws, it calls `markTaskFailed` (line 447), which records the cause (lines 201-204) and runs the failure listeners
through `invokeListeners` (lines 205, 291-297).
`markTaskCompleted` runs the completion listeners through `invokeListeners` (lines 236-237).
So when the kill thread holds the slot for the failure listeners, the task thread's `markTaskCompleted` returns at
line 352 and its completion listeners stay on their stack; in the opposite order the failure listeners are skipped.
The comment at lines 127-129 ("adding the new listener to `onCompleteCallbacks` will cause that thread to execute the
new listener") assumes the holder runs completion listeners, which is false when it runs failure listeners.

**Contract.** Completion listener: "This will be called in all situations - success, failure, or cancellation."
(`TaskContext.scala:118`); failure listener: "Adds a listener to be executed on task failure" (line 168); interrupt
listener: "Exceptions thrown by the listener will mark the task as failed" (line 199).

**Evidence.** `classic` re-run: FAIL, `markTaskCompleted(): void ‖ markInterrupted(): void | listenersRun(): C=0 F=1
I=1 overlap=false` (`out/verify-logs/FindingTaskContextCompletionSkippedTest.classic.log`).
Every sequential order gives `C=1 F=1 I=1`.
Trace (agent's log): the kill thread runs `I` (throws), `markTaskFailed` sets `failureCauseOpt`, `invokeListeners`
registers the kill thread (line 357) and starts `F`; switch; the task thread's `invokeListeners` reads
`listenerInvocationThread = Some(kill thread)` (line 350) and returns; the kill thread finishes `F`, finds the failure
stack empty and deregisters (line 365). The agent's `sc`/`jmm` runs found the mirror order (`C=1 F=0`).
Plain interleaving of `synchronized` blocks and one volatile field: no checker artefact.

**Upstream (GET requests, 2026-12-12).** Known and fixed on master only.
- JIRA SPARK-60222 "Keep task completion listeners on the completing thread when another thread invokes listeners":
  created 2026-10-13, Resolved / Fixed 2026-10-31, Affects Version 4.3.0 and 4.4.0, Fix Version 4.4.0.
- apache/spark#59663 (base `master`, closed 2026-10-31; Spark's merge script commits and closes, so GitHub shows it as
  not merged): commit `ff82f3a67e16df106ec15a970910950a35cf3112` on master ("Closes #59663 from
  viirya/SPARK-60222-listener-handover"; master is 858 commits ahead of it, 0 behind). Its description names this case:
  "a kill thread running failure listeners because an interrupt listener threw ... `TaskContextImpl.markTaskCompleted`
  returns without running the completion listeners, and the other thread only drains its own stack, so the completion
  listeners never run. Failure listeners that another thread queues while the completing thread runs the completion
  listeners are dropped the same way."
- Not in `v4.3.0` (the tag and the commit have diverged), not on `branch-4.3`: the file's history there ends with
  SPARK-60554, 60556, 60567 (2026-11-06) and 60992 (`56909c7a4e`, 2026-11-16), and its `invokeListeners` still has the
  "do nothing" return (`branch-4.3` line 392). No later release exists: Maven Central's newest `spark-core_2.13` is
  4.3.0, and there are no `v4.3.1` or `v4.4*` tags.

**Severity: high.** A notification is lost: the completion listeners, which close readers and free task resources,
never run.

## F3. `TaskContextImpl` (4.3.0): a completion listener added from another thread while the task completes takes over the listeners

**Source.** First window: `markTaskCompleted` sets `completed = true` in one `synchronized` block (inside
`nextPreCompletionListener`, lines 221-226) and claims the slot in another (line 237 → lines 349-358).
`addTaskCompletionListener` pushes its listener and reads `completed` (lines 126-135), and if it is true runs the
completion listeners itself (lines 136-138).
A thread that adds a listener in the window runs all completion listeners, including the task's failing one, and gets
the `TaskCompletionListenerException` (lines 430-435); the task thread then claims an empty stack and returns
normally, so `runTaskWithListeners` (`TaskContext.scala:233-261`, the `finally` at lines 257-259) and `Task.run`
(`scheduler/Task.scala:147`) report success.
Second window: when a listener throws, the registered thread clears `listenerInvocationThread` without the lock
(line 415), calls `markTaskFailed` (line 416) and re-registers in the `finally` only if the slot is empty
(lines 420-424). Whether or not it re-registers, it goes back to its loop (line 374) and keeps popping the completion
stack, so a thread that claimed the slot meanwhile and this thread run completion listeners at the same time; and if
the claim comes before `markTaskFailed` reaches `invokeListeners`, the failure listeners are skipped (line 352).

**Contract.** "Listeners are guaranteed to execute sequentially." (`TaskContext.scala:124`);
"Exceptions thrown by the listener will result in failure of the task." (line 128).

**Evidence.** `classic` re-run of the agent's test: FAIL, `markTaskCompleted(): void ‖ addTaskCompletionListener():
TaskCompletionListenerException | C0=1 C1=1 C2=1 F=1 overlap=false`
(`out/verify-logs/FindingTaskContextFailureListenerLostTest.classic.log`); every sequential order makes
`markTaskCompleted` throw and `addTaskCompletionListener` return normally.
The trace matches the explanation: the switch is right after `completed = true`, before the `synchronized` block at
line 349; the other thread runs `C2`, `C1` (throws), `F`, `C0` and throws; the task thread then registers, finds the
stack empty and returns.
The agent's `overlap=true` came only from `sc`/`jmm`, so I wrote `tests/FindingTaskContextListenerOverlapTest.kt`:
the same listeners and threads, both operations swallow the `TaskCompletionListenerException`, and the post part
returns only the overlap flag. `classic`: FAIL, `overlap(): true` (`out/verify-logs/FindingTaskContextListenerOverlapTest.classic.log`).
Its trace: the task thread runs `C1`, which throws, clears the slot (line 415) and enters `markTaskFailed`; switch;
the other thread pushes `C2`, reads `completed = true`, registers itself and starts `C2`; switch; the task thread's
`invokeTaskFailureListeners` finds the slot taken and returns (so `F` does not run), its `finally` does not
re-register, and its loop pops `C0` and runs it while `C2` is still running (`active.incrementAndGet(): 2`); it then
finds the stack empty and clears the slot that the other thread holds (line 365).
Plain interleavings of `synchronized` blocks and one volatile field: no checker artefact.

**Upstream.** The same SPARK-60222 / apache/spark#59663 / `ff82f3a67e` (status as in F2). Its description: "When a
listener throws, the failure listeners run nested in the current invocation instead of clearing and reclaiming
`listenerInvocationThread`, which left a window in which another thread could take over the listeners", and
"`markTaskCompleted` claims the listener invocation in the same synchronized block that sets `completed`"; its tests
include "a listener added from another thread as completion starts does not take over the listeners" and "a failing
listener does not let another thread take over the listeners". The agent's master copy
(`scala-src/org/apache/spark/TaskContextImplFixed.scala`, identical to master HEAD's `TaskContextImpl.scala` up to the
renamed class) passes F3's scenario (`out/logs/TaskContextFixedLateListenerTest.classic.log`: 5000 invocations;
`.sc.log`: exhausted after 56).

**Severity: critical.** The documented mutual exclusion of listeners is broken: two completion listeners run at the
same time, and in the same execution the failure listener is skipped; in another interleaving a listener's exception
goes to an unrelated thread and the task succeeds. (If the lead counts only locks as "mutual exclusion", this is high.)

## Tool gaps

### G1. A timed `Object.wait` is reported as a livelock: genuine, the same defect as gkd's G1, not catalogued

`tests/ToolGapTimedWaitMinTest.kt` runs one handoff three ways: a waiter loops `while (!done) wait` inside
`synchronized(lock)` in a started thread; the main thread sets `done` and calls `notifyAll` under the lock, then joins.
The waits: `wait()` (control), `wait(1000)` (gkd's shape, no clock) and `wait(remaining)` with a `System.nanoTime()`
deadline one day away (the agent's G1, the shape of master `TaskContextImpl.awaitListenerInvocationHandover`,
master lines 444-459).

- `classic`: control PASS; `wait(1000)` FAIL and the deadline variant FAIL, both "All unfinished threads are in
  livelock due to non-terminating loops" after 5001 iterations: the waiter holds the monitor, the trace shows `WAIT`
  on every iteration, and the main thread stays at `MONITORENTER` ("lock is already acquired")
  (`out/verify-logs/ToolGapTimedWaitMinTest.classic.log`).
- `sc`: control `exhausted=true completed=2 values={true=2}`; both timed variants `exhausted=false completed=1`, then
  the same livelock (`out/verify-logs/ToolGapTimedWaitMinTest.sc.log`).

The timed wait fails without the clock, so the constant `System.nanoTime()` (1337 under the checkers) plays no part:
G1 is gkd's G1 (`repos/gkd/tests/ToolGapTimedWaitTest.kt`, its logs show the same pattern). What Lincheck does wrong:
the instrumentation replaces `wait(J)V` and `wait(JI)V` by `Injections.waitWithTimeout`
(`lincheck-src/jvm-agent/.../MonitorTransformers.kt:264-313`), and `ManagedStrategy.wait` starts with
`if (withTimeout) return // timeouts occur instantly` (`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1226`),
shared by the classic and the event-structure strategies. A timeout that "occurs instantly" would be a legal
spurious wake-up only if the monitor were released and other threads could run before it is re-acquired; here the
modelled monitor is never released, so the notifier can never enter and a guarded wait loop never ends.
Not in `data/lincheck-issues.json` (L34 is the timed *park*, a different path). Consequence for Spark: the master
version of `TaskContextImpl` cannot be checked on F2's scenario (`TaskContextFixedTest` classic FAIL with this
livelock, `sc`/`jmm` TIMEOUT).

### G2. `sc` internal `NullPointerException` at thread start, then "hung": genuine checker failure, not reduced

The agent's `FindingBlockInfoRemovedBlockReadLockTest.sc` log shows `NullPointerException` at
`ExecutionImpl.add(Execution.kt:198)` from `EventStructure.addThreadStartEvent(EventStructure.kt:1369)`, then "The
execution has hung". My re-run (`out/verify-logs/FindingBlockInfoRemovedBlockReadLockTest.sc.log`) had no NPE but
hung too, with test thread 0 inside Lincheck's own `Injections.lock` (`LinkedHashMap.getOrDefault`) under
`ConcurrentHashMap.computeIfPresent` at `BlockInfoManager.scala:227`. So the failure is not deterministic. An
internal NPE is a Lincheck defect whatever the test does; it is not in the catalogue, and metabase met the same NPE
(`repos/metabase/RESULT.md:188-194`). Not reduced (it does not recur on demand). The `jmm` and `classic` runs of the
same scenario reach the bug, so it does not affect F1.

### L26 (partly fixed, catalogued)

TIMEOUTs of the random `BlockInfoManagerTest`, `KeyLockTest` and the master F3 scenario under `jmm`: not re-checked
(catalogued defect, no candidate depends on them).

## Runs made by the verifier

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/spark tests/ToolGapTimedWaitMinTest.kt tests/FindingTaskContextListenerOverlapTest.kt` | compiled |
| 2 | `hunt-run FindingBlockInfoRemovedBlockReadLockTest classic 120` | FAIL (28.8 s), `lockForReading(1): true` |
| 3 | `hunt-run FindingTaskContextCompletionSkippedTest classic 120` | FAIL (31.7 s), `C=0 F=1 I=1` |
| 4 | `hunt-run FindingTaskContextFailureListenerLostTest classic 120` | FAIL (58.1 s), exception on the other thread |
| 5 | `hunt-run FindingTaskContextListenerOverlapTest classic 120` | FAIL (72.9 s), `overlap(): true` |
| 6 | `hunt-run ToolGapTimedWaitMinTest classic 120` | FAIL (17.3 s): control PASS, both timed waits livelock |
| 7 | `hunt-run ToolGapTimedWaitMinTest sc 120` | FAIL (11.6 s): control exhausted, both timed waits livelock |
| 8 | `hunt-run FindingBlockInfoRemovedBlockReadLockTest sc 120` | FAIL (79.3 s): "hung" inside `Injections.lock`, no NPE (G2) |

All with `HUNT_LOG_DIR=repos/spark/out/verify-logs`. Stories checked with
`publish/build_findings_report.py --check-story` (0 problems for F1, F2, F3). Explanations: F1's brief corrected
(Spark's test uses the blocking calls), F2's and F3's upstream status made precise, F3 gains the classic evidence of
the overlap; every line number in them was checked against `sources/`.
