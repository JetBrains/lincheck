# rsocket/rsocket-java — io.rsocket:rsocket-core:1.1.5

JDK 17 (the default). Dependencies fetched with the artifact: reactor-core 3.4.41, netty-buffer/netty-common
4.1.117.Final, reactive-streams 1.0.4, slf4j-api 1.7.36.

## Scope
Three structures, chosen by `GUIDE.md` §3a:

- `io.rsocket.internal.UnboundedProcessor` — the frame queue between RSocket and its transport
  (`BaseDuplexConnection.sender`, `ResumableDuplexConnection.savableFramesSender`). Plain fields `done`,
  `cancelled`, `last`, `error` next to a volatile `long state` (flags + WIP counter) drained by a queue-drain loop
  over two embedded JCTools MPSC queues. Contract, class Javadoc (`UnboundedProcessor.java:40-44`): "A Processor
  implementation that takes a custom queue and allows only a single subscriber. The implementation keeps the order
  of signals." Every test uses one producer thread and one subscriber thread (signals serial, `request`/`cancel`
  from the subscriber), so no test depends on concurrent producers. Custom scenarios only: delivery is
  asynchronous by design (whoever holds the WIP counter delivers), so "what the subscriber received" is read once,
  after the parallel part.
- `io.rsocket.internal.jctools.queues.MpscUnboundedArrayQueue` — the JCTools copy embedded in rsocket-core
  (`putOrderedObject`/`putOrderedLong` stores, the queue behind `UnboundedProcessor`). Contract
  (`MessagePassingQueue.java:110-125`): `offer` "Called from a producer thread", `poll` "Called from the consumer
  thread", "null iff empty"; `BaseMpscLinkedArrayQueue.poll`: "This implementation is correct for single consumer
  thread use only." → `poll`/`peek` in one non-parallel group. Chunk size 2 so that every second offer resizes.
  `isEmpty()`/`size()` left out ("This method's accuracy is subject to concurrent modifications",
  `MessagePassingQueue.java:151-152`).
- `io.rsocket.core.ResolvingOperator` — the caching core of `ReconnectMono` (CAS on a subscriber array with
  sentinel states, plain `value`/`t` published by the CASes). Package-private, so the test is in `io.rsocket.core`;
  the resolution source is modelled as in `ReconnectMono` (`doSubscribe` starts a resolution, a `resolve` operation
  in its own non-parallel group completes it). The class has no Javadoc; the test checks linearizability of its
  synchronous results only.

