# apache/cassandra — org.apache.cassandra:cassandra-all:5.0.9

## Scope
Chosen, most valuable first (GUIDE §3a), all without initialising `DatabaseDescriptor`; JDK 17:

- `org.apache.cassandra.utils.concurrent.Accumulator` — plain `Object[]` slots published through a volatile
  counter with CAS "piggybacking": of the classes examined, the one whose correctness depends on what a plain
  array store/load pair and a *failed* CAS guarantee. Two relaxed-memory findings (F1, F2).
- `org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue` (package-private; test in the same package) —
  MPSC linked queue whose consumer publishes `head` and the self-links of removed nodes with `lazySet`.
  Relaxed memory changes nothing, but `remove(Object)` is broken under plain interleavings (F3).
- Written and compiled but **not run** (run budget cut because of machine contention):
  `OpOrder`, `WaitQueue`, `AsyncPromise` listeners (`IntrusiveStack`/`ListenerList`),
  `Condition.Async`/`CountDownLatch.Async` (lost-wakeup litmus).

Threading contracts used in the tests:
- `Accumulator`: "A simple append-only collection supporting an unbounded number of concurrent readers/writers,
  but a bounded number of items." `add`: "Note it is not guaranteed to be visible on exiting the method, if another
  add was happening concurrently; it will be visible once all concurrent adds (which are non-blocking) complete".
  So readers concurrent with *several* adders are checked only for what is promised (never a `null` element);
  sizes are checked after all adds returned, or with a single adder.
- `ManyToOneConcurrentLinkedQueue`: "A concurrent many-producers-to-single-consumer linked queue"; `poll`, `peek`,
  `isEmpty` ("When invoked by the consumer thread, the answer will always be accurate"), `size`, `drain` and
  `remove(Object)` are bound to one `consumer` group; the return value of `relaxedPeekLastAndOffer`
  ("potentially stale") is ignored.

Left out: `Ref`/`RefCounted` (static reaper thread, reference queues), `LoadingMap` (blocking, built on
high-scale-lib `NonBlockingHashMap`), `MemtablePool`, `ShareableBytes`, `BufferPool`, `InMemoryTrie`
(metrics registry / `DatabaseDescriptor` / off-heap), `SEPExecutor` (threads), `ExpiringMemoizingSupplier`,
`NonBlockingRateLimiter`, `ResourceLimits.Concurrent`, `IntegerInterval`, `ConcurrentBiMap`, `LockedDynamicList`
(volatile/CAS/lock only, lower value; `ConcurrentBiMap` documents its races), `WeightedQueue`, `Semaphore.Standard`
(thin wrappers over `java.util.concurrent`).

