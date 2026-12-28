# aeron-io/agrona — org.agrona:agrona:2.7.1

## Scope
Chosen (everything in `org.agrona.concurrent` that is thread-safe by contract and lives on the Java heap):

- the three array queues `OneToOneConcurrentArrayQueue`, `ManyToOneConcurrentArrayQueue`,
  `ManyToManyConcurrentArrayQueue` and the linked `ManyToOneConcurrentLinkedQueue` — they publish indices,
  sequences and elements with release stores (`UnsafeApi.putLongRelease`, `putReferenceRelease`) and plain
  stores (`putReference`) next to volatile loads: the code where relaxed memory can differ from SC;
- `SnowflakeIdGenerator` (CAS only) driven by a `CachedEpochClock` (volatile read, `lazySet` write);
- `DynamicCompositeAgent` ("This class is threadsafe for add and remove": CAS + `setRelease`);
- `status.AtomicCounter` over `UnsafeBuffer(byte[])`, only as a probe for the `byte[]` tool gap.

Threading contracts, from the class Javadoc: "One producer to one consumer concurrent queue", "Many producer to
one consumer concurrent queue", "Many producer to many consumer concurrent queue", "Concurrent linked Queue that
can be used from many producers and a single consumer". The many-producer classes add: "This queue breaks the
contract for peek and poll in that it can return null when the queue has no item available but size could be
greater than zero if an offer is in progress. [...] a more relaxed approach is taken in that an in-progress offer
is not waited on to complete." (the many-to-many class: "The poll method has similar properties for the
multi-consumer implementation."). To test only what is promised, the random scenarios bind `offer` to one thread
and `poll`/`peek` to one thread for *all four* queues (an in-progress operation of the only producer is then
indistinguishable from one that has not started), and the many-producer / many-consumer paths are covered by
custom scenarios in which the other role is quiescent. `ManyToOneDocumentedRelaxationTest` shows the documented
relaxation itself (BY-DESIGN).

Left out: `size()`, `isEmpty()`, `drain*`, `contains`, `addedCount`/`removedCount` (estimates or budget);
`ringbuffer.*`, `broadcast.*`, `CountersManager`, `errors.DistinctErrorLog`, `UnsafeBufferPosition`,
`UnsafeBufferStatusIndicator`, `MarkFile` (all on `AtomicBuffer`, i.e. `byte[]`/off-heap memory read as wider
types — not modelled, confirmed by `AtomicCounterTest`); `org.agrona.collections.*` (not thread-safe);
`CachedNanoClock` (twin of `CachedEpochClock`); `OffsetEpochNanoClock` (wall clock); `AgentRunner`,
`ShutdownSignalBarrier`, `HighResolutionTimer` (real threads, signals); `AtomicLongPosition` ("useful for tests",
single writer, access mode named by every method).

JDK 17. Every Lincheck run except `ToolGapUnsafeUnparkTest` used
`HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote"`:
the first flag is required by Agrona 2.x itself, the other two work around a tool gap (see below).
jcstress ran the unmodified 2.7.1 jar with `--add-opens` only.

