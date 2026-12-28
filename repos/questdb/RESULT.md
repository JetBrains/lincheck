# questdb/questdb — org.questdb:questdb:9.3.5 (binary), plus `ConcurrentQueue` of org.questdb:questdb:10.2.0 compiled from source

Scout pass. 10 `hunt-*` calls used (the cap): 2 fetch, 1 javac, 1 compile, 6 `hunt-run-class`.
All JVM runs on JDK 17 (the default); herd7 runs are not counted.

## Scope

**Why not the 10.2.0 jar.**
`questdb-10.2.0.jar` has class-file major version 69 (Java 25; `core/pom.xml` has `<javac.target>25</javac.target>`
since tag 9.4.0), and the machine has JDK 8, 17 and 21 only, so no class of it can be loaded.
The jar was moved to `lib-jdk25-unusable/`; its sources are kept in `sources-10.2.0/`.
Tested instead:

- `org.questdb:questdb:9.3.5` — the newest release compiled for Java 17 (class-file version 61, released 2026-04-13);
  its sources are in `sources/`.
- For `ConcurrentQueue` only: the unmodified 10.2.0 files `ConcurrentQueue.java` and `ConcurrentQueueSegment.java`
  (`java-src/`, identical to `sources-10.2.0/`), compiled with `hunt-javac` into `lib/local-src.jar`,
  which precedes the 9.3.5 jar on the classpath.
  9.3.5's own version cannot be driven across segments in a small scenario (its constructor ignores `size`
  and always starts with 32 slots) and still has the freeze-order defect fixed upstream by PR #7557.

**How far the results carry over to 10.2.0 and `master`.**
`Sequence`, `MPSequence`, `MCSequence`, `SPSequence`, `SCSequence`, `AbstractSSequence`, `RingQueue` and
`AtomicIntList` are textually identical in the 9.3.5 and 10.2.0 sources jars.
`AbstractSequence` and `AbstractMSequence` differ in two lines each: 9.3.5 writes
`Unsafe.getUnsafe().putOrderedLong(...)` where 10.2.0 writes the static wrapper `Unsafe.putOrderedLong(...)`
(same access modes, same line numbers).
`master` (027e010218, 2026-11-18) is identical to 10.2.0 for all tested classes (files in `upstream/master/`).

**Structures chosen (3).**

1. `io.questdb.mp` sequences over a `RingQueue` — QuestDB's Disruptor-style queue protocol, used for every
   `MessageBus` queue: `MPSequence`/`MCSequence` publish their `done()` with `putOrderedInt` (release) and share
   a plain field `cache`; `SPSequence`/`SCSequence` (volatile `done()`) served as the control.
2. `io.questdb.std.AtomicIntList` — single writer, many readers; elements written with `putOrderedInt`.
3. `io.questdb.mp.ConcurrentQueue` — port of .NET's `ConcurrentQueue`; segments are linked through the plain field
   `ConcurrentQueueSegment.nextSegment`.

Threading contracts used by the tests:
`AtomicIntList`: "Thread-safe grow-only integer list. Assumes multiple reader threads and a single writer thread."
(mutators bound to one non-parallel group);
`ConcurrentQueue`: "A thread-safe first in-first out (FIFO) unlimited concurrent queue";
`MPSequence`: "M - multi thread" "P - producer"; `MCSequence`: "M - multi thread" "C - consumer";
`SPSequence`: "Single Producer Sequence"; `SCSequence`: "single consumer sequence"
(SP/SC operations bound to one thread each; in the M tests publishers were additionally kept in one thread
because, by reading, two concurrent publishers make the queue non-linearizable by design:
a slot becomes visible only after all earlier claimed slots are `done`; that was not tested).

**Left out.**
`FanOut` (`and`/`remove` rely on `Unsafe.loadFence`/`storeFence`, which the checker does not model);
`SOCountDownLatch`, `SOUnboundedCountDownLatch`, `SimpleSpinLock`, `SimpleWaitingLock`, `SimpleReadWriteLock`
(volatile/atomic accesses only, timed parking);
`io.questdb.std.ConcurrentHashMap`/`ConcurrentIntHashMap`/`ConcurrentLongHashMap` (JDK 8 CHM ports, table
accesses are `getObjectVolatile`/`putObjectVolatile`/CAS: cannot differ between `sc` and `jmm`; budget);
`ConcurrentAssociativeCache` (`synchronized` per row);
the 10.x fiber runtime (`mp.continuation.FiberLocalRunQueue` with `setOpaque`/`putOrdered`, `WorkerWakeController`):
exists only in the Java 25 builds and cannot be compiled without `Fiber`;
`cairo.pool.*`, `TxnScoreboardV2` and the like (files, off-heap memory).

