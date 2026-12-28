# LMAX-Exchange/disruptor — com.lmax:disruptor:4.0.0

## Scope
Since 4.0.0 `com.lmax.disruptor.Sequence` keeps its value in a **plain** `long` field (`Sequence.java:21`):
`get()` is a plain read followed by `VarHandle.acquireFence()` (lines 88–89),
`set()` is `VarHandle.releaseFence()` followed by a plain write (102–103),
`setVolatile()` adds `VarHandle.fullFence()` (116–118),
and `compareAndSet` / `getAndAdd` are volatile-mode `VarHandle` operations on the same field (130).
Every cursor, gating sequence and consumer sequence of the library is such an object,
so the whole coordination protocol sits in category 1–3 of GUIDE §3a. Chosen:

- `Sequence` itself, as eight litmus programs (what the model allows for its access patterns);
- `RingBuffer` over `SingleProducerSequencer` and over `MultiProducerSequencer` as a bounded queue:
  `tryPublishEvent` against a manual consumer (cursor through a `SequenceBarrier`, own gating `Sequence`)
  and against the library's `EventPoller`;
- a two-stage consumer chain (`ring.newBarrier(sequenceOfA)` → `ProcessingSequenceBarrier` → `FixedSequenceGroup` →
  `Util.getMinimumSequence`);
- `RingBuffer.addGatingSequences` on a ring that is being published to (`SequenceGroups.addSequences`,
  shared with `SequenceGroup.addWhileRunning`) — the feature the sequencers keep their StoreLoad fence for;
- `LiteBlockingWaitStrategy` and `BlockingWaitStrategy` (flag-then-check wake-up protocol), with
  `ProcessingSequenceBarrier.alert`.

Threading contracts used:
`SingleProducerSequencer` — "Not safe for use from multiple threads as it does not implement any barriers"
(producer operations form one non-parallel group);
`MultiProducerSequencer` — "Suitable for use for sequencing across multiple publisher threads" (offers run in parallel);
a consumer sequence is advanced by its owner only (one non-parallel group per consumer).

Left out:
`TimeoutBlockingWaitStrategy`, `LiteTimeoutBlockingWaitStrategy`, `PhasedBackoffWaitStrategy` (wall clock);
`BatchEventProcessor` and the `dsl.Disruptor` (need running event loops and executors);
the blocking `next()` (spins with `parkNanos` while the ring is full);
`hasAvailableCapacity` / `remainingCapacity` as results ("should only be taken as an indication of available capacity");
`claimAndGetPreallocated` ("This can cause a data race");
`SequenceGroup` on its own (a volatile array updated by CAS; its `addWhileRunning` is the code tested through the sequencer).

## Results
Random tests: 12 scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 1500 executions each.
Litmus classes (`explore`) have no `classic` method. `hunt-run-class` does not run `sc` when `jmm` passes.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SequenceLitmusTest | com.lmax.disruptor.Sequence | 8 litmus programs: message passing, two `get()`s, store buffering after `set` / `setVolatile` / `compareAndSet`, `setVolatile` against a CAS, write–read coherence, increments | n/a | not run | PASS | root cause of F1 confirmed (`get()` is not ordered after a CAS); 2 outcomes JMM-SPEC-ONLY |
| SingleProducerQueueTest | com.lmax.disruptor.RingBuffer + SingleProducerSequencer | offer (`tryPublishEvent`), poll (barrier cursor, gating `Sequence`) | not run | PASS | FAIL | BY-DESIGN (F3) |
| MultiProducerQueueTest | com.lmax.disruptor.RingBuffer + MultiProducerSequencer + EventPoller | offer (`tryPublishEvent`), poll (`EventPoller.poll`) | not run | PASS | FAIL | BY-DESIGN (F3) |
| PipelineTest | com.lmax.disruptor.ProcessingSequenceBarrier + FixedSequenceGroup on a single-producer RingBuffer | offer, stageA, stageB | not run | PASS | FAIL | BY-DESIGN (F3) |
| WaitStrategyLitmusTest | com.lmax.disruptor.LiteBlockingWaitStrategy, BlockingWaitStrategy | `waitFor(0)` against `publishEvent`; `waitFor(0)` against `alert()` | n/a | not run | PASS | NO-FINDING |
| FindingAddGatingSequencesTest | com.lmax.disruptor.SequenceGroups.addSequences (via `RingBuffer.addGatingSequences`) + SingleProducerSequencer | litmus: 2 × `tryPublishEvent` ∥ `addGatingSequences` | n/a | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingAddGatingSequencesMultiProducerTest | the same + MultiProducerSequencer | the same litmus | n/a | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingAddGatingSequencesCapacityCheckTest | the same + SingleProducerSequencer.hasAvailableCapacity(int) | litmus: `tryPublishEvent`, `hasAvailableCapacity(1)`, `tryPublishEvent` ∥ `addGatingSequences` | n/a | PASS | FAIL | BUG-JMM-SB (F2) |
| FindingSingleProducerOfferFullTest | com.lmax.disruptor.RingBuffer + SingleProducerSequencer | custom scenario | PASS | PASS | FAIL | BY-DESIGN (F3) |