## Results
Random part: 30 scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 3000 executions each;
finding tests: one custom scenario, up to 10 000 executions.
"not run" means exactly that (`hunt-run-class` changed its order during the session, and the lead agent asked to
stop new runs before the last class was finished).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| OneToOneConcurrentArrayQueueTest | org.agrona.concurrent.OneToOneConcurrentArrayQueue | offer (producer), poll, peek (consumer) | not run | PASS | FAIL | BUG-JMM-SB (F1) |
| ManyToOneConcurrentArrayQueueTest | org.agrona.concurrent.ManyToOneConcurrentArrayQueue | offer (producer), poll, peek (consumer); custom: 2 producers, polls after | not run | PASS | FAIL | BY-DESIGN (F2) |
| ManyToManyConcurrentArrayQueueTest | org.agrona.concurrent.ManyToManyConcurrentArrayQueue | offer (producer), poll, peek (consumer); custom: 2 producers / 2 consumers, other role quiescent | not run | PASS | FAIL | BY-DESIGN (F2) |
| ManyToOneConcurrentLinkedQueueTest | org.agrona.concurrent.ManyToOneConcurrentLinkedQueue | offer (producer), poll, peek (consumer); custom: 2 producers, polls after | not run | PASS | PASS | NO-FINDING |
| SnowflakeIdGeneratorTest | org.agrona.concurrent.SnowflakeIdGenerator + CachedEpochClock | nextId, time, advance (one thread) | not run | not run | PASS | NO-FINDING |
| DynamicCompositeAgentTest | org.agrona.concurrent.DynamicCompositeAgent | tryAdd, tryRemove, hasAddAgentCompleted, hasRemoveAgentCompleted, doWork (one thread) | not run | not run | FAIL | candidate WRONG-TEST, not verified (see Notes) |
| AtomicCounterTest | org.agrona.concurrent.status.AtomicCounter over UnsafeBuffer(byte[]) | increment, getAndAdd, getAndSet, compareAndSet, set, get | PASS | FAIL | FAIL | TOOL-GAP (known, GUIDE §5) |
| ManyToOneDocumentedRelaxationTest | org.agrona.concurrent.ManyToOneConcurrentArrayQueue | custom scenario, 2 producers + poll | FAIL | FAIL | not run | BY-DESIGN (documented) |
| ManyToManyPeekLitmusTest | org.agrona.concurrent.ManyToManyConcurrentArrayQueue | litmus: outcome set of peek() ‖ poll(); offer(3) | n/a | PASS | FAIL | BUG-JMM-WEAK (F3) |
| FindingOneToOneOfferFullTest | org.agrona.concurrent.OneToOneConcurrentArrayQueue | custom scenario | PASS | PASS | FAIL | BUG-JMM-SB (F1) |
| FindingManyToOneOfferFullTest | org.agrona.concurrent.ManyToOneConcurrentArrayQueue | custom scenario | PASS | PASS | FAIL | BY-DESIGN (F2) |
| FindingManyToManyOfferFullTest | org.agrona.concurrent.ManyToManyConcurrentArrayQueue | custom scenario | PASS | PASS | FAIL | BY-DESIGN (F2) |
| FindingManyToManyPeekNullTest | org.agrona.concurrent.ManyToManyConcurrentArrayQueue | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F3) |
| FindingManyToManyPeekNotHeadTest | org.agrona.concurrent.ManyToManyConcurrentArrayQueue | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F3) |
| FindingDynamicCompositeAgentLostRemoveTest | org.agrona.concurrent.DynamicCompositeAgent | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F4), low severity |
| ToolGapUnsafeUnparkTest | (reproducer, no Agrona class) | litmus | n/a | FAIL | not run | TOOL-GAP |

## Findings

### F1. `OneToOneConcurrentArrayQueue`: `offer` sees "full" and `poll` sees "empty" in the same execution — BUG-JMM-SB
- Test: `tests/FindingOneToOneOfferFullTest.kt`, log: `out/logs/FindingOneToOneOfferFullTest.jmm.log`
  (`classic` and `sc` pass); found first by `OneToOneConcurrentArrayQueueTest`; hardware:
  `jcstress/AgronaOneToOneOfferFull.java`, log `out/logs/jcstress.OfferFull.log`; `herd/OfferFullSb.java.litmus`.
