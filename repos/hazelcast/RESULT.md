# hazelcast/hazelcast — com.hazelcast:hazelcast:5.7.0

## Scope
JDK 17 (the jar's classes are version 61). Four structures, chosen from the relaxed-access grep over `sources/`:

- `com.hazelcast.internal.util.concurrent.MPSCQueue` — Hazelcast's own queue behind every partition operation
  thread and the response threads; "Multi producer single consumer queue" (`MPSCQueue.java:33`).
  The put-stack is an `AtomicReference` (CAS), the take-stack is consumer-local, `Node` fields are plain and
  published by the CAS. Tested twice: linearizability of `offer`/`poll`/`peek` (consumer-only operations in one
  non-parallel group), and the blocking `take()` with `idleStrategy == null` — the configuration of
  `OperationExecutorImpl` ("the normalQueue will be a blocking queue") — against `offer()`, where a lost wakeup
  would show up as a hang (`setConsumerThread` before the consumer starts, as its Javadoc asks, lines 78-84).
- `ManyToOneConcurrentArrayQueue` and `OneToOneConcurrentArrayQueue` (same package) — copies of the Agrona queues
  ("Adapted from the Agrona project", lines 25-26 of both files) on `AtomicReferenceArray.lazySet` and
  `AtomicLongFieldUpdater.lazySet` (release stores) with volatile loads: the code where relaxed memory differs
  from SC. Used by Jet (`ConcurrentConveyor` over one-to-one queues, `AsyncTransformUsingServiceUnorderedP`'s
  result queue). Tested with the custom scenarios that found the first run's Agrona candidates, to say whether
  they are present in the copy. Contracts: many producers / single consumer, single producer / single consumer
  (class Javadoc), bound to non-parallel groups.
- `com.hazelcast.internal.util.ConcurrentReferenceHashMap` — the Java 5 segmented `ConcurrentHashMap` design:
  writers lock the segment, store a new `HashEntry` into the bin with a **plain array store** and then write the
  volatile `count`; `get` reads the bin without the lock and falls back to `readValueUnderLock` when it sees a null
  value (publication through a plain array slot, `GUIDE.md` §3a.2). Contract: "Retrievals reflect the results of
  the most recently *completed* update operations holding upon their onset" (`ConcurrentReferenceHashMap.java:107-108`).
  Strong keys and values (the default weak keys would depend on GC), one segment of capacity 1, so the second
  insertion rehashes.

Left out: `SwCounter` (opaque accesses, documented as "coherence and not consistency"), `MwCounter` (field-updater
increments), statistics classes and Jet's `ProcessorTasklet.updateQueueSizes` flag (metrics, documented as stale),
`ReadOptimizedLruCache` and `ConcurrencyDetection` (`System.nanoTime`, approximate by design),
`ConcurrentConveyor` (a wrapper over the one-to-one queues plus volatile flags), `AbstractInvocationFuture`
(CAS-only state machine on top of the JDK `CompletableFuture`, needs a logger, static default executors and
`UNRESOLVED` singletons — checker risks of addendum B1.4/B3; over the budget of four structures), the TPC engine
(needs a NIO `Selector`; its wakeup flag and queue indices are all volatile/CAS), off-heap memory accessors.

The shaded JCTools (`com.hazelcast.shaded.org.jctools.queues`) was compared with the JCTools 4.0.7 sources of the
first run instead of being re-tested: `MpscArrayQueue.java`, `MpmcArrayQueue.java` and `MessagePassingQueue.java` are
identical apart from the package, so the first run's F01 (`MpscArrayQueue.offer` reports full, BUG-JMM-SB) and its
withdrawn `MpmcArrayQueue.peek` candidate are present in the shaded copy. Hazelcast's own code uses only the shaded
`MpmcArrayQueue` (`offer`/`add`/`poll`/`isEmpty`, in `internal/tpcengine`) and never `peek` or `MpscArrayQueue`.

Comparison with the first run's Agrona results (`data/findings.json`, `data/rejected-candidates.json`):
F13 (Agrona `ManyToManyConcurrentArrayQueue.peek`) is absent — Hazelcast has no many-to-many copy, and in its copies
`peek()` belongs to the single consumer. The three rejected Agrona candidates are present unchanged:
`OneToOne` offer-full store buffering (F2 below), `ManyToOne` offer-full store buffering (F1) and the `ManyToOne`
in-progress-offer `null` (F3). The offer/poll code of both copies is Agrona 2.7.1's (compared with the 2.7.1 files
on GitHub), on `AtomicReferenceArray`/field updaters instead of `UnsafeApi`, with the same access modes except one:
Hazelcast's many-to-one `poll` clears the slot with `lazySet` where Agrona uses a plain store (stronger in Hazelcast;
the race of F1 does not involve that store). Agrona's Javadoc note on the in-progress offer was not copied.