## Results
Random-scenario classes: 30 scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 3000 executions each.
Custom-scenario classes: `iterations(0)`, up to 10 000–50 000 executions per scenario.
`classic` was run for every class that was run (not only when `sc` failed), see "Tool gaps" for the reason.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AccumulatorSingleWriterTest | org.apache.cassandra.utils.concurrent.Accumulator | add (one writer); size, isEmpty, get, snapshot | PASS | PASS | PASS | NO-FINDING |
| AccumulatorConcurrentAddsTest | org.apache.cassandra.utils.concurrent.Accumulator | 2 custom scenarios: two adding threads (1 and 2 adds each), then size, snapshot | PASS | PASS | PASS | NO-FINDING |
| FindingAccumulatorLostAddTest | org.apache.cassandra.utils.concurrent.Accumulator | custom scenario: 3 concurrent adds, then size | PASS | PASS | FAIL | BUG-JMM-SB (F1) — candidate: hardware step not verified |
| AccumulatorLostAddLitmusTest | org.apache.cassandra.utils.concurrent.Accumulator | litmus (`explore`): 3 concurrent adds, then size | n/a | FAIL on budget only: not exhausted after 300 000 invocations; 153 397 executions, size 3 in all | not run | F1 (SC side, not exhaustive) |
| FindingAccumulatorNullElementTest | org.apache.cassandra.utils.concurrent.Accumulator | custom scenario: add ‖ add ‖ "get(0) returned null" | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |
| AccumulatorNullElementLitmusTest | org.apache.cassandra.utils.concurrent.Accumulator | litmus (`explore`): add ‖ add ‖ get(0) | n/a | PASS (exhausted: 320 executions, never null) | FAIL (exhausted: 400 executions, null in 56) | F2 |
| org.apache.cassandra.net.ManyToOneQueueTest | org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue | offer, relaxedPeekLastAndOffer (result ignored); consumer: poll, peek, isEmpty, size, drain | PASS | PASS | PASS | NO-FINDING |
| org.apache.cassandra.net.ManyToOneQueueRemoveTest | org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue | offer; consumer: poll, peek, remove(Object) | FAIL | FAIL | FAIL | BUG-SC (F3) |
| org.apache.cassandra.net.FindingManyToOneRemoveLosesOffersTest | org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F3) |
| OpOrderTest | org.apache.cassandra.utils.concurrent.OpOrder | start, close, Barrier.issue, isAfter, getSyncPoint().isFinished | not run | not run | not run | not run |
| WaitQueueTest | org.apache.cassandra.utils.concurrent.WaitQueue.Standard | register, signal, signalAll, cancel, checkAndClear, isSignalled | not run | not run | not run | not run |
| AsyncPromiseListenersTest | org.apache.cassandra.utils.concurrent.AsyncPromise | 5 custom scenarios: trySuccess, cancel, setUncancellable, addListener, then notified listeners | not run | not run | not run | not run |
| AwaitableLitmusTest | org.apache.cassandra.utils.concurrent.Condition.Async, CountDownLatch.Async | litmus: await vs signal / decrement | n/a | not run | not run | not run |

## Findings

### F1. `Accumulator.add`: with three concurrent adds, an added item never becomes visible — BUG-JMM-SB (candidate: verified under the model, hardware step not verified)
- Test: `tests/FindingAccumulatorLostAddTest.kt`, log: `out/logs/FindingAccumulatorLostAddTest.jmm.log`
  (`classic` PASS, `sc` PASS, `jmm` FAIL after 3 s);
  litmus: `tests/AccumulatorLitmusTest.kt` (`AccumulatorLostAddLitmusTest`), `sc` only: 300 000 invocations,
  153 397 consistent executions, `size()` = 3 in every one, execution space **not exhausted** (the run is marked
  FAIL for that reason alone, `out/logs/AccumulatorLostAddLitmusTest.sc.log`); its `jmm` method was not run;
  hardware: `jcstress/CassandraAccumulatorLostAdd.java` (could not be run, see below).
- Scenario and results (capacity 4):

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | add(1): void | add(2): void | add(3): void |
  | size(): 2 | | |

  `size()` runs after all three adds returned. Without a further `add` the third item stays invisible forever.