Left out: `io.rsocket.core.StateUtils` (CAS-only helpers on a `long`, nothing that can differ between `sc` and
`jmm`, and the request operators that use it need a connection, allocator and frame codecs), the
`io.rsocket.loadbalance.ResolvingOperator` copy (identical code apart from the package and the removed
`DeferredResolution` classes), `BaseWeightedStats`/`Ewma` (`synchronized` statistics), `InMemoryResumableFramesStore`
and `ClientServerInputMultiplexer` (need real frames and connections), the fused (`Fuseable.ASYNC`) mode of
`UnboundedProcessor` (budget).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingUnboundedProcessorLostFrameTest | io.rsocket.internal.UnboundedProcessor | custom: `emit(1)`; `requestOne()` ∥ `emit(2)`, `complete()`; `received()` | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| UnboundedProcessorFinalFrameTest | io.rsocket.internal.UnboundedProcessor | custom: `emit(1)`; `requestAll()` ∥ `emit(2)`, `emitFinal(3)`; `received()` | PASS (first attempt) | TIMEOUT (first attempt, 120 s) | PASS (10,000 executions, not exhaustive; first attempt TIMEOUT at 120 s) | NO-FINDING (inconclusive, see Notes) |
| UnboundedProcessorTest | io.rsocket.internal.UnboundedProcessor | custom: `emit(1)`; `cancel()` ∥ `emit(2)`; `received()`, `released()` | not run | not run | PASS | NO-FINDING |
| FindingUnboundedProcessorPriorityOrderTest | io.rsocket.internal.UnboundedProcessor | custom: `emit(1)`; `requestAll()` ∥ `emitPrioritized(2)`, `emit(3)`; `received()` | FAIL | FAIL | FAIL | BUG-SC (F2) |
| EmbeddedMpscUnboundedArrayQueueTest | io.rsocket.internal.jctools.queues.MpscUnboundedArrayQueue | offer; poll, peek (consumer); 1 custom + 8 random scenarios, 2 threads × 3 ops | PASS | TIMEOUT (150 s, in scenario 9 of 9) | TIMEOUT (150 s, in scenario 6 of 9) | NO-FINDING (partial) |
| io.rsocket.core.ResolvingOperatorTest | io.rsocket.core.ResolvingOperator | observe, resolve (source), connect, invalidate, dispose, valueIfResolved, isDisposed; 8 random scenarios | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `UnboundedProcessor` completes the subscriber while a frame sent before the completion is discarded — BUG-JMM-WEAK
- Test: `tests/FindingUnboundedProcessorLostFrameTest.kt`, log: `out/logs/FindingUnboundedProcessorLostFrameTest.jmm.log`
  (sc: `….sc.log` PASS, classic: `….classic.log` PASS, 5,000 invocations each);
  explanation `explanations/F1.md`, story `stories/F1.json`.
- Scenario and results (`emit` = `tryEmitNormal`, the same code as `onNext`; `complete` = `onComplete`):

  | Thread 1 | Thread 2 |
  |---|---|
  | emit(1): true | |
  | requestOne(): void | emit(2): true |
  | | complete(): void |
  | received(): 1,complete | |

  Every sequential order gives `received() = "1,"`: one frame was requested, frame 2 stays buffered for the next
  request, and the completion waits behind it. Observed: `onComplete` after frame 1, and frame 2 released
  (discarded) by `clearAndFinalize`.