## Results

Custom scenarios only, except `AtomicIntListTest` (2 custom + 8 random scenarios, 2 threads × 2 operations,
1 before, 1 after, up to 1000 executions each).
"not run" = `hunt-run-class` stops after a `jmm` pass, and does not run `classic` when `sc` passes.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SeqMpMcFullEmptyTest | io.questdb.mp.MPSequence + MCSequence + RingQueue (2 slots), 1 publisher thread, 1 subscriber thread | offer = `next`/`done` on the publisher sequence, poll = `next`/`done` on the subscriber sequence; 1 custom scenario | not run | PASS | FAIL | candidate F1: BY-DESIGN (store-buffering queue family) |
| SeqSpScFullEmptyTest | io.questdb.mp.SPSequence + SCSequence + RingQueue (2 slots) | same scenario (control for F1) | not run | not run | PASS | NO-FINDING |
| SeqMcCacheRelayTest | io.questdb.mp.MPSequence + MCSequence + RingQueue (4 slots), 2 subscriber threads | offer, poll; 1 custom scenario, 2 threads | not run | PASS | FAIL | candidate F2: JMM-SPEC-ONLY by JAM21, but allowed by the Arm model for an LL/SC CAS |
| SeqMcCacheRelay3Test | same | offer, poll; 1 custom scenario, 3 threads | not run | PASS | FAIL | candidate F2 (same) |
| AtomicIntListTest | io.questdb.std.AtomicIntList | add, set, extendAndSet (single writer); get, size | not run | not run | PASS | NO-FINDING |
| ConcurrentQueueTest | io.questdb.mp.ConcurrentQueue (10.2.0 sources, first segment of 2 slots) | enqueue, tryDequeueValue; 3 custom scenarios | not run | not run | PASS | NO-FINDING |

Run times: SeqMpMcFullEmptyTest jmm 3.3 s, sc 3.8 s; SeqSpScFullEmptyTest jmm 3.2 s;
SeqMcCacheRelayTest jmm 2.4 s, sc 4.1 s; SeqMcCacheRelay3Test jmm 2.9 s, sc 5.7 s;
AtomicIntListTest jmm 3.3 s; ConcurrentQueueTest jmm 76.1 s.

## Findings

Both entries are **candidates**: found by the `jmm` checker, `sc` passes, explained from the source;
`classic` and jcstress were not run, nothing was reproduced on hardware.
The test classes above are already single custom scenarios, so no separate `Finding…Test` was written.
Line numbers are those of 9.3.5 (`sources/`); they are the same in 10.2.0 for the sequence classes.

### F1. `MPSequence.next()` reports "full" and `MCSequence.next()` reports "empty" for a queue that is neither — candidate, BY-DESIGN (store buffering)

- Test: `tests/SeqMpMcFullEmptyTest.kt` (+ `tests/QuestdbRings.kt`), log: `out/logs/SeqMpMcFullEmptyTest.jmm.log`;
  control: `tests/SeqSpScFullEmptyTest.kt`.
- Scenario and results (ring of 2 slots; `false` = publisher `next()` returned -1, `null` = subscriber `next()`
  returned -1):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | poll(): 0 | offer(1): true |
  | poll(): null | offer(2): false |

  `poll(): null` puts the second poll before `offer(1)`, so `offer(2)` runs on a queue holding one element of two,
  yet it is refused. No sequential order explains the four results.