## Results
Random scenarios: 2 threads x 2 operations, 1 before, 1 after; finding tests: one custom scenario, up to
10 000 executions. Every row is one `hunt-run-class` call (jmm first, sc only if jmm did not pass, classic only if
sc did not pass) unless said otherwise.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| MPSCQueueTest | com.hazelcast.internal.util.concurrent.MPSCQueue | offer (any), poll, peek (consumer); 8 random x 1000 + 1 custom (3 threads) | not run | not run | PASS (50 s) | NO-FINDING |
| MPSCQueueTakeLitmusTest, v1 (`out/logs/`) | MPSCQueue, idleStrategy null | litmus: take ‖ offer; take, take ‖ offer ‖ offer | n/a (litmus) | TIMEOUT 120 s (take ‖ offer exhausted: 4 executions, outcome {1}) | TIMEOUT 120 s (take ‖ offer exhausted: 102 executions, {1}) | — |
| MPSCQueueTakeLitmusTest, v2 (`out/logs/v2/`) | MPSCQueue, idleStrategy null | litmus: take ‖ offer; take, take ‖ offer, offer (≤ 2000); take ‖ offer ‖ offer, then poll (≤ 1000) | n/a (litmus) | PASS (64 s; all three exhausted: 4, 1035, 132 executions; {1}, {12}, {12, 21}) | TIMEOUT 240 s (take ‖ offer exhausted, {1}; take, take ‖ offer, offer: 2000 executions, not exhausted, {12}; third program not reached) | NO-FINDING |
| FindingManyToOneOfferFullTest | com.hazelcast.internal.util.concurrent.ManyToOneConcurrentArrayQueue | custom scenario | not run | PASS | FAIL | BY-DESIGN (F1) |
| FindingManyToOneInProgressOfferTest | com.hazelcast.internal.util.concurrent.ManyToOneConcurrentArrayQueue | custom scenario | FAIL | FAIL | FAIL | BY-DESIGN (F3) |
| FindingOneToOneOfferFullTest | com.hazelcast.internal.util.concurrent.OneToOneConcurrentArrayQueue | custom scenario | not run | PASS | FAIL | BY-DESIGN (F2) |
| ConcurrentReferenceHashMapTest | com.hazelcast.internal.util.ConcurrentReferenceHashMap | put, putIfAbsent, get, remove (keys 1..3); 1 custom + 8 random x 1000 | PASS (85 s, 9 scenarios) | TIMEOUT 150 s (scenarios 1-2 passed) | TIMEOUT 150 s (custom scenario passed, stopped in scenario 2) | — |
| ConcurrentReferenceHashMapSmallTest | com.hazelcast.internal.util.ConcurrentReferenceHashMap | same operations; 4 random x 250 | not run | not run | PASS (95 s) | NO-FINDING |
| jcstress `Hazelcast.*OfferFull` | ManyToOne / OneToOne queues | `jcstress/HazelcastManyToOneOfferFull.java`, `jcstress/HazelcastOneToOneOfferFull.java` | — | — | — | reproduced on x86-64 (F1, F2) |

## Findings
None of the three candidates is reported as a bug: all three are behaviours of the Agrona algorithm that the
first run classified BY-DESIGN, and Hazelcast documents nothing stronger. They are listed so the lead can judge the
copy separately, with the evidence complete.

### F1. `ManyToOneConcurrentArrayQueue`: `offer` reports "full" and `poll` reports "empty" in the same execution — BY-DESIGN
- Test: `tests/FindingManyToOneOfferFullTest.kt`, logs: `out/logs/FindingManyToOneOfferFullTest.jmm.log` (FAIL),
  `.sc.log` (PASS); hardware: `jcstress/HazelcastManyToOneOfferFull.java`, `out/logs/jcstress.Hazelcast.*OfferFull.log`.