- Explanation (`sources/org/apache/cassandra/utils/concurrent/Accumulator.java`, events from the log):
  - Thread 3 owns slot 2. It stores the item with a **plain** array store, `values[insertPos] = item` (line 65,
    `T2:16`), reads `presentCount` = 0 (line 74, volatile), sees `values[0]` non-null through a racy **plain** read
    (line 75) and tries to count slot 0 for its owner: `presentCountUpdater.compareAndSet(this, cur, cur + 1)`
    (line 87). The CAS **fails** — thread 1 has just counted itself (`T2:28 ... read=1 compareAndSet(0, 1)`, no
    write event) — but line 88 sets `volatileWrite = true` regardless. Next iteration: `presentCount` = 1,
    `values[1] == null` (thread 2 has not stored yet); because `volatileWrite` is true the guard of line 78
    (`!volatileWrite && cur < insertPos && !presentCountUpdater.compareAndSet(this, cur, cur)`) is skipped and
    `add` returns at line 85.
  - Thread 2 owns slot 1: plain store `values[1]` (`T1:16`), `presentCount` 1 → 2 by CAS (line 87, `T1:23`),
    then reads `values[2]` (line 75, plain, `T1:31`) and gets `null`: `rf: T-1:0`, happens-before frontier
    `T-1:0, T0:25` — no event of thread 3. It returns; `presentCount` stays 2.
  - Pattern: **store buffering** on two plain array slots — thread 3 writes `values[2]` and then reads
    `values[1]`, thread 2 writes `values[1]` and then reads `values[2]`, both read `null`.
    Thread 3 performs only volatile *reads* after its store (line 74 twice and the failed CAS), which order
    nothing for other threads.
    The code relies on the opposite: "we piggyback off presentCountUpdater to get volatile write semantics for our
    update to values" (line 70), and a failed CAS is followed by `volatileWrite = true` (lines 80–82: "if we fail
    to CAS it means an older write has completed, and may have not fixed us up due to our write not being
    visible"; and line 88, whatever the CAS of line 87 returned).
    JDK 17 `VarHandle.compareAndSet`: "Atomically sets the value of a variable to the newValue with the memory
    semantics of setVolatile **if** the variable's current value ... == the expectedValue, as accessed with the
    memory semantics of getVolatile" — a failed CAS is a volatile read only.
  - Two adders are not enough (`AccumulatorConcurrentAddsTest` passes under `jmm`): the adder that gives up needs
    two uncounted predecessors.
  - Why SC is safe (argument, since the SC exploration of this scenario was not exhaustive): thread 3's store
    precedes its reads of `presentCount` (0, then 1), these precede thread 2's CAS 1 → 2, and that precedes thread
    2's read of `values[2]`; in an interleaving the read therefore sees the item and thread 2 counts it.
- Contract: `add`: "it will be visible once all concurrent adds (which are non-blocking) complete";
  `size`: "@return the size of guaranteed-to-be-visible portion of the list".
- Model check: only plain array accesses, volatile reads and `AtomicIntegerFieldUpdater.compareAndSet` are
  involved, all modelled; no fence. The modelling of a failed CAS as a read matches the JDK specification quoted
  above, so this is not a tool gap.
- Hardware: **not reproduced, and not expected on x86.** A failed `compareAndSet` is still a `lock cmpxchg`
  there, which drains the store buffer, and an adder that returns with `presentCount` below its slot has always
  executed one after its store.
  jcstress could not run the reproducer at all: it has 3 actors and the machine has 2 CPUs
  ("3 actors: No scheduling is possible, these tests would not run", and with `-c 3`:
  "Requested to use 3 CPUs, but system has only 2 CPUs", `out/logs/jcstress.CassandraAccumulatorLostAdd.c3-afnone.log`).
  On CPUs where a failed CAS is a load only (AArch64, POWER) the store can still be buffered; this is plausible
  but unverified.
- Possible effect in Cassandra (read from the code, not tested): `ReadCallback.onResponse`
  (`service/reads/ReadCallback.java:209`) signals the waiting coordinator only when
  `resolver.responses.size() >= blockFor`.
- Upstream: `Accumulator.java` is identical on trunk. PRs #1110 (CASSANDRA-16807) and #1173/#1181
  (CASSANDRA-16883) address the *documented* lag of `add` in the callers; a permanently lost add was not found
  (GitHub PR search only; the Apache JIRA was not searched).
- Confidence: high that the JMM and the JDK specification allow it; low to medium that it is observable on
  hardware. A jcstress run of `CassandraAccumulatorLostAdd` on an AArch64 machine with at least 3 cores would
  settle it.

### F2. `Accumulator.get(i)` / `snapshot()` can return `null` for an index below `size()` — BUG-JMM-WEAK
- Test: `tests/FindingAccumulatorNullElementTest.kt`, log: `out/logs/FindingAccumulatorNullElementTest.jmm.log`
  (`classic` PASS, `sc` PASS, `jmm` FAIL);
  litmus `AccumulatorNullElementLitmusTest`: SC exhausted, 320 executions, never `null`;
  JMM exhausted, 400 executions, `null` in 56 (`out/logs/AccumulatorNullElementLitmusTest.{sc,jmm}.log`);
  hardware: `jcstress/CassandraAccumulatorNullElement.java` (not run).