- Explanation (events of the report; graph thread T0 is "Thread 1" and also runs the initial part, T1 is "Thread 2"):
  - subscriber, `done(0)`: `T0:115 Write Release int[]#11[0]` — `Unsafe.putOrderedInt(flags, …)`,
    `AbstractMSequence.java:61`;
  - subscriber, next `next()`: `T0:133 Read Volatile MPSequence.value read=0`
    (`rf: T0:20`, the CAS of the initial offer) —
    `this.value` in `AbstractMSequence.availableIndex`, `AbstractMSequence.java:50`, called from `MCSequence.java:75`;
    result -1 at `MCSequence.java:82`;
  - publisher, `offer(1)`: `T1:19 Write Volatile MPSequence.value write=1 compareAndSet(0, 1)` —
    `casValue`, `MPSequence.java:52` → `AbstractSequence.java:38`;
  - publisher, `offer(2)`: `T1:75 Read Volatile int[]#11[0] read=-1` (`rf: T-1:0`, the initial value) —
    `Unsafe.getIntVolatile(flags, …)` in `available0`, `AbstractMSequence.java:71`, called from `MPSequence.java:55`;
    result -1 at `MPSequence.java:63`.

  Store buffering: the subscriber's release write is followed by its volatile read of the publisher's `value`,
  the publisher's volatile CAS is followed by its volatile read of the subscriber's flag, and each read misses
  the other thread's write. A release write is not followed by a StoreLoad barrier.
  The mirrored case (publisher's `done` flag, subscriber's CAS) has the same shape by reading; it is not the
  execution the checker reported.
- Model cross-check (herd7, `herd/`): `SeqFullEmptySb.java.litmus` under JAM21 **Sometimes**;
  `SeqFullEmptySbVolatileTwin.java.litmus` (flag written with a volatile write) **Never**;
  Arm model `SeqFullEmptySb-casal.litmus` and `SeqFullEmptySb-llsc.litmus` **Sometimes**.
  `SeqSpScFullEmptyTest` — the same scenario on `SPSequence`/`SCSequence`, whose `done()` is the volatile write
  `value = cursor` (`SPSequence.java:56`, `SCSequence.java:96`) — passes under `jmm`.
- Contract: the only documentation is the Javadoc of `Sequence.next()` (`Sequence.java:31–35`):
  "Returns next position to publish to / fetch from … Returns -1 if full / empty or -2 if race is lost".
  **It does not promise that -1 is returned only when the queue is full or empty, nor a linearizable queue.**
  QuestDB's own callers treat -1 as "retry or do the work inline"
  (10.2.0: `PageFrameSequence.java:708–735` steals work, `TableWriter.java:13047–13058` retries;
  the only blocking `WaitStrategy` implementation, `TimeoutBlockingWaitStrategy`, awaits with a timeout).
  Hence BY-DESIGN; it would be BUG-JMM-SB only under an exact ("iff") reading of that sentence.
- Hardware: not run (scout mode, no jcstress). The pattern needs only a store buffer
  (`putOrderedInt` is a plain store on x86), so it should be reproducible on x86-64.
- Upstream: not found (issue and PR search for `MPSequence`, `MCSequence`, `putOrdered`, `lazySet`,
  `sequence memory barrier`).
- Confidence: high that the model allows it and that it is plain store buffering; low that it is a bug
  for QuestDB. A jcstress run would settle the hardware part.

### F2. A subscriber of `MCSequence` takes "available" from the plain field `cache` and reads a slot the publisher has not made visible to it — candidate, JMM-SPEC-ONLY by JAM21, allowed by the Arm model for an LL/SC CAS

- Tests: `tests/SeqMcCacheRelayTest.kt` (two classes, + `tests/QuestdbRings.kt`),
  logs: `out/logs/SeqMcCacheRelayTest.jmm.log` (2 threads), `out/logs/SeqMcCacheRelay3Test.jmm.log` (3 threads).
- Scenario and results (ring of 4 slots, never full; a slot holds -1 until something is published to it):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | poll(): 1 |
  | poll(): null | poll(): -1 |

  and with a pure publisher and two pure subscribers:

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | offer(1): true | | |
  | offer(2): true | poll(): 1 | poll(): null |
  | | poll(): -1 | |

  `poll(): -1` is a value nobody offered: the subscriber consumed cursor 1 and read its slot as it was before
  `offer(2)` wrote it.