Hardware (`hunt-jcstress`, x86-64, log `out/logs/jcstress.Disruptor.log`):
`DisruptorAddGatingCapacityCheck` (F2) 3,511,514 of 116,870,215 samples;
`DisruptorSingleProducerOfferFull` (F3) 1,490,570 of 104,363,580 samples.
Model cross-checks (`hunt-herd`, files in `herd/`): see the findings.

## Findings

### F1. A gating sequence added to a live ring buffer can start from a stale cursor while the producer misses it: the producer overwrites the new consumer's first event — BUG-JMM-WEAK
- Tests: `tests/FindingAddGatingSequencesTest.kt`
  (classes `FindingAddGatingSequencesTest`, `FindingAddGatingSequencesMultiProducerTest`),
  logs: `out/logs/FindingAddGatingSequencesTest.jmm.log`, `out/logs/FindingAddGatingSequencesMultiProducerTest.jmm.log`
  (`sc` logs next to them: no violating execution).
- Scenario (ring of one slot, no gating sequence yet) and the violating outcome:

  | Producer thread | Joining thread |
  |---|---|
  | tryPublishEvent(1): true | addGatingSequences(gate) |
  | tryPublishEvent(2): true | |

  Afterwards `gate.get() == -1`, so the joined consumer still has to read event 0, but the slot of event 0 holds `2`:
  `JoinOutcome(cursorBeforeCas=-1, gate=-1, published=2, firstEvent=2)`.
  Under `jmm` 3 of 31 executions violate the property with the single-producer sequencer
  (1 of them with both cursor reads of the joining thread at −1, see "Tool gaps" for the other 2)
  and 1 of 17 with the multi-producer sequencer; under `sc` none of 21 and 16.
  By the code, a single-producer consumer then reads event 1's data as event 0 and again as event 1;
  with a multi-producer ring the availability flag of sequence 0 has been replaced by that of sequence 1
  (`MultiProducerSequencer.java:237`), so `isAvailable(0)` stays false and the consumer never advances.
- Explanation (single producer, events of the execution graph in the `jmm` log):
  the producer publishes event 0 with `cursor.set(0)` (T1:30–31: release fence, plain write, `Sequence.java:102–103`);
  in its second `tryNext` it runs `cursor.setVolatile(nextValue);  // StoreLoad fence`
  (`SingleProducerSequencer.java:106`; T1:51–53: release fence, plain write, full fence)
  and then reads the volatile `gatingSequences` (`SingleProducerSequencer.java:109`, T1:54–55),
  getting the old empty array; with no gate it caches 0 and claims sequence 1 (T1:56, T1:59), overwriting the slot (T1:66).
  The joining thread publishes the new array with a volatile CAS
  (`SequenceGroups.java:50`, T2:27–29) and then executes `cursorSequence = cursor.getCursor();`
  (`SequenceGroups.java:52` → `AbstractSequencer.java:65` → `Sequence.get()`): a **plain** read (`Sequence.java:88`, T2:32–33)
  that returns −1, the constructor's value, followed by an acquire fence (T2:34).
  This is Dekker's protocol (store buffering): each side writes, then reads the other side's variable, and both miss.
  The producer side is fenced, but on the joining side nothing orders the plain read after the CAS:
  a volatile CAS is ordered only against other volatile accesses and full fences,
  and an acquire fence after the read orders nothing before it.
  The multi-producer variant is the same with the cursor written by `cursor.compareAndSet` (`MultiProducerSequencer.java:172`)
  and `gatingSequences` read at `MultiProducerSequencer.java:167`.
  Before 4.0.0 `value` was a `volatile long` (3.4.4 `Sequence.java:30`, `get()` is `return value;`),
  so the read was a volatile read and the protocol was sound;
  upstream PR #344 (merged 2021-01-18) replaced it by the plain field with fences.