- Explanation: `done` is a plain field (`UnboundedProcessor.java:58`). `onComplete` writes it plainly (line 302)
  and then CASes `state` to TERMINATED (`markTerminatedOrFinalized`, lines 304/909); before that, `onNext(2)` CASed
  the queue's volatile producer index 2→4 (`BaseMpscLinkedArrayQueue.java:276`, via `compareAndSwapLong`, line 67)
  and CASed `state` (lines 185/844). The draining subscriber thread, its demand used up, reads `done` plainly
  (line 378), then the volatile producer index in `q.isEmpty()` (`BaseMpscLinkedArrayQueue.java:228`), then
  `state` (volatile, line 410). In the failing execution graph the `done` read (T0:174, Plain) reads `true` from
  T1:81 (the write at line 302), the producer-index read (T0:178, Volatile) reads 2 from the initial offer (T0:55)
  although T1:54 wrote 4, and the `state` read (T0:184) reads the TERMINATED value of T1:88 (line 909). With
  `done && empty && terminated`, `checkTerminated` clears the queue (releasing frame 2) and calls `onComplete`
  (lines 422-440). The pattern is a plain load reordered after later volatile (acquire) loads: no happens-before
  edge orders the plain read before the producer-index read, so the read of `done` may observe a write that is
  "newer" than what the following volatile reads see. The code comment at lines 375-377 ("done has to be read
  before queue.isEmpty to ensure there was no racing") states exactly the order that a plain read does not give.
  The same reads appear in the unbounded-demand loop (lines 345-358, `pq.poll`/`q.poll`), where `tryEmitFinal`
  (`last`/`done` plain, lines 216-217) would deliver the final frame and lose a frame sent before it.
- Contract: "The implementation keeps the order of signals." (`UnboundedProcessor.java:43`); a Processor must not
  complete its subscriber before the `onNext` signals that preceded `onComplete`. rsocket-core relies on it: frames
  go in with `tryEmitNormal` (`ResumableDuplexConnection.java:177`) and the queue is closed with `onComplete()`
  (line 244) or `tryEmitFinal(errorFrame)` (line 198, `DuplexConnection.sendErrorAndClose`: "Send an error frame and
  after it is successfully sent, close the connection").
- herd7: `herd/UnboundedProcessorLostFrame.java.litmus` JAM21 **Sometimes**; with `done` volatile
  (`herd/UnboundedProcessorLostFrameVolatileDone.java.litmus`) **Never**; AArch64 as HotSpot emits it
  (`LDR` of `done` before `LDAR`s; producer `CASAL` / `LDAXR…STLXR`): `herd/UnboundedProcessorLostFrame-casal.litmus`
  **Sometimes**, `herd/UnboundedProcessorLostFrame-llsc.litmus` **Sometimes**; x86-TSO
  (`herd/UnboundedProcessorLostFrame.x86-litmus`, `herd7 -model x86tso-mixed.cat`) **Never**.
- Hardware: not store buffering, so no jcstress run. x86 keeps loads in order (herd: Never); on x86 the outcome
  would need C2 to schedule the plain load of `done` after the volatile loads (allowed by the JMM: a normal load
  may move after a volatile load), not shown. Arm allows it for the instructions HotSpot emits.
- Upstream: not found. `master` (last push 2025-02-10) has a byte-identical `UnboundedProcessor.java`; no issue or
  PR mentions it (searched "UnboundedProcessor": PR #1106 "fixes memleak in UnboundedProcessor", #1028, #990, #986
  fix other races). Upstream's jcstress test (`rsocket-core/src/jcstress/.../UnboundedProcessorStressTest.java`)
  puts `onNext` and `onComplete` in different actors, and runs on x86 anyway.
- Confidence: high that the JMM, JAM21 and the Arm model allow it (checker, two herd models, the fix flips JAM21 to
  Never); medium that it is observable in practice (Arm hardware or JIT scheduling; never observed). Fix: make
  `done` volatile (or read it with acquire semantics).

### F2. A normal frame overtakes a prioritized frame that the same thread emitted before it — BUG-SC
- Test: `tests/FindingUnboundedProcessorPriorityOrderTest.kt`, logs: `out/logs/FindingUnboundedProcessorPriorityOrderTest.{classic,sc,jmm}.log`
  (all FAIL with the same result); explanation `explanations/F2.md`, story `stories/F2.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | emit(1): true | |
  | requestAll(): void | emitPrioritized(2): true |
  | | emit(3): true |
  | received(): 1,3,2, | |

  Sequential orders give `1,2,3,` or `2,1,3,`; never a prioritized frame after a normal frame emitted later.
- Explanation: the drain loop polls the priority queue and, only if it is empty, the normal queue
  (`UnboundedProcessor.java:350-356`), two separate steps. The classic trace: the draining thread finds `pq`
  empty (line 350); the producer's `tryEmitPrioritized(2)` offers to `pq` (line 143) and, seeing the WIP counter
  in use, returns (lines 149, 162-163); `tryEmitNormal(3)` offers to `q` (line 179) and returns (lines 185,
  198-199); the drainer's `q.poll()` (line 354) takes 3 and delivers it (line 369); frame 2 follows in the next
  round. Plain interleaving, no relaxed memory involved.
- Contract: "The implementation keeps the order of signals." (`UnboundedProcessor.java:43`); the priority queue was
  added so that stream-0 frames "SHOULD be delivered as soon as possible" (rsocket-java PR #718 "Provides
  Prioritised delivering of Zero Streams Frames"). `BaseDuplexConnection.sendFrame` routes every stream-0 frame to
  `tryEmitPrioritized` and every other frame to `tryEmitNormal` (`BaseDuplexConnection.java:30-36`).
  `DuplexConnection.sendFrame` itself promises no ordering ("can be safely executed from multiple threads").
- Hardware: not needed (plain interleaving; classic finds it in 7.7 s).
- Upstream: not found; `master` identical.
- Confidence: high that it happens; low to medium that the maintainers treat it as a contract violation (the order
  between a prioritized and a later normal frame is not specified beyond "keeps the order of signals"; the race
  needs the drainer to be busy between its two polls, so a lone SETUP frame at connection start is not affected).

## Tool gaps and limitations met
- No crash and no false failure. The event-structure checker is slow on this code: scenarios in which the drainer
  polls a slot that the producer is filling (the `MpscUnboundedArrayQueue.poll` spin at
  `BaseMpscLinkedArrayQueue.java:301-308`) timed out at 120 s under `sc` and `jmm` (UnboundedProcessorFinalFrameTest,
  first attempt) or needed 337 s for 10,000 executions under `jmm` without exhausting them; the bounded-demand
  scenario of F1 (no spin, `isEmpty()` instead of `poll()`) runs in 35 s. The embedded queue test with 3 operations
  per thread and chunk size 2 (resizes) timed out under both `sc` and `jmm` after 150 s.
- Netty's `ByteBuf` constructor calls `Unsafe.storeFence()` (`PlatformDependent0.safeConstructPutInt`), which the
  checker does not model; it only orders the constructor's own stores of fresh frames and plays no part in F1/F2.

## Notes
- First attempt (logs `out/logs/UnboundedProcessorFinalFrameTest.first-attempt.{jmm,sc,classic}.log`, written under
  the class name `FindingUnboundedProcessorLostFrameTest`): the scenario that is now `UnboundedProcessorFinalFrameTest`,
  with a recorder that built its log by string concatenation; `jmm` and `sc` TIMEOUT at 120 s, `classic` PASS
  (10,000 invocations). The class was renamed, the recorder switched to an `int[]` log, and the cheaper
  bounded-demand scenario became the finding test. The re-run of `UnboundedProcessorFinalFrameTest` under `jmm`
  passed 10,000 executions without exhausting the space: by code reading the F1 race applies to it as well
  (lines 348-358 with `tryEmitFinal`), but the checker did not reach it within the budget — not evidence either way.
- `out/logs/UnboundedProcessorPriorityTest.before-rename.classic.log`: the classic FAIL of F2 under the class's
  first name, before it was renamed to `FindingUnboundedProcessorPriorityOrderTest` (same scenario, same result).
- `jmm` PASS without `sc`/`classic` (UnboundedProcessorTest, ResolvingOperatorTest): the relaxed model explores a
  superset of the SC executions, so these are NO-FINDING.
- The embedded JCTools copy and the first run: `MpscUnboundedArrayQueue` here has the same access modes in `offer`,
  `poll`, `resize` as JCTools 4.0.7 (first run: `MpscUnboundedArrayQueueTest` NO-FINDING); only `isEmpty()` differs
  (`lvConsumerIndex() == lvProducerIndex()` instead of `(c - p) / 2 == 0`). The first run's JCTools findings do not
  apply to this queue: F01 (`MpscArrayQueue.offer` reports full) needs a bounded queue (`availableInQueue` is
  `Integer.MAX_VALUE` here) and F02-style peek validation (MpmcArrayQueue) does not exist in an MPSC queue. The
  checkers ran 5 (`jmm`) / 8 (`sc`) of 9 scenarios without a failure before the timeout, and `classic` passed all.
- Hunt budget: 14 script calls (1 fetch, 3 compiles, 10 runs), no jcstress.
- Kotlin deprecation warnings (`onComplete`, `onNext` are `@Deprecated` in `UnboundedProcessor`) are expected:
  `UnboundedProcessor` is a `CoreSubscriber`, and these are the calls an upstream publisher makes; rsocket-core calls
  `onComplete()` itself (`ResumableDuplexConnection.java:244, 265`).