- Scenario and results (capacity 4; the reader's result is "`get(0)` returned `null`"):

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | add(1): void | add(2): void | getReturnsNull(0): true |

- Explanation (`Accumulator.java`, events from the log):
  thread 1 (slot 0) stores `values[0]` with a plain store (line 65, `T0:18`).
  Thread 2 (slot 1) reads `presentCount` = 0 (line 74), reads `values[0]` (line 75, plain) and sees thread 1's
  item through the race (`rf: T0:18`), so it counts slot 0 on thread 1's behalf:
  `compareAndSet(0, 1)` (line 87, `T1:29`, volatile).
  Thread 3, `get(0)`: `i >= presentCount` reads 1 (line 136, `rf: T1:29`), then `values[0]` (line 138, plain)
  reads `null` (`rf: T-1:0`; frontier `T-1:0, T0:15, T1:29` contains thread 1's `nextIndex` CAS but not its later
  store `T0:18`).
  The volatile write that published slot 0 was made by thread 2, which did not write the slot.
  Thread 1's own `compareAndSet(0, 1)` failed (`T0:24 ... read=1`), and its first volatile write after the store
  (`T0:37`, 1 → 2) is later than the value the reader saw; an owner that finds `presentCount` already beyond its
  slot even returns without any CAS (line 78 guards the "ensure our item has been made visible before aborting"
  CAS with `cur < insertPos`).
  So nothing orders the store before the reader's load: write-to-read causality (message passing through a third
  thread), legal under the JMM.
- Contract: `size`: "@return the size of guaranteed-to-be-visible portion of the list"; the comment in `get`
  (line 135): "we read presentCount to guarantee a volatile read of values". Items are non-null by construction
  (`add` uses `values[cur] == null` as "not written yet").
- Model check: plain array accesses, volatile reads and a field-updater CAS only; no fence, no unmodelled API.
- Hardware: needs a store that is visible to one thread (thread 2) while still invisible to another (thread 3),
  i.e. hardware that is not multi-copy-atomic, or a compiler reordering; x86 (TSO) cannot do that, so no
  reproduction was attempted beyond writing the jcstress test (which, with 3 actors, cannot run on this 2-CPU
  machine anyway).
- Upstream: as for F1 — not found.
- Confidence: high that the JMM allows it; low that it is observable on the hardware Cassandra runs on.

### F3. `ManyToOneConcurrentLinkedQueue.remove(Object)` racing with `offer` loses the offered element and every later one — BUG-SC
- Test: `tests/FindingManyToOneRemoveLosesOffersTest.kt` (package `org.apache.cassandra.net`), logs:
  `out/logs/org.apache.cassandra.net.FindingManyToOneRemoveLosesOffersTest.{classic,sc,jmm}.log` (all FAIL);
  found by random scenarios of `ManyToOneQueueRemoveTest` (all FAIL).
- Scenario and results:

  | Thread 1 (consumer) | Thread 2 (producer) |
  |---|---|
  | offer(1): true | |
  | remove(1): true | offer(2): true |
  | offer(3): true | |
  | poll(): null | |
  | poll(): null | |

  Every sequential order leaves `[2, 3]` in the queue.
- Explanation (`sources/org/apache/cassandra/net/ManyToOneConcurrentLinkedQueue.java`, interleaving from the
  `classic` log): the consumer's `remove(1)` finds the element in the **last** node (`Node#1`) and evaluates
  `next.next` → `null` (argument of line 138).
  The producer's `offer(2)` walks from `tail` to `Node#1`, `p.casNext(null, Node#3)` succeeds (line 207) and
  `casTail(Node#2, Node#3)` moves the tail (line 211).
  The consumer continues: `prev.lazySetNext(null)` (line 138) empties the list seen from `head`, and
  `next.lazySetNext(next)` (line 139) overwrites `Node#1.next`, which pointed to `Node#3`, with the self-link.
  Now `head.next == null` while `tail` is `Node#3`, unreachable from `head`; `offer(3)` appends to it (line 207)
  and both polls read `head.next` → `null` (line 103).
  The damage is permanent: the detached chain has no self-link, so `internalOffer` never falls back to `head`
  (line 222). All accesses are volatile/`lazySet`/CAS; the bug is a plain interleaving, the same under SC and JMM.