- Model cross-checks (`hunt-herd`, JAM21; outcome = both sides miss):
  `AddGatingDekker.java.litmus` Sometimes, `AddGatingDekkerMultiProducer.java.litmus` Sometimes,
  `AddGatingDekkerVolatileGet.java.litmus` (cursor read as a volatile read) Never;
  `SequenceLitmusTest.dekkerFenceAgainstCas` and `sbCompareAndSet` show the same outcome on bare `Sequence` objects.
- Contract:
  `Sequence.get`: "Perform a volatile read of this sequence's value.";
  `RingBuffer.addGatingSequences` / `Sequencer.addGatingSequences`: "Add the specified gating sequences to this instance
  of the Disruptor. They will safely and atomically added to the list of gating sequences.";
  `SequenceGroup.addWhileRunning`: "It will set the sequences to cursor value of the ringBuffer just after adding them.
  This should prevent any nasty rewind/wrapping effects.";
  `MultiProducerSequencer` (comment above `setAvailable`): "we can't wrap without the gating sequences moving forward".
  The maintainer on the fence in `next()` (upstream issue #291): "This is there because of a feature that we added in the
  very early days to allow the dynamic addition of gating sequences to the RingBuffer. This requires a StoreLoad barrier
  when updating the sequence."
- Hardware: not reproducible on x86 — the CAS is a `lock cmpxchg`, which drains the store buffer, so the following load
  cannot miss the producer's fenced store (no jcstress test written for this variant).
  The shape is store buffering, but it needs a store→load reordering across a CAS that TSO does not have:
  hence BUG-JMM-WEAK and not BUG-JMM-SB.
  For the instructions HotSpot C2 emits (jdk17u `aarch64.ad`, `ppc.ad`; copies in `$H/herd/hotspot`):
  `AddGatingDekker-llsc.litmus` (CAS as `ldaxr`/`stlxr`, cursor read as `ldr; dmb ishld`) Sometimes under the Arm model,
  `AddGatingDekkerMultiProducer-llsc.litmus` Sometimes,
  `AddGatingDekker-casal.litmus` (LSE atomics) Never,
  `AddGatingDekker-llsc-ldar.litmus` (the pre-4.0.0 volatile read and write) Never;
  `AddGatingDekkerPower.ppc-litmus` (CAS followed by `isync`, read followed by `lwsync`) Sometimes under herd's POWER model.
  So the Arm architecture allows it on cores without LSE atomics (or with `-XX:-UseLSE`), and POWER allows it.
  Practical exposure is narrow. On AArch64 only C2-compiled code lacks a full barrier after the CAS
  (jdk17u C1 emits `membar(AnyAny)` after it, `c1_LIRAssembler_aarch64.cpp:1533–1543`; the runtime's
  conservative `Atomic::cmpxchg` adds one too), G1's post-write barrier executes a StoreLoad barrier when the
  holder's card is not young (`g1BarrierSetC2.cpp:470–472`), and `addGatingSequences` is rarely hot enough for C2.
- Upstream: known since the day of this run. PR #529 "Fence addGatingSequences before it reads the cursor"
  (opened 2026-11-18 15:21 UTC, while this hunt was running; open) describes the same race, adds `VarHandle.fullFence()`
  before the cursor read at `SequenceGroups.java:52`, and reports a jcstress reproduction on an Arm machine with
  `-XX:-UseLSE` (7,249 forbidden samples for the `tryNext`-only variant) — reported there, not re-run here.
  Open PRs #524 and #525 (2026-11-13) rework the producer-side fence only.
  Open PR #528 (2026-11-18) turns `get()` into `getAcquire`: `AddGatingDekkerAcquireGet.java.litmus` is still Sometimes
  under JAM21, while `AddGatingDekker-llsc-getAcquire.litmus` (`ldar` after `stlxr`) is Never on Arm.
  4.0.0 is the latest release; `master` has the same `Sequence`.
- Confidence: high that the JMM (the checker and JAM21 agree) and the Arm and POWER architecture models allow it,
  and that the 4.0.0 code no longer has the StoreLoad ordering its own design calls for;
  low that it is hit in production. Not verified here: a run on AArch64 without LSE or on POWER hardware.

### F2. `SingleProducerSequencer.hasAvailableCapacity(int)` reads the gating sequences without the StoreLoad fence and caches the result: a gating sequence added concurrently is wrapped — BUG-JMM-SB
- Test: `tests/FindingAddGatingSequencesTest.kt` (class `FindingAddGatingSequencesCapacityCheckTest`),
  log: `out/logs/FindingAddGatingSequencesCapacityCheckTest.jmm.log`; hardware: `jcstress/DisruptorAddGatingCapacityCheck.java`.
- Scenario (ring of one slot, no gating sequence yet) and the violating outcome:

  | Producer thread | Joining thread |
  |---|---|
  | tryPublishEvent(1): true | addGatingSequences(gate) |
  | hasAvailableCapacity(1) | |
  | tryPublishEvent(2): true | |

  Afterwards `gate.get() == -1` and the slot of event 0 holds `2`:
  `JoinOutcome(cursorBeforeCas=-1, gate=-1, published=2, firstEvent=2)`; `jmm` 3 of 21 executions, `sc` 0 of 16.
- Explanation: the producer publishes event 0 with a release write (`SingleProducerSequencer.java:225` → `Sequence.set`, T1:30–31).
  The public `hasAvailableCapacity(int)` calls `hasAvailableCapacity(requiredCapacity, false)` (line 92),
  which skips `cursor.setVolatile(nextValue)` (lines 104–107), reads the volatile `gatingSequences` (line 109, T1:45–46:
  the old empty array) and stores the result in `cachedValue` (line 110, T1:47: 0).
  The next `tryNext` trusts the cache (T1:58–59) and claims sequence 1 without looking at the gating sequences again.
  The joining thread does its CAS (`SequenceGroups.java:50`, T2:27–29) and reads the cursor as −1 (`SequenceGroups.java:52`, T2:32–33).
  Plain store buffering: the producer's cursor write is not followed by a StoreLoad barrier before its read of `gatingSequences`.
  `herd/AddGatingCapacityCheck.java.litmus`: Sometimes under JAM21.
  (The checker's violating executions of this class include those of F1; the jcstress result below separates the two,
  because F1 cannot happen on x86.)
- Contract: as F1 (`addGatingSequences`: "They will safely and atomically added to the list of gating sequences").
  `Sequenced.hasAvailableCapacity` is documented as "only ... an indication of available capacity", which covers its
  return value, not the overwrite by the following `tryPublishEvent`.
- Hardware: reproduced on this x86-64 machine with jcstress:
  `true, true` (second event published, gate at −1) in 3,511,514 of 116,870,215 samples (3.00%).
- Upstream: known — open PR #525 "Fix `SingleProducerSequencer` wrapping a gating sequence" (2026-11-13) describes this scenario.
- Confidence: high.

### F3. `tryPublishEvent` reports "insufficient capacity" after a consumer has freed a slot, while that consumer finds nothing published — BY-DESIGN
- Test: `tests/FindingSingleProducerOfferFullTest.kt`, log: `out/logs/FindingSingleProducerOfferFullTest.jmm.log`;
  hardware: `jcstress/DisruptorSingleProducerOfferFull.java`.
  The same shape is what `SingleProducerQueueTest`, `MultiProducerQueueTest` and `PipelineTest` report.
- Scenario and results (ring of two slots):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | poll(): 1 | offer(2): true |
  | poll(): null | offer(3): false |

  `poll(): null` puts the second poll before `offer(2)`, so `offer(3)` found one event in a ring of two — and returned false.
  `MultiProducerQueueTest`: initial `offer(2): true`; thread 1 `poll(): 2`, `poll(): null`;
  thread 2 `offer(3): true`, `offer(1): false`.
  `PipelineTest`: initial `offer(2): true`; thread 1 `offer(2): true`, `stageB(): null`;
  thread 2 `stageA(): 2`, `stageA(): null`.
- Explanation: store buffering between two ordered writes
  (in the execution graph T0 is "Thread 1", the consumer, and T1 is "Thread 2", the producer).
  The consumer advances its sequence with `Sequence.set` (release fence, plain write, `Sequence.java:102–103`; T0:64–65)
  and then reads the cursor (`Sequence.java:88`; T0:77–78 reads 0);
  the producer publishes with `cursor.set` (`SingleProducerSequencer.java:225`; T1:31–32),
  later runs `cursor.setVolatile(nextValue)` (line 106; T1:53–55) and reads the consumer's sequence through
  `Util.getMinimumSequence` (`Util.java:66`; T1:60–61 reads −1). The consumer has no fence between its write and its read.
  In the multi-producer run the consumer is `EventPoller.poll` (`EventPoller.java:116` write, lines 95 and 121 reads)
  and the producer's stale read is at `MultiProducerSequencer.java:78`.
  `herd/OfferFullPollEmpty.java.litmus`: Sometimes under JAM21.
  The execution the checker printed for `PipelineTest` additionally contains a backward cursor read
  (T1:13 reads 1, T1:42 reads 0), which JAM21 forbids; the same results follow from store buffering alone.
- Contract: `EventSink.tryPublishEvent`: "@return true if the value was published, false if there was insufficient capacity";
  `Sequenced.tryNext`: "@throws InsufficientCapacityException thrown if there is no space available in the ring buffer".
  Against that: `Sequence.set`: "Perform an ordered write of this sequence. The intent is a Store/Store barrier between this
  write and any previous store" — consumers publish their progress lazily on purpose;
  `Sequenced.hasAvailableCapacity`: "the response should only be taken as an indication of available capacity";
  `EventPoller`: "Experimental poll-based interface".
  The library nowhere promises a linearizable queue, both stale answers are conservative, and no event is lost or overwritten.
  This is the JCTools F1 pattern without the "false iff full" promise; whether the Javadoc of `tryPublishEvent` should say
  "may fail spuriously" is the maintainers' call.
- Hardware: reproduced on this x86-64 machine with jcstress:
  `true, true` in 1,490,570 of 104,363,580 samples (1.43%).
- Upstream: not found as an issue.
- Confidence: high that the behaviour is real; the classification is a reading of the documentation.

## Tool gaps and limitations met
- The checker gives `VarHandle.acquireFence` / `fullFence` no effect on the coherence of plain accesses:
  two `Sequence.get()` calls of one thread may go backwards, and two writers may each read back only the other's value
  (`SequenceLitmusTest.monotonicReads`, `writeReadCoherence`). JAM21 forbids both
  (`herd/SequenceGetGoesBackwards.java.litmus`, `herd/SequenceWriteReadCoherence.java.litmus`: Never) — JMM-SPEC-ONLY.
  It contributes 2 of the 3 violating executions of `FindingAddGatingSequencesTest`
  (the test therefore records the pre-CAS cursor value and prints an execution without a backward read)
  and it is in the execution printed for `PipelineTest`.
- `hunt-herd` runs only JAM21 and the Arm model; the POWER litmus was run with `herd7 -model ppc.cat` directly.
- Litmus (`explore`) tests cannot be run by the classic checker.
- Non-atomic treatment of a plain `long` (JLS §17.7) is not modelled.
- `MultiProducerQueueTest`: `jmm` 169 s and `sc` 73 s for 12 scenarios (spin loop in `poll`), close to the 240 s timeout.
- The logs carry harmless `[WARN] Failed to get object field offset for field arg$1` lines for lambda captures.

## Notes
- Counts of what ran: 9 test classes, 17 `hunt-run` invocations (plus 3 superseded ones, logs in `out/logs/superseded/`),
  1 `hunt-jcstress` run with 2 tests, 13 `hunt-herd` litmus files and 1 direct `herd7` run.
  Not run: `classic` of the three random tests (`sc` passed), `sc` of the two litmus classes whose `jmm` passed.
- The first version of the join test (`out/logs/superseded/DynamicGatingSingleProducerLitmusTest.*.log`) stopped at a
  violating execution that relied on a backward cursor read; it was replaced by `FindingAddGatingSequencesTest`.
- A linearizability formulation of the join (operations `offer`, `join`, `poll`) was dropped before running:
  `addSequences` shows the producer a provisional, lower gate before its CAS, so `tryPublishEvent` can report "full" early
  even under SC — conservative and intended, but not linearizable. The property is checked as an assertion instead.
- `SequenceLitmusTest`: the first `jmm` run (log kept as `out/logs/superseded/SequenceLitmusTest.jmm.first-run.log`)
  only printed the outcome sets; the assertions were added from that output and the final version was run again
  (PASS, the same outcome sets).
- `MultiProducerQueueTest.poll` spins while `EventPoller.poll` returns `GATING` (a slot is claimed but not published),
  as `BatchEventProcessor` does; returning "empty" there would not be linearizable even under SC.
- Observed by reading the code, not tested and not counted as findings:
  (a) `Sequence.value` is a non-volatile `long` read and written with plain accesses, which JLS §17.7 allows a JVM to split
  into two 32-bit halves (upstream PR #528 raises this);
  (b) `SingleProducerSequencer.next` / `tryNext` store `nextValue`, the last *claimed* sequence, into the cursor
  (lines 151 and 106), which publishes a claim that has not been published yet (upstream issue #477, open PR #524);
  (c) `LiteTimeoutBlockingWaitStrategy` raises `signalNeeded` after re-checking the cursor, so a publish in between is not
  signalled and the waiter sleeps until its timeout (needs a clock to test).
- Two `hunt-run-class` calls outlived the 600 s limit of the agent's shell tool while queueing and were continued by the
  harness in the background; no second copy was started.
