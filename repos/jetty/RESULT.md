# jetty/jetty.project — org.eclipse.jetty:jetty-util:12.1.16

JDK 17 (the default). Second run, scout mode: 13 of the 18 `hunt-*` calls used (1 fetch, 3 compiles, 9 test runs).

## Scope
`jetty-util` has very few relaxed accesses: the only release write is the `lazySet` in
`thread.SerializedInvoker.offer` (`SerializedInvoker.java:140`), the only `getPlain` is in the statistic
`ThreadIdPool.size()`. Everything else is volatile/CAS or lock-based. Four structures were chosen, in the order of
GUIDE §3a and of the brief:

1. `thread.SerializedInvoker` — the `lazySet` link (`penultimate._next.lazySet(link)`, line 140) read by the running
   thread's spin in `Link.next()` (lines 235–245), and the hand-over through `_tail.getAndSet` / `compareAndSet`.
   Contract: "Ensures serial invocation of submitted tasks" (line 29); `offer`: "Arrange for a task to be invoked,
   mutually excluded from other tasks" (line 104). The tasks of the test write plain fields, so a missing
   happens-before edge between two tasks shows up as a lost or overwritten log entry.
2. `BlockingArrayQueue` (growth strategy changed in 12.1.2, per the deprecation notes at lines 97–101) — plain
   element slots written under the tail lock (`lockedAddToTail`, line 844) and read/cleared under the head lock (`lockedTakeFromHead`, lines 858–859); the only
   link between the two sides is the `AtomicInteger _size` (lines 874, 891), read without a lock in `poll`/`peek`
   (lines 235, 296). Capacity 1 growing to 3 (`ArrayUtil.growCapacity(1, 1, 3) = 3`), so the scenarios cover the grow
   under both locks, the full queue and the wrap-around. Contract: `java.util.concurrent.BlockingQueue`
   (class Javadoc line 29: "A BlockingQueue backed by a circular array capable of growing"). Only the non-blocking
   methods (`offer`, `poll`, `peek`, `size`, `remove(Object)`).