- Explanation (2-thread report, graph thread T0 is "Thread 1" and T1 is "Thread 2";
  the 3-thread report is the same with "Thread 3" in the role of thread 1's `poll`):
  - publisher writes the slot: `T0:78 Write Plain IntSlot#11.v write=2` (test wrapper `QuestdbRings.kt:38`,
    the place where QuestDB code fills `queue.get(cursor)`), then `done(1)`:
    `T0:93 Write Release int[]#8[1]`, `AbstractMSequence.java:61`;
  - a subscriber that scans the publisher's flags itself
    (`T0:137 Read Volatile int[]#8[1] read=0`, `AbstractMSequence.java:71`) stores the bound for everybody:
    `T0:144 Write Release MCSequence.cache write=1` — `setCacheFenced`, `MCSequence.java:77` →
    `Unsafe.putOrderedLong`, `AbstractSequence.java:46`; it then loses the CAS on `value` twice and ends with -1;
  - the other subscriber: `T1:54 Read Plain MCSequence.cache read=1` (`rf: T0:144`) — `long cached = cache;`,
    `MCSequence.java:70`, a **plain** read of the field `protected long cache` (`AbstractSequence.java:67`);
    `T1:56 Read Volatile MCSequence.value read=0` (its own earlier CAS) — `MCSequence.java:71`;
    `next > cached` is false, so the scan of lines 74–84 is skipped;
    `T1:63 Write Volatile MCSequence.value write=1 compareAndSet(0, 1)` — `MCSequence.java:85`;
    `T1:73 Read Plain IntSlot#11.v read=-1` (`rf: T-1:0`, the initial state) — test wrapper `QuestdbRings.kt:52`.

  The second subscriber never performs a volatile or acquire read of anything the publisher (or the first
  subscriber) wrote after the slot: it learns that cursor 1 is published only through the plain read of `cache`.
  A plain read creates no happens-before edge, so by JLS §17.4.5 the slot write and the slot read are a data race
  and the read may return the old content. Its volatile read of `value` and its successful CAS do not help:
  they only synchronise with earlier writes of `value`, here its own.
  `MPSequence.next()` has the same shape on the publisher side (`MPSequence.java:46–52`) and still carries the
  comment "reading cache before value is essential because algo relies on barrier inserted by value read";
  that side was not explored.
- Model cross-check (herd7, `herd/`), which is why this is not called a bug here:
  - JAM21: `McCacheRelay2.java.litmus`, `McCacheRelay2TwoPolls.java.litmus` and the 3-thread
    `McCacheRelay.java.litmus` are **Never** — JAM21 treats the successful CAS (one atomic read-write event)
    between the two plain reads as ordering them. Without that CAS the pattern is **Sometimes**
    (`McCacheRelay2NoCas`, `McCacheRelayNoBarrier`, `McCacheRelayVolReadOnly`, `McCacheRelayVolWriteOnly`,
    and `McCacheRelay2VolReadVolWrite` with a separate volatile read and write instead of the CAS):
    the volatile read of `value` alone, on which the code comment relies, orders nothing before it.
    So Lincheck's verdict is the checker's known weakness with respect to JAM21, not a JAM21-allowed outcome.
  - Arm architecture model, HotSpot's instruction selection: `McCacheRelay2-llsc.litmus` and
    `McCacheRelay-llsc.litmus` (CAS as `LDAXR … STLXR`, no trailing barrier, i.e. cores without LSE or
    `-XX:-UseLSE`) are **Sometimes**; `McCacheRelay2-casal.litmus` and `McCacheRelay-casal.litmus` are **Never**.
  - Reading `cache` with an acquire (or volatile) read makes it **Never** in both models
    (`McCacheRelay2AcquireTwin.java.litmus`, `McCacheRelay2AcquireTwin-llsc.litmus`).
- Contract: no Javadoc states it, but all QuestDB code and QuestDB's own regression test rely on a subscriber
  seeing everything the publisher wrote to the slot before `done()`:
  `ConcurrentTest.testDoneMemBarrier` (`core/src/test/java/io/questdb/test/mp/ConcurrentTest.java:201–283`
  at tag 10.2.0, copy in `upstream/`) has one publisher fill four fields and call `pub.done(seq)`, four threads
  on one `MCSequence` read them, and ends with `Assert.assertEquals("Anomalies detected", 0, anomalies.get())`.
  `MCSequence` is the subscriber side of most `MessageBusImpl` queues (10.2.0: `MessageBusImpl.java:136–260`).
- Hardware: cannot happen on x86 (the two loads would have to take effect out of order); forbidden by the Arm
  model when the CAS is `CASAL` (HotSpot's default on cores with LSE); allowed by it for an LL/SC CAS.
  Not run on any Arm machine, no jcstress. The slot address is computed from the load of `value`, and `value`
  and `cache` are fields of the same class (`AbstractSequence.java:67–68`), most likely on one cache line,
  so a real core is unlikely to show it — that is an expectation, not a measurement.
- Upstream: the reordering was raised in issue #1881 "Reordering problem in MCSequence" (2022-02-13):
  "The load of the cache and the load of the value are not ordered by the fact that the value is volatile."
  The maintainer answered "In the provided context read order Is irrelevant", removed the comment from
  `MCSequence` (commit 8b3a65728c) and closed it with "feel free to reopen if problem with `MCSequence`
  specifically is reproducible". No scenario with a wrong result was given there; the code is unchanged in
  10.2.0 and on `master`.
- Confidence: high that JLS §17.4 and the checker allow the execution and that `sc` forbids it (explained from
  the source, two scenarios); it is JMM-SPEC-ONLY by the letter of GUIDE §6.7 (JAM21 says Never).
  Whether to list it as BUG-JMM-WEAK depends on how much weight the Arm LL/SC verdict gets;
  a stress run on an ARMv8.0 core without LSE would raise the confidence.

## Tool gaps and limitations met

- No checker gap was hit: none of the six classes produced an internal error, and no `sc` run failed.
  `io.questdb.std.Unsafe` (static wrappers around `sun.misc.Unsafe`: `compareAndSwapLong`, `putOrderedInt/Long`,
  `getIntVolatile`, array offsets), `AtomicLongFieldUpdater`, `synchronized`, `System.arraycopy` and
  `Arrays.fill` were all handled by the patched build.
- Environment: class files of Java 25 (10.2.0) cannot be loaded with the installed JDKs (8, 17, 21).
- `FanOut` was not tested because of `Unsafe.loadFence`/`storeFence` (known gap of the checker).
- A passing run prints nothing, so it is unknown whether `AtomicIntListTest` and `ConcurrentQueueTest`
  exhausted their scenarios or stopped at the caps (1000 and 5000 executions per scenario).

## Notes

- Commands, in order: `hunt-fetch … 10.2.0` (run with `HUNT_JAVA_HOME` = JDK 21, irrelevant for a fetch);
  `hunt-fetch … 9.3.5`; `hunt-javac`; `hunt-compile`; `hunt-run-class` for SeqMpMcFullEmptyTest (180 s),
  SeqMcCacheRelayTest (180), AtomicIntListTest (240), ConcurrentQueueTest (240), SeqSpScFullEmptyTest (180),
  SeqMcCacheRelay3Test (180). No run was repeated; no compile error occurred.
- `lib/` holds `questdb-9.3.5.jar`, `local-src.jar` (the two 10.2.0 classes) and `annotations-23.0.0.jar`
  (copied from `lincheck-libs/` because the 10.2.0 sources import `org.jetbrains.annotations.TestOnly`).
- Native code: `io.questdb.std.Unsafe`'s static initializer calls `Vect.memset`, which makes `Os` extract and load
  `libquestdb.so` and `libquestdbr.so` from the jar. This worked on this machine and happens while JUnit
  constructs the first test instance, before model checking starts. The tested classes use on-heap memory only.
- `ConcurrentQueueTest` covers the 10.2.0 code, not 9.3.5's. 9.3.5's `ensureFrozenForEnqueues` sets
  `frozenForEnqueues` before adding `freezeOffset` to the tail (`ConcurrentQueueSegment.java:251–252`);
  10.2.0 has the two lines in the opposite order (`:280–281`) since upstream PR #7557 "fix concurrent queue
  spuriously reporting empty under contention" (merged 2026-08-31, first released in 10.1.0). Not tested here.
- Dequeuers read `nextSegment` without the lock (`ConcurrentQueue.java:258`, `:312` in 10.2.0) while an enqueuer
  writes it under `crossSegmentLock` (`:290`). By reading, a stale `null` can only make a dequeue report
  "empty" when no happens-before edge orders it after the enqueue, and the read at `:330` is under the lock;
  the three scenarios across the segment boundary pass under `jmm`.
- Seen while reading, not tested:
  `FanOut.holder` is a `final` field replaced with `Unsafe.cas` (`FanOut.java:82`, `:154` in 10.2.0) and read
  plainly by the publisher in `availableIndex`;
  `AtomicIntList.add` leaves the tail of a grown array at 0 while the constructor and `extendAndSet` fill it
  with -1 (`AtomicIntList.java:57–59` vs `:49`, `:78`) — a sequential inconsistency, not a concurrency one.
- `upstream/` holds the files fetched from GitHub for comparison (tag 9.3.5, `master`, `ConcurrentTest.java`
  and `core/pom.xml` of 10.2.0); `herd/` holds 19 litmus files, all run with `hunt-herd`
  (output in `herd/RESULTS.txt`; the one not quoted above, `McCacheRelayCasOnly.java.litmus`, is Never).