- Scenario and results (capacity 2), from the `jmm` report:

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | poll(): 0 | offer(1): true |
  | poll(): null | offer(2): false |

  If the second `poll` found the queue empty, both offers came after both polls, so `offer(2)` found one element
  in a queue of two. No sequential order explains the four results.
- Explanation (`sources/com/hazelcast/internal/util/concurrent/ManyToOneConcurrentArrayQueue.java`), events of
  the execution graph: the consumer's first `poll` clears slot 0 and writes `head = 1` with `HEAD.lazySet`
  (line 68, `Write Release … head write=1`, T0:39); its second `poll` reads `head` back (line 62, volatile, rf T0:39)
  and slot 1 with `buffer.get` (line 65, `Read Volatile …[1] read=null`, rf Init). The producer's `offer(1)` CASes
  `tail` 1→2 (line 55) and stores the element with `buffer.lazySet` (line 56, `Write Release …[1]`, T1:20); its
  `offer(2)` reads `sharedHeadCache` (line 42) = 0 and `tail` (line 46) = 2, reaches the limit, reads `head`
  (line 48, `Read Volatile head read=0`, rf Init) and returns `false` (line 51). Each thread performs a release
  store and then a volatile load of the location the other thread stores: store buffering. `lazySet` has no
  StoreLoad barrier, so x86 lets both loads pass the buffered stores.
- Contract: none violated that the first run accepted. The class Javadoc (lines 25-26) says "Many producers to single
  consumer concurrent queue backed by an array. Adapted from the Agrona project."; the queue implements
  `java.util.Queue` through `QueuedPipe`, whose `offer` returns "true if the element was added to this queue, else
  false" — not "false iff full". `AbstractConcurrentArrayQueue.add` turns that `false` into
  `IllegalStateException("Queue is full")` (`AbstractConcurrentArrayQueue.java:113-116`). The identical Agrona
  outcome was rejected as BY-DESIGN in the first run (addendum B4).
- Hardware: jcstress on this x86-64 machine (`-m quick`, all configurations): `true, true` in 168,155 of
  116,039,528 samples (0.14%). herd7: `herd/HzManyToOneOfferFull.java.litmus` (every access of the two
  operations, CAS as `compareAndExchange`) JAM21 **Sometimes**; `herd/HzManyToOneOfferFull.litmus` (C2's AArch64
  code: `DMB ISH; STR` for `lazySet`, `LDAR`, `CASAL`) Arm **Sometimes**; `herd/HzManyToOneOfferFull.x86-litmus`
  x86-TSO **Sometimes**.
- Impact in Hazelcast (reasoning, not tested): the only caller that turns `offer() == false` into an exception is
  Jet's `AsyncTransformUsingServiceUnorderedP`, which `add`s each async result from the future's callback into a
  queue of capacity ≥ `maxConcurrentOps` (lines 181, 216). There the stale `head` cannot make `add` fail as long as
  each completion happens-after the start of its operation: every tail value a callback reads carries
  happens-before from the poll that made room for the operation that wrote it.