3. `ConcurrentPool` (FIRST strategy) — the plain `pooled` field ("not volatile as it is set once and then never
   changed. Other threads accessing must check the state field above first", lines 434–437), the `AtomicBiInteger`
   entry state, and the `Holder.acquired()` spin that waits for `released()` (lines 699–717). Contract: `Pool.acquire()`
   "@return an entry from the pool or null if none is available" (`Pool.java:51`).
4. `IteratingCallback` — the iterate/succeeded/failed/abort state machine (all transitions under an `AutoLock`,
   callbacks outside it). Contract: "This invocation is always serialized with respect to the execution of
   process()" (line 169–170), "Calls to this method are serialized with respect to onAborted, process,
   onCompleteFailure and onCompleted" (lines 182–183), `iterate()`: "process() will be called during or soon after
   ... by one thread only" (lines 328–331), `abort`: "@return true if abort was called before the callback was
   complete" (line 778).

Left out: `AtomicBiInteger` alone (a CAS wrapper over `AtomicLong`; it is exercised through `ConcurrentPool`, and the
experimental checker cannot model it, see tool gaps), `CountingCallback` (a single CAS loop), `Callback.Completable`
and `CompletableTask` (thin `CompletableFuture` subclasses), `thread.AutoLock` (a `ReentrantLock` wrapper),
`ThreadIdPool` (CAS only; `size()` is a statistic), `FuturePromise`/`FutureCallback` (results published through a
`CountDownLatch`), `DateCache` (volatile holder of final fields), the tries (`ArrayTrie` etc.: "not Threadsafe"),
`strategy.AdaptiveExecutionStrategy` (CAS state machine, but needs a started `ContainerLifeCycle` and executors;
over the budget of four structures), `QueuedThreadPool`/`ReservedThreadExecutor` (start threads, per the brief),
`SharedBlockingCallback`/`Blocker` (blocking, deprecated), statistics (`CounterStatistic`, `SampleStatistic`, …).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SerializedInvokerTest | org.eclipse.jetty.util.thread.SerializedInvoker | `run(id)` (task appends to a plain log, counts overlaps); 3 custom scenarios (1+1, 2+1, 1+1+1 tasks); `result()` after; 1000 executions each | not run | PASS | TIMEOUT (scenarios 1–2 passed; timed out in the 3-thread scenario 3) | NO-FINDING |
| SerializedInvokerThreeTest | org.eclipse.jetty.util.thread.SerializedInvoker | the 3-thread scenario alone, 300 executions | not run | not run | PASS | NO-FINDING |
| BlockingArrayQueueTest | org.eclipse.jetty.util.BlockingArrayQueue | `offer`, `poll`, `peek`, `size`, `remove(Object)`; 3 custom scenarios (grow during poll, full queue + wrap-around, remove vs poll/offer), 300 executions each | not run | not run | PASS | NO-FINDING |
| BlockingArrayQueueRandomTest | org.eclipse.jetty.util.BlockingArrayQueue | same, 30 random scenarios (2 threads × 3 ops, 2 before, 1 after) × 1000 | PASS | not run | not run | NO-FINDING |
| ConcurrentPoolTest (version 1, logs `*.v1.*`) | org.eclipse.jetty.util.ConcurrentPool | composite `acquireRelease`/`acquireRemove` operations | FAIL | FAIL (hang in the initial part) | FAIL (hang in the initial part) | WRONG-TEST (classic) / TOOL-GAP (sc, jmm) |
| ConcurrentPoolTest (version 2) | org.eclipse.jetty.util.ConcurrentPool | `create`, `acquire(slot)`, `release(slot)`, `remove(slot)`, `size`; 4 custom scenarios | FAIL (scenario 3) | not run (tool gap) | not run (tool gap) | BUG-SC candidate (F1) |
| FindingConcurrentPoolAcquireSkipsTest | org.eclipse.jetty.util.ConcurrentPool | custom scenario of F1 | FAIL | not run (tool gap) | not run (tool gap) | BUG-SC candidate (F1) |
| IteratingCallbackTest | org.eclipse.jetty.util.IteratingCallback | `offer` (work + `iterate`), `complete` (`succeeded`), `fail` (`failed`), `abort`; 6 custom scenarios, 200 executions each; `finish()` after checks the guarantees | PASS (run explicitly, addendum B2) | not run | PASS | NO-FINDING |

`ConcurrentPoolTest.sc.log` and `ConcurrentPoolTest.jmm.log` are the version-1 runs (identical to the `.v1.` copies);
`ConcurrentPoolTest.classic.log` is version 2. Version 2's `sc`/`jmm` were not run: the gap below makes them hang in
the initial part again (version 2 also acquires there).

## Findings

### F1. `ConcurrentPool.acquire()` returns `null` while an idle entry stays in the pool — BUG-SC (candidate)
- Test: `tests/FindingConcurrentPoolAcquireSkipsTest.kt`, log: `out/logs/FindingConcurrentPoolAcquireSkipsTest.classic.log`
  (first seen in `ConcurrentPoolTest` version 2, scenario 3, `out/logs/ConcurrentPoolTest.classic.log`).
  Explanation: `explanations/F1.md`, state story: `stories/F1.json`.
- Scenario and results (FIRST strategy, max 3; three entries with pooled objects 1, 2, 3, enabled idle in the
  constructor):

  | Thread 1 | Thread 2 |
  |---|---|
  | acquire(0): 1 | |
  | acquire(1): 2 | acquire(2): null |
  | remove(1): true | |
  | size(): 2 | |

  Entry 3 is idle from before thread 2's `acquire()` until after it; every sequential order gives thread 2 entry 2
  or entry 3.
- Explanation: `acquire()` (`ConcurrentPool.java:179–233`) reads `entries.size()` once (line 184) and tries
  `size` indexes of the `CopyOnWriteArrayList` one by one (`entries.get(index)`, line 194), keeping its index when the
  list changes. Thread 2 checks index 0 (entry 1, in use: lines 533–534) and index 1 (entry 2, which thread 1 has
  just acquired at line 541 and removed: `tryRemove` CAS at line 612, `entries.remove(holder)` at line 264, so
  `tryAcquire` fails at lines 524–525). The removal shifted entry 3 from index 2 to index 1. Thread 2's next index,
  2, is out of bounds (`IndexOutOfBoundsException` caught at line 217, new size 2 at line 221, index wraps to 0 at
  lines 228–229), its three tries are used up, and it returns `null` (line 232). A plain interleaving: no relaxed
  memory involved (the racing accesses are CASes, volatile reads and reads of a published
  `CopyOnWriteArrayList` array). In the trace thread 2 read slot 1 from the array
  copy it had fetched before the removal; the same result follows when it reads slot 1 between thread 1's
  `acquire()` and `remove()` (entry 2 in use). The other strategies run the same loop from another start index.
- Contract: `Pool.java:51`, `acquire()`: "@return an entry from the pool or null if none is available." The same
  wording is relied upon by `AbstractConnectionPool.acquire(boolean)` in jetty-client ("@return an idle connection or
  null if no idle connections are available",
  https://github.com/jetty/jetty.project/blob/jetty-12.1.x/jetty-core/jetty-client/src/main/java/org/eclipse/jetty/client/AbstractConnectionPool.java),
  which answers a `null` by trying to create a connection (`tryCreate`) and acquiring once more. The pool's
  documentation does not say that a scan may miss entries; the catch block's comment (lines 222–224) shows that
  concurrent removal during a scan was considered, but only for the case of an empty pool.
- Hardware: not a relaxed-memory pattern; reproduced by an interleaving under `classic`. No jcstress run (not
  store buffering), no herd test (not a `jmm`-only candidate).
- Upstream: not found (GitHub issue search for "ConcurrentPool acquire" and "ConcurrentPool IndexOutOfBoundsException";
  `acquire()` is unchanged on the `jetty-12.1.x` branch as of 2026-12-08; last change to the file: #15807, unrelated).
- Confidence: high that the behaviour is real (a two-thread interleaving with documented operations: entries
  are acquired and removed by their holder, as `AbstractConnectionPool.remove` does). Medium-to-low that the
  maintainers treat it as a bug: the consequence is a spurious miss (an extra connection or buffer, or a request that
  stays queued although an idle connection exists), and "null if none is available" can be read as a one-way
  statement. A maintainer's statement of the intended guarantee would settle it.

## Tool gaps and limitations met
- **`AtomicBiInteger.compareAndSet(long encoded, int hi, int lo)` is mis-modelled by the event-structure checker**
  (sc and jmm). `AtomicBiInteger` extends `AtomicLong` and overloads `compareAndSet`. The call
  `state.compareAndSet(encoded, 0, newMultiplexCount)` (`ConcurrentPool.java:541`, here `compareAndSet(0, 0, 1)`)
  is recorded as an `AtomicLong.compareAndSet(0, 0)`: the execution graph shows
  `T0:36: Write Volatile AtomicBiInteger#9.value write=0 compareAndSet(0, 0)` (`out/logs/ConcurrentPoolTest.v1.jmm.log`,
  lines 240–245), i.e. the first two arguments are taken as expected and new value and `encode(0, 1) = 1` is never
  written. The CAS reports success, the entry still looks idle, and the second `acquire()` of the single-threaded
  initial part takes the same entry and spins forever in `Holder.acquired()` waiting for `released()` →
  "The execution has hung" (livelock) under both `sc` and `jmm`. Every `ConcurrentPool` operation goes through
  these overloads, so `ConcurrentPool` (and `AtomicBiInteger`) cannot be checked by the experimental checker. The
  `classic` checker handles them correctly. No separate reproducer was written (scout mode); the single-threaded
  initial part of `ConcurrentPoolTest` (`acquire(); acquire()` on a pool of two idle entries) is one.
- `SerializedInvokerTest` under `jmm` timed out (120 s) in its three-thread scenario at 1000 executions; the same
  scenario alone with 300 executions passed (`SerializedInvokerThreeTest`, 54 s). Lock-heavy custom scenarios were
  kept at 200–300 executions for the same reason (known slowness, addendum B3).
- `[WARN] Failed to get object field offset for field arg$1 / arg$2` in the `jmm`/`sc` logs: hidden lambda classes
  (the JDK's and the tests' warm-up lambdas); no effect on the results.

## Notes
- WRONG-TEST, fixed: `ConcurrentPoolTest` version 1 had operations made of two pool calls (`acquire` then `release`
  or `remove`); another thread can legitimately see the intermediate state (both entries in use), which the
  sequential specification of a single operation does not allow (classic: `acquire(): null` between
  `acquireRelease(): [ok, true]` and the post part, `out/logs/ConcurrentPoolTest.v1.classic.log`). Version 2 has one
  pool call per operation; acquired entries are kept in per-thread slots of the scenario.
- `ConcurrentPoolTest` version 2 and the finding test report only *whether* an entry was acquired (version 2) or its
  pooled object (finding test) — FIRST only "favours the early entries" (`ConcurrentPool.java:392`), so the identity of
  the entry picked by a racing scan is not part of the contract. Version 2's scenario 4 (a second shape of the same
  scan miss) did not run because scenario 3 failed first.
- `IteratingCallbackTest` does not compare internal counts (how often `process()` or `onSuccess()` ran) with a
  sequential run: they legitimately depend on the interleaving (a sub-task may complete while `process()` is still
  running). `finish()` checks the documented guarantees instead (serialized callbacks; `onAborted` once iff `abort`
  returned true; `onFailure`/`onCompleted` once iff aborted or failed; no queued work left unprocessed when not
  completed) and returns the list of violations, which must be empty.
- `BlockingArrayQueue`: every shared access of the tested operations is under a lock or is the `AtomicInteger`
  `_size`; the `jmm` pass on the custom scenarios confirms that the cross-lock publication of the plain slots through
  `_size` is sound for these shapes.
- No copy of a structure tested in the first run.
- `gh api` did not work from this environment (`gh-wrapper: not a GitHub repo`); upstream checks used
  `curl https://api.github.com/...` and `raw.githubusercontent.com` GET requests.
