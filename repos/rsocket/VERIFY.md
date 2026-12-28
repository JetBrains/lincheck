# rsocket/rsocket-java (io.rsocket:rsocket-core:1.1.5): verification

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `UnboundedProcessor` completes the subscriber and discards a frame emitted before `onComplete` (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, critical). The models disagree: Arm allows it, the faithful JAM21 encoding forbids it. | Source and access modes re-derived. Execution graph re-read and `jmm`/`sc` re-run. AArch64 litmus corrected (it was missing the `DMB ISH` of the queue's `putOrdered`) and re-run, plus 2 control litmus tests. JAM21 file corrected (it was missing the consumer-index read): JAM21 now says `Never`. Contract, users and upstream checked. Explanation and story rewritten. |
| F2. A normal frame overtakes a prioritized frame that the same thread emitted first (BUG-SC) | **BY-DESIGN** | `classic` re-run (FAIL, plain interleaving). Looked for a contract: none promises any order between the priority queue and the normal queue. The class reorders them by design. The test uses the API the way `BaseDuplexConnection.sendFrame` does, so it is not WRONG-TEST. |

## F1. `UnboundedProcessor` completes its subscriber and discards a frame emitted before `onComplete`

### Source (re-derived from `sources/`)

The fields are in `io/rsocket/internal/UnboundedProcessor.java`:
`boolean done;` is plain (line 58) and `volatile long state;` is volatile (line 81).
In the embedded JCTools copy (`io/rsocket/internal/jctools/queues/BaseMpscLinkedArrayQueue.java`),
`producerIndex` and `consumerIndex` are `volatile long` fields (lines 55, 95).
`casProducerIndex` is `UNSAFE.compareAndSwapLong` (line 67), and `soRefElement` is a `putOrderedObject`.

Producer thread T2, in program order (`tryEmitNormal(2)`, then `onComplete()`):
1. `offer` CASes `producerIndex` 2 → 4 (volatile CAS, `BaseMpscLinkedArrayQueue.java:276`).
2. It stores the frame into the slot (release, line 282).
3. `markValueAdded` CASes `state` (volatile CAS, `UnboundedProcessor.java:844`, called from line 185).
   The drainer holds the work counter, so it returns at lines 198–199.
4. `onComplete` writes `done = true` (**plain** write, line 302).
5. `markTerminatedOrFinalized` CASes `state` to TERMINATED (volatile CAS, line 909, called from line 304).
   It returns at lines 319–320.

Subscriber thread T1 (`request(1)`):
- It takes the work counter (lines 557–568).
- It polls and delivers frame 1 (lines 354, 369). Now `r == e`.
- It reads `done` (**plain** read, line 378).
- It runs `q.isEmpty()`, which reads `consumerIndex` and then `producerIndex` (both volatile,
  `BaseMpscLinkedArrayQueue.java:228`), and then `pq.isEmpty()`.
- `checkTerminated` reads `state` (volatile, line 410).
- With `done && empty && isTerminated`, it calls `clearAndFinalize`, which releases every queued frame, and then
  `onComplete` (lines 422–440).

The outcome needs these reads:
- The plain read of `done` (line 378) returns T2's write 4.
- The *later* volatile read of `producerIndex` misses T2's *earlier* write 1.
- The read of `state` returns write 5.

This is message passing read in the wrong order.
The JLS allows it: a plain read is not ordered before a following volatile read, and nothing orders T2's write 4
before T1's read.
The comment at lines 375–377 relies on exactly this order: "done has to be read before queue.isEmpty".

The agent's execution graph (`out/logs/FindingUnboundedProcessorLostFrameTest.jmm.log`) and my re-run
(`out/verify-logs/FindingUnboundedProcessorLostFrameTest.jmm.log`) show the same events:
- T0:174 Plain `done` read=true, rf T1:81 (line 302).
- T0:176 Volatile `consumerIndex` read=2.
- T0:178 Volatile `producerIndex` read=2, rf T0:55 (the initial offer), although T1:54 wrote 4.
- T0:184 Volatile `state` rf T1:88 (line 909).
- Then T0:232 writes `Frame#19.released = true`: frame 2 is released, not leaked.
- `received() = 1,complete`.

The agent's explanation is correct in substance. It has two flaws:
- It gave `ResumableDuplexConnection` as the in-tree user. That class's frames store subscribes with
  `requestFusion(Fuseable.ANY)` (`InMemoryResumableFramesStore.java`, `FramesSubscriber.onSubscribe`), so the
  processor runs in ASYNC-fused mode there and `drainRegular` is never used.
- A matching user exists outside rsocket-core: `LocalDuplexConnection` of rsocket-transport-local 1.1.5
  (read at the 1.1.5 tag on GitHub).
  Its `sendFrame` calls `out.tryEmitNormal`, its `dispose` calls `out.onComplete()`, and the peer subscribes through
  an operator that refuses fusion.

### Checker artefacts (addendum §B1/§B3)

None of these apply:
- The execution has two threads only, so there is no relayed visibility.
- There is no plain read-back of a thread's own write.
- The racing reads are rsocket code, not JDK internals.
- No unmodelled fence is involved. Netty's `Unsafe.storeFence` in the `ByteBuf` constructor only orders the fields
  of the new frame, and no failing read touches them.
- No static state or objects created outside the scenario are involved. The processor and recorder are built in
  the test constructor, which is inside the analysed execution (T0:2).

### Contract

- "The implementation keeps the order of signals." (`UnboundedProcessor.java:43`). The producer signalled `onNext(frame2)` and then
  `onComplete()`. The subscriber gets `onComplete` and never gets `frame2`.
- The authors' own comments at lines 345–347 and 375–377 describe this race as the one the code must prevent.
- Sequentially, `onComplete` with queued frames is graceful: `markTerminatedOrFinalized` adds work and the drain
  loop delivers the queue before completing (lines 323–328).

### Evidence that does not depend on Lincheck's memory model

`sc` PASS and `classic` PASS (agent, 5,000 invocations each), `sc` PASS again in my re-run.
Not reproduced on hardware: there is no jcstress test, and x86 cannot show the reordering.

herd7 results (`herd/`):

| File | Model | Result |
|---|---|---|
| `UnboundedProcessorLostFrame-casal.litmus` (corrected) | Arm, C2 with LSE (`CASAL`) | **Sometimes** (8 of 88) |
| `UnboundedProcessorLostFrame-llsc.litmus` (corrected) | Arm, C2 without LSE (`LDAXR/STLXR`) | **Sometimes** (1 of 22) |
| `UnboundedProcessorLostFrame-reader-dmb.litmus` (new control) | Arm, drainer as the interpreter/C1 emit it (`DMB ISH` before each volatile load) | Never |
| `UnboundedProcessorLostFrameVolatileDone.litmus` (new) | Arm, `done` volatile (`STLR`/`LDAR`) | Never |
| `UnboundedProcessorLostFrame.x86-litmus` (agent) | x86-TSO | Never |
| `UnboundedProcessorLostFrame.java.litmus` (agent, no consumer-index read) | JAM21 | Sometimes |
| `UnboundedProcessorLostFrameIsEmpty.java.litmus` (new, faithful: adds the `consumerIndex` volatile read and the slot's `setRelease`) | JAM21 | **Never** |
| `UnboundedProcessorLostFrameFull.java.litmus` (new, also the producer's reads before each CAS) | JAM21 | Never |
| `UnboundedProcessorLostFrameVolatileDone.java.litmus` (agent) | JAM21 | Never |

Corrections to the agent's AArch64 files:
- The agent's casal and llsc tests left out the queue's `soRefElement` (`putOrderedObject`, a `DMB ISH` then
  `STR` on AArch64, `herd/README.md`) between the `producerIndex` CAS and the store of `done`. I added it.
  The original casal file is kept as `verify-scratch/UnboundedProcessorLostFrame-casal.agent-original.litmus`.
- The barrier fully orders the producer, so the outcome now rests on the reader alone. C2 emits
  `LDR done; LDAR consumerIndex; LDAR producerIndex; LDAR state`, and an `LDAR` does not order an earlier `LDR`.
- No `DMB ISHST` for allocations is needed inside the window: frame 2 is allocated before `tryEmitNormal`, and
  nothing escaping is allocated between the CAS and `done = true`. The `log` calls return early because the logger
  is null.
- Also left out on P0: the `LDAR` before each CAS and the `LDR`s of `done`. They add no ordering, because each
  `CASAL` is acquiring. A version with all of them did not finish in 570 s.

The models disagree on JAM21. The agent's JAM21 file has `D.get(); P.getVolatile(); S.getVolatile()` on the
reader. Line 228 actually reads `consumerIndex` before `producerIndex`. With that read, JAM21 says `Never`.
Variants in `verify-scratch/` isolate why:
- `V3`: `P.setVolatile; D.set` against `D.get; C.getVolatile; P.getVolatile` gives Sometimes.
- `V8`: the same plus `S.setVolatile` after `D.set` gives Never.
- `V7`: the same without the `C` read gives Sometimes.

The cause is JAM21's push order. Both threads have a volatile access followed by another volatile access
(`volint`), so `pushto` must linearise the producer's `P` write against the reader's `C` read consistently with
`po;rf;po` through the plain `D` accesses. That forces the `P` write before the reader's `P` read.
Neither the JLS nor the Arm model has that rule.

This is the situation of `GUIDE-ADDENDUM.md` §B1 ("when JAM21 says `Never` but x86-TSO or the Arm model says
`Sometimes`, record all three results ('models disagree') and judge the candidate on the hardware models").
The Arm model allows it for the instructions C2 emits, so I classify it REAL-BUG.
The lead's brief asked for JAM21 `Sometimes` *and* Arm `Sometimes`. The faithful JAM21 encoding does not meet
that, so the lead should confirm the verdict.
In practice the outcome needs C2-compiled `drainRegular` on AArch64. The interpreter and C1 put a `DMB ISH` before
volatile loads (control test: Never). On x86 it would need C2 to schedule the plain load after the volatile loads.
The JSR-133 cookbook allows that, but I did not show it.

The same shape is in the unbounded-demand loop (lines 348–358: plain `done`, then the volatile reads of
`pq.poll()`/`q.poll()`). There, `tryEmitFinal` (lines 216–217) could deliver the final frame and drop an earlier
one. I found this by reading the code; the agent's larger scenario did not reach it.

### Upstream

Not found.
- `master` `UnboundedProcessor.java` is byte-identical to 1.1.5 (`verify-scratch/upstream/UnboundedProcessor.master.java`).
- 1.1.5 (2025-02-03) is the latest release.
- The issue/PR search for "UnboundedProcessor" (#1106, #1028, #990, #986, #947, …) finds no report of the plain
  `done` read.

### Severity

Critical: data is lost. `tryEmitNormal`/`onNext` accepted frame 2 (it returned `true`). Then the frame is released
without delivery, and the subscriber is completed as if the stream had ended normally.

### Explanation and story

I rewrote `explanations/F1.md` and `stories/F1.json`:
- The steps are now in time order, with the reader-side reordering that the Arm model and the JIT allow. The
  agent's "writes T1 cannot see yet" telling does not fit Arm, where the producer's `DMB ISH` orders its stores.
- The in-tree user is now `LocalDuplexConnection` instead of the fused `ResumableDuplexConnection`.
- I added the herd results, including the JAM21 disagreement.

`--check-story`: 11 steps, 0 problems. The agent's versions are kept in `verify-scratch/F1.agent.{md,json}`.

## F2. A normal frame overtakes a prioritized frame that the same thread emitted first

### Source

The drain loop polls `pq` (line 350) and only if it is empty `q` (line 354). These are two separate steps.
`classic` shows the interleaving:
1. The drainer finds `pq` empty in its second iteration.
2. The producer's `tryEmitPrioritized(2)` offers to `pq` (line 143) and returns because the work counter is held
   (lines 149, 162–163).
3. The producer's `tryEmitNormal(3)` offers to `q` (line 179) and returns (lines 185, 198–199).
4. The drainer's `q.poll()` takes 3 and delivers it (line 369). Frame 2 follows.

The result is `1,3,2,` (my re-run: `out/verify-logs/FindingUnboundedProcessorPriorityOrderTest.classic.log`).
The agent's reading is correct, and it is a plain interleaving.

### Contract

None is violated.
- "The implementation keeps the order of signals." (line 43) cannot cover the order between the two queues. The
  class reorders them by design: a prioritized frame emitted after normal frames is delivered first. Sequentially,
  `tryEmitNormal(1); tryEmitPrioritized(2); request(n)` delivers `2,1` (drain lines 350–356), and the agent's own
  expected results include `2,1,3`.
- Upstream's unit test asserts that reordering: `testPrioritizedSending`, "Test that prioritized value sending
  deliver prioritized signals before the others" (`rsocket-core/src/test/java/io/rsocket/internal/UnboundedProcessorTest.java`
  on `master`).
- The only statement about the priority queue is PR #718: KEEPALIVE/LEASE frames "SHOULD be delivered as soon as
  possible". That is a best-effort goal, not a guarantee that a prioritized frame precedes every normal frame
  emitted after it.
- Within each queue the order is kept: 1 before 3.
- Reactive Streams §1.3 (serial signals) is respected.
- `DuplexConnection.sendFrame` promises no ordering (`DuplexConnection.java:29-33`).

### Test usage

The test is not WRONG-TEST. One producer thread calls `tryEmitPrioritized` and then `tryEmitNormal`, as
`BaseDuplexConnection.sendFrame` does for a stream-0 frame followed by a stream-N frame (`BaseDuplexConnection.java:31-36`).
The subscriber requests from its own thread. The outcome is real behaviour that the documentation allows.

Upstream: not found. `master` is identical.

## Runs made by the verifier

3 `hunt-*` calls (budget 10). No compile was needed (`out/classes` was present). No jcstress.

| Call | Result |
|---|---|
| `HUNT_LOG_DIR=repos/rsocket/out/verify-logs bin/hunt-run repos/rsocket FindingUnboundedProcessorLostFrameTest jmm 120` | FAIL, 30.8 s, same graph as the agent's (`received() = 1,complete`) |
| `… FindingUnboundedProcessorLostFrameTest sc 120` | PASS, 38.4 s |
| `… FindingUnboundedProcessorPriorityOrderTest classic 120` | FAIL, 15.6 s (`received() = 1,3,2,`) |

The `hunt-herd` runs are listed in the F1 table above. One of my herd loops was moved to the background by the
shell tool after 120 s. It finished by itself, and I started no second copy. That run tried the full-producer
version of the casal test, which I later dropped as intractable (it also did not finish in a 570 s foreground run).
