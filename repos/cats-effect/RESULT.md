# typelevel/cats-effect — org.typelevel:cats-effect_2.13:3.7.1 (with cats-effect-std_2.13:3.7.1, cats-effect-kernel_2.13:3.7.1)

Scouting pass (scout mode of the brief): 11 of the 12 allowed `hunt-*` calls were used
(1 fetch, 2 compiles, 7 `hunt-run-class`, 1 `hunt-run`); `hunt-herd` was used in addition (it does not count).
JDK 17. Every run used `HUNT_JVM_ARGS="-Dcats.effect.tracing.mode=none"` (see Notes).
jcstress was not run and no finding was re-run: F1 is a **candidate** for the lead to re-verify.

## Scope
Almost all of cats-effect is expressed as `IO`/`F[_]` values and needs a running `IORuntime`, i.e. a thread
pool the checker does not control. What can be driven directly are the runtime's own concurrent structures.
Four of them were chosen, all with plain or release-mode accesses on at least one side (GUIDE §3a, 1–3):

1. `cats.effect.unsafe.LocalQueue` — the work-stealing queue of a worker ("Fixed length, FIFO, single
   producer, multiple consumer, lock-free, circular buffer queue"). The owner stores into a plain array and
   publishes the tail with `lazySet`; stealers read the tail with a volatile load and claim elements with a
   CAS on a packed head. Tested alone, and together with the two steps of
   `WorkStealingThreadPool` that decide whether a parked worker is woken (flag-then-check, F1).
2. `cats.effect.CallbackStack` — listener stack of `IODeferred` (`Deferred[IO, A]`) and of fiber joins.
   Plain `callback`/`next` fields, `head.lazySet(null)`, and a `pack()` that relinks nodes with plain
   writes while `apply()` reads them ("Concurrent readers ie `CallbackStack#apply` may read a stale value
   for `next` still pointing to this node").
3. `cats.effect.unsafe.TimerHeap` — per-worker timer queue; "This is entirely subject to data races".
   On the JVM `heap`, `size`, the slots and `Node.callback`/`canceled` are plain fields
   (`@volatileNative` is an empty annotation there).
4. `cats.effect.std.UnsafeUnbounded` — the MPMC linked queue behind `Queue.unbounded` and the waiter lists
   of the async queues; volatile links, plain payload ("You want a lazySet here").

Threading contracts were taken from the Scaladoc: `enqueue`/`dequeue` "Can '''only''' be correctly called
by the owner [[WorkerThread]]", `stealInto` "Can '''only''' be correctly called by a concurrent
[[WorkerThread]] which owns `dst`", `TimerHeap`: "modifications (insertion/removal) may only be performed on
its owner WorkerThread"; owner-only operations run in one thread (or in one non-parallel group).

Left out: `Queue.UnsafeBounded` (port of JCTools' `MpmcArrayQueue` without `peek`; the plain buffer slots
are guarded by volatile sequence numbers on both sides — budget); `ScalQueue` (ConcurrentLinkedQueues plus
`ThreadLocalRandom`: real randomness, volatile only); `WeakBag`, `WeakList`, `FiberMonitor` (weak
references, GC); `ThreadSafeHashtable`/`StripedHashtable` (synchronized; identity hash codes);
`LocalQueue.size()` ("This number is an approximation"), the metrics counters, and the overflow paths
`enqueueBatch`/`drainBatch` (need 256 queued fibers and a `ScalQueue`);
`WorkStealingThreadPool`, `WorkerThread`, `IOFiber`, `IODeferred`, `Dispatcher`, `Ref`, `Deferred` and all
`F[_]`-based `std` structures as such (need a runtime) — where their protocol matters (F1, `IODeferred`),
the few lines that touch the tested structure are written out in the test and are marked as such.

## Results
Litmus-style classes (`explore`) have `sc`/`jmm` methods that explore a small program and compare its
outcomes with the allowed set; "exhaustive" means the whole execution space was explored.
The two Lincheck classes run custom scenarios only (`iterations(0)`, at most 10,000 executions per scenario;
the log of a passing run does not say whether a scenario was exhausted).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| cats.effect.unsafe.LocalQueueTest | cats.effect.unsafe.LocalQueue | Lincheck, 2 custom scenarios: enqueue, dequeue (owner); steal = stealInto + own dequeues, isEmpty (stealer). Litmus `ownerAndTwoStealers` (owner + 2 stealers, every fiber obtained exactly once): exhaustive, 6,150 executions, 10 outcomes | not run | not run | PASS | NO-FINDING |
| cats.effect.unsafe.WstpLostWakeupLitmusTest | cats.effect.unsafe.LocalQueue + wake-up protocol of cats.effect.unsafe.WorkStealingThreadPool (its two `state` steps written out in the test) | litmus: `enqueue`; `state.get()` ‖ `state.getAndAdd(-DeltaSearching)`; `nonEmpty()` | PASS (5,000 runs on real threads, no model checker) | PASS (exhaustive, 3 outcomes) | FAIL (exhaustive, 4 outcomes: lost wakeup) | BUG-JMM-SB, provisional (F1) |
| cats.effect.unsafe.WstpWakeupRmwControlLitmusTest | same program, submitter reads the state with `getAndAdd(0)` (tokio's form) | litmus | not run | not run | PASS (exhaustive, 3 outcomes) | control for F1 |
| cats.effect.CallbackStackLitmusTest | cats.effect.CallbackStack | litmus, 4 programs: push, clearHandle, pack, apply (+ a probe that inherited atomic methods are modelled) | not run | not run | PASS (exhaustive: 9, 93, 101, 4 executions) | NO-FINDING |
| cats.effect.IODeferredProtocolLitmusTest | cats.effect.CallbackStack as driven by cats.effect.IODeferred (get / clear / complete written out in the test) | litmus, 3 threads: cancelled getter, arriving getter, completer | not run | not run | PASS (exhaustive, 14,093 executions) | NO-FINDING |
| cats.effect.unsafe.TimerHeapLitmusTest | cats.effect.unsafe.TimerHeap | litmus, 2 programs: insert, pollFirstIfTriggered, packIfNeeded (owner); steal; cancel from another thread | not run | not run | PASS (exhaustive: 92, 24 executions) | NO-FINDING |
| cats.effect.std.UnsafeUnboundedTest | cats.effect.std.UnsafeUnbounded | Lincheck, 3 custom scenarios: put, take | not run | not run | PASS | NO-FINDING |

`classic` and `sc` were not run for the classes whose `jmm` passed (`hunt-run-class` stops there).
The litmus classes have no Lincheck `classic` checker: their `classic` method repeats the program on real
threads. For F1 it was run once separately: 5,000 runs, no lost wakeup (4,789 / 202 / 9 for the three SC
outcomes) — thread start-up dominates there, so this says nothing about hardware.

## Findings

### F1. (candidate) A worker parks although a fiber was just scheduled on another worker's local queue, and nobody is notified — BUG-JMM-SB, provisional
- Test: `tests/WstpLostWakeupLitmusTest.kt`; logs `out/logs/cats.effect.unsafe.WstpLostWakeupLitmusTest.jmm.log`
  (outcomes and the execution graph of the lost wakeup), `….sc.log` and `….classic.log`.
  Control: `tests/WstpWakeupRmwControlLitmusTest.kt`, log `out/logs/cats.effect.unsafe.WstpWakeupRmwControlLitmusTest.jmm.log`.
  herd7: `herd/Wstp*.litmus`. jcstress draft: `jcstress/CatsEffectWstpLostWakeup.java` (not compiled, not run).
- Scenario. `WorkStealingThreadPool` cannot be created without starting its worker threads, so the test
  uses the real `LocalQueue` and writes out the pool's two accesses to its private `state` (an
  `AtomicInteger`: 16 high bits = unparked workers, 16 low bits = searching workers) with the library's
  constants. Two workers, both unparked, one of them searching and about to park:

  | submitter (worker that schedules a fiber) | parking worker (the last one searching) |
  |---|---|
  | `queue.enqueue(fiber, …)` | `prev = state.getAndAdd(-DeltaSearching)` |
  | `st = state.get()`; notified = `(st & SearchMask) == 0 && unparked < threadCount` | if `(prev & SearchMask) == 1`: pending = `queue.nonEmpty()` |

  | model | executions | outcomes |
  |---|---|---|
  | SC | 3 consistent (exhaustive) | notified=false pending=true; notified=true pending=true; notified=true pending=false |
  | JMM | 4 consistent (exhaustive) | the three above and **notified=false pending=false** |
  | JMM, control (`state.getAndAdd(0)` instead of `state.get()`) | 3 consistent (exhaustive) | the three SC outcomes only |

  `notified=false pending=false`: the submitter decides that no parked worker needs waking (a worker is
  still searching), and that worker, having left the searching state as the last searcher, looks at the
  queue, sees it empty and goes on to park. The fiber stays in the submitter's local queue.
- Explanation (library lines, access modes):
  - submitter = `WorkerThread.schedule` (`WorkerThread.scala:146-150`): `queue.enqueue(fiber, external, rnd)`
    then `pool.notifyParked(rnd)`. `enqueue` stores the fiber with a plain array store
    (`LocalQueue.scala:215`) and publishes the tail with `Tail.updater.lazySet(this, newTl)`
    (`LocalQueue.scala:222`, a **release** write of the volatile field `tailPublisher`).
    `notifyParked` starts with `notifyShouldWakeup()` (`WorkStealingThreadPool.scala:304, 360-363`):
    `val st = state.get()`, a **volatile read**, and returns without waking anyone unless
    `(st & SearchMask) == 0 && unparked < threadCount`.
  - parking worker (`WorkerThread.scala:462-475`, again `566-579`): `flagForParking`, then
    `pool.transitionWorkerToParkedWhenSearching()` = `state.getAndAdd(-DeltaSearching)`, a **volatile
    read-modify-write** (`WorkStealingThreadPool.scala:446`); if it was the last searcher,
    `pool.notifyIfWorkPending(rnd)` (`WorkStealingThreadPool.scala:373-390`) calls
    `localQueues(i).nonEmpty()`, i.e. `Head.updater.get(this)` and `Tail.updater.get(this)`
    (`LocalQueue.scala:719-720`, **volatile reads**); then `park(needsPoll)`.
  - In the reported execution graph: `T1:23 Write Release LocalQueue#1.Tail.tailPublisher write=1`
    (`LocalQueue.scala:222`), `T1:26 Read Volatile AtomicInteger#3.value read=131073` reading the initial
    value (one searcher); `T2:5/T2:6` the `fetchAndAdd(-65537)` reading 131073 and writing 65536;
    `T2:14 Read Volatile LocalQueue#1.Tail.tailPublisher read=0` (`LocalQueue.scala:720`) with `rf: T0:43`,
    the write of the constructor, although `T1:23` precedes `T1:26` in program order.
  - Pattern: store buffering. Thread A writes the tail and then reads the state, thread B writes the state
    and then reads the tail; both miss the other's write. A release write is not followed by a
    store-load barrier, and the submitter's volatile *read* of `state`, which comes before the parking
    worker's read-modify-write in the synchronization order, gives no happens-before edge to it, so
    nothing orders the tail write before the parking worker's read of the tail.
  - The other way to schedule from a worker has the same sequence: `queue.enqueueBatch(batch, self)`
    (`lazySet` at `LocalQueue.scala:359`) followed by `pool.notifyParked(rnd)`
    (`WorkerThread.scala:372-375, 495-498, 881-884`) — read from the source, not tested.
    Fibers offered through the external queue are not affected (`ScalQueue` is made of
    `ConcurrentLinkedQueue`s: volatile writes), nor is the `parked` flag (`lazySet` followed by the
    read-modify-write on `state`; herd7: `Never`).
- Contract. There is no user-facing sentence about wake-ups (`docs/schedulers.md` only says that a worker
  that "empties out its queue […] goes looking for another thread to "steal" from"). The property is the
  pool's own invariant:
  - `WorkerThread.schedule`: "Schedules the fiber for execution at the back of the local queue and notifies
    the work stealing pool of newly available work."
  - `WorkerThread.scala:468-471`: "If this was indeed the last actively searching thread, do another global
    check of the pool. Other threads might be busy with their local queues or new work might have arrived
    on the external queue. Another thread might be able to help."
  - `LocalQueue` Scaladoc: "The value of the `tail` published using ''release'' semantics can be properly
    detected by other threads using loads with ''acquire'' memory semantics".
  - tokio, which the pool is ported from ("heavily inspired by the `worker` and `idle` code from the
    `tokio` runtime"), reads the state at this point with a read-modify-write:
    `State(self.state.fetch_add(0, SeqCst))` (`idle.rs`, `notify_should_wakeup`, in 0.2.22 and on master),
    and says why. 0.2.22: "If at least one worker is spinning, work being notified will eventully be found.
    […] For this to happen, this load must happen before the thread transitioning `num_searching` to zero.
    Acquire / Relese does not provide sufficient guarantees". master (9597b6f1): "This must be a `SeqCst`
    RMW rather than a load: it is what makes the caller's preceding inject-queue push visible to a parking
    worker's subsequent unlocked queue-emptiness check." tokio's queue publishes its tail the same way
    (`tail.store(…, Release)`, `queue.rs:157` in 0.2.22). cats-effect uses a load (`state.get()`).
  - Effect: a missed wake-up, not a wrong result. The fiber runs when the submitting worker returns to its
    own queue, or when any later `notifyParked` or an expiring timer wakes a worker that then steals it.
    Until then a worker stays parked while work is pending; if the submitting worker's current fiber does
    not yield (long `IO.delay`, a thread-blocking call that waits for the scheduled fiber), the delay is
    as long as that. Whether this is a bug or tolerated best effort is the maintainers' call.
- Model cross-check (herd7, JAM21, `hunt-herd`): `WstpLostWakeup.java.litmus` (release write; volatile read
  ‖ getAndAdd; volatile read) — `Sometimes`; `WstpLostWakeupTokio.java.litmus` (`getAndAdd(0)` instead of
  the read) — `Never`; `WstpLostWakeupVolatileTail.java.litmus` (volatile tail write) — `Never`;
  `WstpParkedSignal.java.litmus` — `Never`. No access mode or fence in this code is outside the
  checker's model (`AtomicIntegerFieldUpdater` get/lazySet, `AtomicInteger` get/getAndAdd).
- Hardware: jcstress **not run** (scout mode). The pattern only needs a store buffer, so it is expected on
  x86-64 once the code is JIT-compiled: `AtomicIntegerFieldUpdater.lazySet` is `Unsafe.putIntRelease`
  (JDK 17 `AtomicIntegerFieldUpdater.java:504-507`), an intrinsic candidate whose plain Java body is
  `putIntVolatile` (`Unsafe.java:2239-2243`) — interpreted code therefore does not show it, a release store
  emitted by the JIT has no barrier after it, and the volatile read that follows is an ordinary load.
  This is reasoning, the generated code was not inspected. herd7 under the Arm model with HotSpot's
  instruction selection (`herd/README.md` of the hunt): `WstpLostWakeup-lse.litmus` and
  `WstpLostWakeup-llsc.litmus` — `Sometimes`.
- Upstream: not found. Issue and pull-request searches for `notifyShouldWakeup`, `notifyParked`,
  `lost wakeup`, `missed wakeup`, `lazySet`, `store buffer`, `SeqCst`, `StoreLoad`, `fetch_add`, `Dekker`
  return nothing about it; the open issues #4674 (`enqueueBatch` spinning; explained in its comments as a
  plain logic bug, proposed fix #4688) and #4628 (selector events) are different problems.
  `series/3.x` fetched on 2026-11-18 still has `val st = state.get()`,
  and its `LocalQueue.scala` is identical to 3.7.1.
- Verified: `jmm` FAIL and `sc` PASS on the same program, both exhaustive; the execution graph shows the
  library lines and access modes above; the control passes under `jmm`; JAM21 and the Arm model agree;
  the original tokio code and comments were read from the tokio repository.
- Not verified: the real `WorkStealingThreadPool`/`WorkerThread` code did not run under the checker — the
  two `state` accesses are transcribed from `WorkStealingThreadPool.scala:361` and `:446`, and the claim
  that nothing else in the pool repairs the miss before the worker parks rests on reading
  `WorkerThread.scala:462-475`; no hardware reproduction (the `classic` method starts two threads per run
  and cannot hit a window of a few instructions); no statement from upstream.
- Confidence: high that the relaxed model allows the outcome for this access sequence; medium that it is
  observable on hardware at a noticeable rate (the window is the store-buffer residency of one store);
  medium that it counts as a bug rather than accepted best effort. A jcstress run of the draft and a
  stress test of a real pool (two workers, one fiber started, the starting fiber then busy) would raise it.

## Tool gaps and limitations met
- No tool gap: no `sc` run failed. Atomics subclassed the Scala way (`CallbackStack`, `TimerHeap`,
  `UnsafeUnbounded.Cell` extend `AtomicReference`/`AtomicInteger`) are modelled through their inherited
  methods: the probe in `CallbackStackLitmusTest` gives the three SC outcomes for `set` and the fourth one
  only for `lazySet` under `jmm`.
- Limitation: `WorkStealingThreadPool` starts its worker threads in its constructor and `IODeferred`/`IOFiber`
  run only inside a runtime, so their steps had to be written out in the tests (F1, `IODeferredProtocolLitmusTest`).
- Limitation: with the default tracing mode `LocalQueue.dequeue`/`stealInto` store the fiber into their
  `WorkerThread` argument, which cannot be created without a pool; tracing was switched off instead.
- Litmus logs start with `[WARN] Failed to get object field offset for field arg$N` (captured variables of
  the thread lambdas); the explorations completed normally.
- A passing Lincheck run with custom scenarios prints no statistics, so it is not known whether
  `LocalQueueTest`'s and `UnsafeUnboundedTest`'s scenarios were exhausted within 10,000 executions.

## Notes
- All tests sit in the library's packages (`cats.effect`, `cats.effect.unsafe`, `cats.effect.std`):
  `LocalQueue` extends package-private Java classes and the pool constants are package-private.
  Run them with the fully qualified class name, e.g.
  `HUNT_JVM_ARGS="-Dcats.effect.tracing.mode=none" bin/hunt-run-class repos/cats-effect cats.effect.unsafe.WstpLostWakeupLitmusTest 180`.
  `LocalQueueTest`, `WstpLostWakeupLitmusTest` and its control also set that property in a static initializer.
- `-Dcats.effect.tracing.mode=none` is a supported setting ("Acceptable values are: NONE, CACHED, FULL");
  the default is `cached`, which adds plain metric counters and three extra `lazySet` calls to `LocalQueue`
  but does not change the accesses of F1.
- By design, seen or left untested: `TimerHeap` may hand a callback to both the owner and a stealer
  (outcomes with a count of 2 occur under `jmm`; `Node.getAndClear` is not atomic and the public
  `Scheduler.sleep` wraps the task in an `AtomicBoolean`, "run at most once"); a callback cleared in
  `CallbackStack` may still be invoked once. `UnsafeUnbounded`: clearing a cell through the handle returned
  by `put` is a plain write racing with the plain read in `take` — not tested, the callers in `Queue.scala`
  notify again unconditionally after clearing (`Queue.scala:648-654` and `813-825`; on cancellation
  `666`/`679` and `836`/`844`); `size()` was left out.
- Read but not tested (plain interleavings, a runtime is needed): the race in `IOFiber` between a callback
  and a `get` sequenced in a finalizer of a `cont` (the callback sees the `waiting` state before
  `state.wasFinalizing` is updated and gives up; `IOFiber.scala:788-800` and `701`), reachable through
  `Async.fromCompletableFuture` — already known upstream, pull request #4713 (open, 2026-11-06).
  `LocalQueue` keeps 16-bit head counters; tokio widened them ("Use wider integers when possible to
  increase ABA resilience", `queue.rs`) — not tested, needs 65,536 head movements inside one steal attempt.
- After the runs, two line references in comments were corrected (`tests/CallbackStackLitmusTest.kt:63`,
  `tests/IODeferredProtocolLitmusTest.kt:10`); no code changed and nothing was recompiled or re-run.
- `herd/`, `upstream/` (tokio and cats-effect files fetched read-only for comparison), `scripts/` and
  `inspect/` (class-file listing without a JVM) are working material; `jcstress/` holds an unverified draft.