- Scenario and results (capacity 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | poll(): 0 | offer(1): true |
  | poll(): null | offer(2): false |

  `poll(): null` says the queue was empty after the first poll, so `offer(1)` came later, so at `offer(2)` the
  queue held one element of two — yet it returned `false`. No sequential order explains the four results.
- Explanation (`sources/org/agrona/concurrent/OneToOneConcurrentArrayQueue.java`). Consumer: the first `poll`
  ends with two **release** stores, `UnsafeApi.putReferenceRelease(buffer, elementOffset, null)` (line 91) and
  `UnsafeApi.putLongRelease(this, HEAD_OFFSET, currentHead + 1)` (line 92); the second `poll` then does a
  **volatile** load of slot 1, `UnsafeApi.getReferenceVolatile(buffer, elementOffset)` (line 88), and gets `null`
  (graph: `T0:71 ... Object[]#3[1] read=null`, `rf: T-1:0`). Producer: `offer(1)` ends with the **release**
  stores of the element (line 71) and of `tail` (line 72); `offer(2)` finds the cached limit reached and does a
  **volatile** load `currentHead = head` (line 59), gets 0 (`T1:36 ... head read=0`, `rf: T-1:0`) and returns
  `false` (line 63). Store buffering: each thread stores (release: no StoreLoad barrier) and then loads what the
  other thread stored; both loads miss. Release stores are not part of the total order of volatile accesses, so
  the model allows it; JAM21 agrees (`hunt-herd herd/OfferFullSb.java.litmus`: `Sometimes`).
- Contract: the class Javadoc ("One producer to one consumer concurrent queue that is array backed. The
  algorithm is a variation of Fast Flow adapted to work with the Java Memory Model on arrays") announces no
  relaxation; `offer`/`poll` are `{@inheritDoc}` from `java.util.Queue`: `offer` "Inserts the specified element
  into this queue if it is possible to do so immediately without violating capacity restrictions", `poll`
  "Retrieves and removes the head of this queue, or returns null if this queue is empty". Unlike the
  many-producer classes, this one carries no "breaks the contract" note, and it is linearizable under SC.
- Hardware: reproduced on this x86-64 machine with jcstress on the unmodified 2.7.1 jar: `true, true`
  (second poll saw empty and second offer saw full) in 27,349,905 of 230,496,788 samples (11.87%).
- Upstream: not found for this class (#287 was a wrong test, closed by its author). #216 (2020) reports plain
  interleaving non-linearizability of the three *other* queues; the maintainer's answer there — "The
  interaction between offer and poll is concurrently safe but not sequentially consistent" — shows the project's
  philosophy and makes it likely that this outcome would be called intended as well. `master` is identical to
  2.7.1 for this file.
- Confidence: high that the behaviour is real, relaxed-memory-only and outside the documented contract of this
  class; low-to-medium that upstream treats it as a defect rather than a missing Javadoc note. Practical
  impact (reasoned, not tested): a producer that parks on "full" and a consumer that parks on "empty", each
  relying on the other's next operation to wake it, can both park.

### F2. The same store-buffering outcome in `ManyToOneConcurrentArrayQueue` and `ManyToManyConcurrentArrayQueue` — BY-DESIGN
- Tests: `tests/FindingManyToOneOfferFullTest.kt`, `tests/FindingManyToManyOfferFullTest.kt`, logs
  `out/logs/FindingManyToOneOfferFullTest.jmm.log`, `out/logs/FindingManyToManyOfferFullTest.jmm.log`
  (`classic` and `sc` pass for both); hardware: `jcstress/AgronaManyToOneOfferFull.java`,
  `jcstress/AgronaManyToManyOfferFull.java`; `herd/OfferFullSbAfterCas.java.litmus` (`Sometimes`).
- Scenario and results: the table of F1, one producer thread and one consumer thread, capacity 2.
- Explanation. `ManyToOneConcurrentArrayQueue.java`: consumer — plain store of `null` (line 103), **release**
  store of `head` (line 104), then **volatile** load of slot 1 (line 99) = `null`; producer — CAS of `tail`
  (line 82), **release** store of the element (line 84), then **volatile** loads of `sharedHeadCache` (line 64),
  `tail` (line 69) and `head` (line 72) = 0, `return false` (line 76).
  `ManyToManyConcurrentArrayQueue.java`: consumer — **release** store `sequences[0] = 2` (line 144), then
  **volatile** load of `sequences[1]` (line 131) = 1, `return null` (line 136); producer — **release** store
  `sequences[1] = 2` (line 107), then **volatile** load of `sequences[0]` (line 97) = 1, `return false`
  (line 101). Same pattern as F1: the last store of each operation is a release store.
- Contract: both classes say "This queue breaks the contract for peek and poll in that it can return null when
  the queue has no item available but size could be greater than zero if an offer is in progress. [...] a more
  relaxed approach is taken", and upstream #216 answers for exactly these classes: "The interaction between
  offer and poll is concurrently safe but not sequentially consistent." Hence BY-DESIGN. For the record: the
  *letter* of the Javadoc sentence does not cover this outcome (no operation is in progress when `poll` returns
  `null`, `offer` returning `false` is not mentioned for the many-to-one queue), and under SC the outcome is
  impossible even with the documented relaxation.
- Hardware: reproduced with jcstress on the unmodified jar: many-to-one 22,419,758 of 202,402,741 samples
  (11.08%), many-to-many 68,189 of 151,352,768 samples (0.05%).
- Upstream: known in general terms and accepted (#216, #269, #88); files identical on `master`.
- Confidence: high that it is real; classification follows the documentation, a stricter reader may call it
  BUG-JMM-SB like F1.

### F3. `ManyToManyConcurrentArrayQueue.peek` returns `null` for a non-empty queue, or an element that is not the head — BUG-JMM-WEAK
- Tests: `tests/FindingManyToManyPeekNotHeadTest.kt`, `tests/FindingManyToManyPeekNullTest.kt`, logs
  `out/logs/FindingManyToManyPeekNotHeadTest.jmm.log`, `out/logs/FindingManyToManyPeekNullTest.jmm.log`
  (`classic` and `sc` pass for both); complete outcome sets: `tests/ManyToManyPeekLitmusTest.kt`
  (`sc`: `values={2=6, 1=1}`, exhausted; `jmm`: `values={2=6, 3=1, null=1, 1=1}`, exhausted);
  `herd/PeekNull*.litmus`, `herd/PeekNotHead*.litmus`.
- Scenarios and results (capacity 2; `peekIsThree()` is `peek() == 3`):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | poll(): 1 | peekIsThree(): true |
  | offer(3): true | |

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | poll(): 1 | peek(): null |

  The queue is `[1, 2]`, then `[2]`, then `[2, 3]`: it is never empty, and 3 is never its head.
- Explanation (`sources/org/agrona/concurrent/ManyToManyConcurrentArrayQueue.java`). `peek` does a volatile load
  of `head` (line 166), a volatile load of the slot's sequence (line 168), a **plain** load of the element,
  `UnsafeApi.getReference(buffer, elementOffset)` (line 179), and validates with a volatile re-load,
  `if (currentHead == head)` (line 181). `poll` CASes `head` (line 139, volatile) and only then clears the slot
  with a **plain** store (line 143); `offer` CASes `tail` (line 104) and stores the element with a **plain**
  store (line 106). A plain load that takes its value from a racing plain store gets no happens-before edge to
  the writer, so the re-load of `head` may still return the value from before the CAS and the validation
  passes. Graph of the first scenario: `T1:12 head read=0`, `T1:18 long[]#3[0] read=1` (`rf: T0:36`, the initial
  `offer(1)`), `T1:26 Read Plain Object[]#4[0] read=Integer#8(3)` (`rf: T0:144`, the plain store of `offer(3)`),
  `T1:28 head read=0` (`rf: T-1:0`) although the CAS `T0:98 head write=1` precedes `T0:144` in the same thread.
  In the second scenario the plain load reads the `null` of line 143 (`rf: T0:109`).
  This is the message-passing shape (store–store / load–load reordering), not store buffering.
- Contract: `Queue.peek`: "Retrieves, but does not remove, the head of this queue, or returns null if this
  queue is empty." The class note relaxes only `null`, and only "if an offer is in progress"; nothing allows a
  non-head element. The `null` outcome alone is the weaker symptom: upstream tells users to always handle a
  `null` from `peek` (#216, comment of 2022-05-08).
- Hardware: needs the reader's plain load to be satisfied after its later volatile load; x86 (TSO) cannot do
  that, so no jcstress run was made (GUIDE §6.5). Cross-checks with herd7: JAM21 allows both outcomes
  (`PeekNull.java.litmus`, `PeekNotHead.java.litmus`: `Sometimes`), and the ARMv8 model allows them for the
  sequences `CASAL; STR` ‖ `LDAR; LDR; LDAR` (`PeekNull-casal`, `PeekNull-llsc`, `PeekNotHead-casal`,
  `PeekNotHead-dmb`: all `Sometimes`). The AArch64 encodings are my assumption of what HotSpot emits, modelled on
  `repos/jctools/herd`; they were not checked against real compiler output.
- Upstream: not found (searched issues and pull requests for peek / head / ManyToManyConcurrentArrayQueue);
  file identical on `master`.
- Confidence: high that the JMM allows it and that it is relaxed-memory-only; low-to-medium that it is
  observable on real ARM hardware (the plain load has to stay unsatisfied across another core's `poll` and
  `offer`); not verified on hardware.

### F4. `DynamicCompositeAgent`: a `tryRemove(a)` issued after `tryAdd(a)` can be processed before the add, and the agent stays — BUG-SC (low severity)
- Test: `tests/FindingDynamicCompositeAgentLostRemoveTest.kt`, logs
  `out/logs/FindingDynamicCompositeAgentLostRemoveTest.{classic,sc,jmm}.log` (all three fail).
- Scenario and results (`doWork()` returns the number of member agents, each reports one unit of work):

  | Thread 1 | Thread 2 |
  |---|---|
  | tryAdd(): true | doWork(): 0 |
  | tryRemove(): true | |
  | doWork(): 1 | |
  | doWork(): 1 | |

- Explanation (`sources/org/agrona/concurrent/DynamicCompositeAgent.java`): `doWork` reads the two request
  slots one after the other, `addAgent.get()` (line 148) and `removeAgent.get()` (line 154). Interleaving from
  the `classic` report: `addAgent.get(): null`; then `tryAdd` (`addAgent.compareAndSet(null, agent)`, line 242)
  and `tryRemove` (`removeAgent.compareAndSet(null, agent)`, line 282) both succeed; then
  `removeAgent.get(): agent` and `remove(agent)` — a no-op, the agent is not a member yet (`ArrayUtil.remove`
  returns the same array). The next duty cycle adds the agent, and nothing removes it any more.
  Every sequential order of the same calls ends with the agent removed. All accesses are volatile/CAS
  (the `setRelease(null)` of lines 303 and 328 plays no role), so this is a plain interleaving bug.
- Contract: "This class is threadsafe for add and remove."; `tryRemove`: "The agent is removed during the next
  doWork() duty cycle if this operation is successful." Here `tryRemove` returned `true` and two complete duty
  cycles later the agent is still a member.
- Hardware: not a memory-model effect; no jcstress.
- Upstream: not found (#99 of 2017 is about `onClose` racing with `remove`); file identical on `master`.
- Confidence: high that the interleaving is real; low-to-medium that upstream calls it a bug: the maintainers
  may answer that a caller has to wait for `hasAddAgentCompleted()` before issuing a dependent request — the
  Javadoc does not say so.

## Tool gaps and limitations met
- New: a call of `Unsafe.unpark(Object)` with an argument statically typed `Object` (`org.agrona.UnsafeApi.unpark`)
  makes the checker emit unverifiable bytecode (`VerifyError`), the class stays uninstrumented and every access
  through `UnsafeApi` is invisible; reproducer `tests/ToolGapUnsafeUnparkTest.kt`, workaround
  `-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote` (details in Notes).
- Known (GUIDE §5): a `long` inside a `byte[]` — `AtomicCounterTest` fails `sc`/`jmm` with "ClassCastException:
  class java.lang.Byte cannot be cast to class java.lang.Long"; all `AtomicBuffer`-based structures are untested.
- Queueing: two script calls outlasted the 600 s limit of my shell tool while waiting for a slot and were moved
  to the background by the harness; the second was stopped on the lead agent's instruction to wrap up.

## Notes
- `DynamicCompositeAgentTest` (random scenarios): `jmm` FAIL with `tryAdd(0): true` / `doWork(): 0` ‖
  `tryAdd(1): true; tryRemove(0): true`; `sc` and `classic` not run. The reported execution is itself an
  interleaving (every read takes the latest write of the graph's coherence order: `doWork` clears the add slot,
  the other thread fills both slots, `doWork` reads the remove slot), and it is harmless — the specification
  "a duty cycle is atomic" is stronger than anything the Javadoc promises. Candidate WRONG-TEST, not verified;
  missing: the `sc` run. F4 is the one interleaving of this family with a visible wrong end state.
- The `unpark` tool gap in detail: without the workaround the first `sc` run of
  `OneToOneConcurrentArrayQueueTest` failed single-threaded (three successful offers into a queue of capacity 2;
  that log was overwritten by the passing run). A diagnostic run with `-Xlog:exceptions=info` (log not kept)
  showed "VerifyError: Bad type on operand stack ... org/agrona/UnsafeApi.unpark(Ljava/lang/Object;)V @180:
  invokestatic ... Type 'java/lang/Object' (current frame, stack[2]) is not assignable to 'java/lang/Thread'".
  The reproducer's `sc` log shows the `VerifyError` warning and the outcome 0 where a JVM gives 1.
- All model-checker runs on Agrona classes ran with bytecode verification of application classes disabled
  (the workaround above); independent evidence: jcstress on the unmodified jar with default verification
  (F1, F2) and herd7/JAM21 on the distilled patterns (F1–F3).
- Not explored: the `setRelease(null)` of `DynamicCompositeAgent.add`/`remove` (lines 303, 328) followed by the
  read of the other slot has the store-buffering shape; `CachedEpochClock.advance` is a read followed by
  `lazySet` and was only driven from one thread.
- `ToolGapUnsafeUnparkTest.jmm` not run (the gap already shows under `sc`).