- Contract: class Javadoc — "A concurrent many-producers-to-single-consumer linked queue", "`poll()` and all
  related consumer methods are wait-free"; the comment at lines 138–139 states the invariant that is broken:
  "update prev reference to next before making removed node unreachable, to maintain the guarantee of tail being
  always reachable from head". Unsupported `Queue` methods throw `UnsupportedOperationException`; `remove(Object)`
  is implemented.
- Reachability: Cassandra's own code never calls `remove(Object)` on this queue
  (`OutboundMessageQueue` and `AbstractMessageHandler.WaitQueue` use offer, drain, relaxedPeekLastAndOffer,
  relaxedIsEmpty, peek and the no-argument `remove()`), but the queue is
  the task queue of the internode Netty event loops (`SocketFactory.java:111,136`), and Netty 4.1.130
  `SingleThreadEventExecutor.execute` calls `taskQueue.remove(task)` from the submitting thread when the loop is
  already shut down (`removeTask`, lines 361–362 and 842) — i.e. only on a shutdown path, and there even from a
  producer thread.
- Hardware: not a relaxed-memory pattern; `classic` (interleavings over real memory) reproduces it. No jcstress.
- Upstream: the algorithm is unchanged on trunk (class moved to `org.apache.cassandra.concurrent`, made public).
  The upstream unit test exercises `remove(Object)` single-threaded only. Not found among GitHub PRs
  (JIRA not searched).
- Confidence: high that the behaviour is real; its severity (latent, shutdown-only in Cassandra) is the
  maintainers' call.

## Tool gaps and limitations met
- The event-structure checker (`sc`, `jmm`) apparently does not use the real-time order between operations of
  different threads, `classic` does: the first version of the F2 test (reader returning "index out of bounds" as a value)
  passed `sc` and failed `classic` on `get(0): -1 [0,1,0]`, a history that is only wrong because `add(2)` had
  completed before `get(0)` started. `sc PASS` is therefore weaker than `classic PASS`.
- jcstress 0.16 cannot run tests with 3 actors on the 2-CPU machine (see F1); both Accumulator reproducers need 3.
- `explore` logs print `[WARN] Failed to get object field offset for field arg$1` for the lambdas of the litmus
  block; results were not affected.
- Machine contention: two script calls waited longer than the 600 s tool limit and were moved to the background
  by the harness (a compile and the `sc` run of `AccumulatorLostAddLitmusTest`); nothing was started in parallel
  with them.

## Notes
- WRONG-TEST (fixed): the first `FindingAccumulatorNullElementTest` mapped `IndexOutOfBoundsException` to `-1`;
  `classic` then failed on the documented relaxation of `add` ("not guaranteed to be visible on exiting the
  method, if another add was happening concurrently") — BY-DESIGN, not a finding. The operation now returns only
  "`get(0)` returned `null`".
- The first `AccumulatorConcurrentAddsTest` had four custom scenarios; its `jmm` run stopped at the third
  (F2) and never reached the fourth, so the scenarios were split into the class of that name (two adders) and the
  two `Finding…` classes. The logs of the four-scenario version (`sc` PASS, `jmm` FAIL) were overwritten.
- The first jcstress attempt (default options, "No scheduling is possible … FATAL: No matching tests.") was
  overwritten by the second (`-c 3 -af none`), whose log is kept.
- `OpOrderTest`, `WaitQueueTest`, `AsyncPromiseListenersTest`, `AwaitableLitmusTest` compile but were never run;
  their verdict is unknown. `jmm` of `AccumulatorLostAddLitmusTest` was not run either.
- "SC never loses an add" (F1) therefore rests on non-exhaustive runs: `sc` of the finding test (PASS, up to
  50 000 executions), `classic` (PASS) and the 153 397 executions of the litmus.
  For F2 the SC side is exhaustive (litmus, 320 executions).
- Upstream sources fetched for comparison are in `out/upstream/`.