- Upstream: not found (issue and PR search for the class name finds only copyright PRs #14337 and #23358); the file
  is identical on `master`.
- Confidence: high that it happens; the classification follows the first run.

### F2. `OneToOneConcurrentArrayQueue`: `offer` reports "full" and `poll` reports "empty" in the same execution — BY-DESIGN
- Test: `tests/FindingOneToOneOfferFullTest.kt`, logs: `out/logs/FindingOneToOneOfferFullTest.jmm.log` (FAIL),
  `.sc.log` (PASS); hardware: `jcstress/HazelcastOneToOneOfferFull.java`.
- Scenario and results: the same table as F1 (`offer(0)`; `poll(): 0`, `poll(): null` ‖ `offer(1): true`,
  `offer(2): false`).
- Explanation (`OneToOneConcurrentArrayQueue.java`): the consumer writes `head = 1` with `HEAD.lazySet` (line 67,
  release, T0:37), reads it back (line 62) and reads slot 1 with a volatile `buffer.get` (line 64): `null` from Init.
  The producer stores slot 1 and `tail = 2` with `lazySet` (lines 54-55, release), its next `offer` reads `tail`
  back (line 41), finds the plain producer-local `headCache` (line 43) exhausted, reads `head` (line 46, volatile):
  0 from Init, and returns `false` (line 49). Store buffering, as in F1, without the CAS.
- Contract: class Javadoc lines 25-26, "Single producer to single consumer concurrent queue backed by an array.
  Adapted from the Agrona project."; otherwise as F1. First run: identical Agrona outcome rejected as BY-DESIGN.
- Hardware: jcstress `true, true` in 446,902 of 118,021,781 samples (0.38%). herd7: the full shape
  `herd/HzOneToOneOfferFull.java.litmus` is JAM21 **Never** — both threads read their own release store back with a
  volatile load before loading the other location, the shape of `repos/_model/herd/SbRfiReleaseVolatile` that JAM21
  forbids although hardware allows it; without the read-backs (`herd/HzOfferFullNoReadBack.java.litmus`) JAM21 says
  **Sometimes**. `herd/HzOneToOneOfferFull.litmus` Arm **Sometimes**, `herd/HzOneToOneOfferFull.x86-litmus`
  x86-TSO **Sometimes**: models disagree, the hardware models and jcstress say it is real.
- Upstream: not found (only copyright PRs #14337, #23358 and #20656 mention the class); identical on `master`.
- Confidence: high that it happens; the classification follows the first run.

### F3. `ManyToOneConcurrentArrayQueue`: `poll` returns `null` right after the polling thread's own `offer` — BY-DESIGN
- Test: `tests/FindingManyToOneInProgressOfferTest.kt`, logs: `out/logs/FindingManyToOneInProgressOfferTest.classic.log`,
  `.sc.log`, `.jmm.log` (all FAIL).
- Scenario and results (from the `classic` report):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | offer(2): true |
  | | poll(): null |

- Explanation: `offer(1)` claims slot 0 with the `tail` CAS (line 55) and is preempted before its
  `buffer.lazySet` (line 56). Thread 2 claims and fills slot 1 and then polls (it is a producer and the single
  consumer, which the contract allows): `poll` reads slot `head = 0` (line 65), finds it empty and returns `null`
  although thread 2's own element is in the queue. Plain interleaving; no relaxed memory involved.
- Contract: Agrona documents this exact behaviour — "This queue breaks the contract for peek and poll in that it can
  return null when the queue has no item available but size could be greater than zero if an offer is in progress"
  (agrona 2.7.1 `ManyToOneConcurrentArrayQueue.java:27-28`, fetched from GitHub). Hazelcast's copy dropped that
  sentence and says nothing either way; `java.util.Queue.poll` says "the head of this queue, or null if this queue
  is empty". Jet's caller tolerates it: `tryFlushQueue` treats `null` as "nothing ready" and keeps the operation
  counted (`AsyncTransformUsingServiceUnorderedP.java:390-393`).
- Hardware: not needed (interleaving).
- Upstream: not found.
- Confidence: high that it happens; BY-DESIGN of the algorithm, with a documentation gap in the copy.

## Tool gaps and limitations met
- No new tool gap. Two exploration limits (addendum B3, "lock-heavy code is slow"):
  `ConcurrentReferenceHashMap` (every `put`/`remove` takes the segment's `ReentrantLock`) timed out under `sc` and
  `jmm` at 150 s with 1000 invocations per scenario; with 250 invocations `jmm` passed four random scenarios.
  The `MPSCQueue` blocking `take()` programs with `park`/`unpark` explored only 4-7 executions per second under
  `jmm`: the two-thread program was exhaustive (102 executions), the three-thread ones were not finished
  (`sc` explored all of them exhaustively).
- The `explore` runs print `[WARN] Failed to get object field offset for field arg$1` for captured lambda fields;
  the outcomes were the expected ones in every completed execution.

## Notes
- Calls: 1 fetch, 2 compiles, 8 `hunt-run-class`, 1 `hunt-jcstress` (12 of 18). `classic` of the two
  store-buffering finding tests was not run (`sc` passed; the violation needs only program order).
- `MPSCQueueTakeLitmusTest` was changed after its first run (the header comment says how); the logs of the first
  version are in `out/logs/`, those of the second in `out/logs/v2/` (`HUNT_LOG_DIR`). Its `classic` log only says
  "No tests found matching Method classic": a litmus test has no `classic` method.
- `ConcurrentReferenceHashMapSmallTest` is the same test as `ConcurrentReferenceHashMapTest` with a smaller budget;
  both logs are kept.
- The jcstress log file name contains the regexp literally: `out/logs/jcstress.Hazelcast.*OfferFull.log`.
