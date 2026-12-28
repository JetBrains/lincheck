# puniverse/quasar — co.paralleluniverse:quasar-core:0.8.0

Scouting pass (the brief's "Scout mode"): 10 of the 12 allowed `hunt-*` calls were used
(1 fetch, 1 compile, 8 `hunt-run-class`). Every entry under "Findings" is a *candidate* for the lead to re-verify.
JDK 17.

## Scope
Quasar's channels sit on the lock-free queues of `co.paralleluniverse.strands.queues`;
`Channels.newChannel` (Channels.java:115–138) picks the queue from `bufferSize`, `policy`, `singleProducer`
and `singleConsumer`.
Release 0.8.0 replaced `sun.misc.Unsafe` by `VarHandle` (upstream commit a477a0eb6a, 2018-10-31, "Unsafe -> VarHandle")
and turned the `putOrdered*` calls of these queues — release stores — into `setOpaque`, which is weaker
(the sources contain no `setRelease`; the old calls are still there as comments). Four structures were chosen:

- `SingleConsumerArrayObjectQueue` (bounded channel, one consumer; Channels.java:134):
  `head` is advanced with `setOpaque`, the consumed slot is cleared with a plain store.
- `CircularObjectBuffer` (`DISPLACE` "ticker" channels; Channels.java:132): the slot is stored with `setOpaque` and
  read with a plain load that a later volatile read validates; tested in single- and in multi-producer mode.
- `ArrayQueue` (bounded channel with several consumers; Channels.java:136):
  plain index caches `cachedHead` / `cachedTail` shared by all producers / all consumers.
- `SingleConsumerLinkedArrayObjectQueue` (unbounded channels; Channels.java:126):
  `setOpaque` of head/next/prev, plain reads and writes of consumed slots — a coverage run, no suspicion.

Threading contracts: the queue classes have no Javadoc. The roles are taken from the class names and from the Javadoc of
`Channels.newChannel` (Channels.java:111–112): "@param singleProducer whether the channel will be used by a single
producer strand", "@param singleConsumer whether the channel will be used by a single consumer strand".
Consumer-side operations of the single-consumer queues are bound to a non-parallel group,
and so is `enq` of the single-producer buffer.

Left out: `BoxQueue` (one volatile field and CAS);
`SingleConsumerLinkedObjectQueue` (not instantiated by quasar-core; by reading, its opaque `head` stores are ordered
through the `tail` CAS);
the primitive variants of the tested queues (same code paths, see Notes);
`size()`, `isEmpty()`, `snapshot()`, the queue iterators and `del` (undocumented helpers);
`co.paralleluniverse.concurrent.util` (`SingleConsumerNonblockingProducerQueue` with `OwnedSynchronizer2`: volatile/CAS
only and a blocking `take`; the skip-list copies: budget);
`strands.concurrent`, channels, selectors and `Fiber` (need the strand runtime).

## Results
Custom scenarios only (`iterations(0)`, up to 10 000 executions; 30 000 for `ArrayQueueStaleSlotCap2Test`),
except `LinkedArrayQueueTest`: 8 random scenarios (2 threads × 2 operations, 1 before, 1 after, 1000 executions each)
plus one custom scenario. Timeout 180 s; every run finished in under 8 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ScArrayClearVsEnqTest | co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue | enq, poll, hasNext (custom scenario) | not run | PASS | FAIL | BUG-JMM-WEAK candidate (F1) |
| CircularBufferSeqlockTest | co.paralleluniverse.strands.queues.CircularObjectBuffer (single producer) | enq, poll (custom scenario) | not run | PASS | FAIL | BUG-JMM-WEAK candidate (F2) |
| ScArrayHeadSbTest | co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue | enq, poll (custom scenario) | not run | PASS | FAIL | BUG-JMM-SB candidate (F3) |
| CircularBufferTwoProducersTest | co.paralleluniverse.strands.queues.CircularObjectBuffer (multi producer) | enq, poll (custom scenario) | FAIL | FAIL | FAIL | BUG-SC candidate (F4) |
| ArrayQueueStaleSlotTest | co.paralleluniverse.strands.queues.ArrayQueue (capacity 1) | enq, poll (custom scenario, 3 threads) | FAIL | FAIL | FAIL | BUG-SC candidate (F5) |
| ArrayQueueStaleSlotCap2Test | co.paralleluniverse.strands.queues.ArrayQueue (capacity 2) | enq, poll (custom scenario, 3 threads) | FAIL | FAIL | FAIL | BUG-SC candidate (F5) |
| ArrayQueueCachedIndexTest | co.paralleluniverse.strands.queues.ArrayQueue (capacity 2) | enq, poll (custom scenario) | FAIL | FAIL | FAIL | BUG-SC candidate (F6) |
| LinkedArrayQueueTest | co.paralleluniverse.strands.queues.SingleConsumerLinkedArrayObjectQueue | enq, poll (random + custom) | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `SingleConsumerArrayObjectQueue`: an enqueued element is invisible to the consumer after `setOpaque` replaced `putOrderedLong` — BUG-JMM-WEAK (candidate)
- Test: `tests/ScArrayClearVsEnqTest.kt` (capacity 2), log: `out/logs/ScArrayClearVsEnqTest.jmm.log`;
  `sc` PASS (`out/logs/ScArrayClearVsEnqTest.sc.log`), `classic` not run.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | enq(1): true | |
  | enq(2): true | |
  | poll(): 1 | enq(3): true |
  | poll(): 2 | |
  | hasNext(): false | |

  `enq(3)` succeeded and nobody removed 3, yet `hasNext()` — the volatile read of the head slot that `poll()`
  starts with — reports an empty queue after both threads have finished.
- Explanation (event ids are those of the execution graph in the log):
  - consumer, `deq`: `clearValue(index)` is the plain store `array[index] = null`
    (SingleConsumerArrayObjectQueue.java:65; `T0:72 Write Plain Object[]#5[0] write=null`),
    then `orderedSetHead(head + 1)` is `HEAD.setOpaque(this, value)`
    (SingleConsumerArrayQueue.java:85 and :259; `T0:77 Write Opaque …head write=1`);
  - producer, `preEnq`: the volatile read of `head` (SingleConsumerArrayQueue.java:72) sees the new head
    (`T1:10 … head read=1, rf: T0:77`), the CAS of `tail` succeeds (:75), and `volatileSet`, i.e.
    `ARRAY.setVolatile`, stores into the slot just freed
    (SingleConsumerArrayObjectQueue.java:48 and :76; `T1:22 Write Volatile Object[]#5[0] write=Integer#9(3)`);
  - consumer, after joining the producer: `hasNext()` → `ARRAY.getVolatile` of that slot
    (SingleConsumerArrayQueue.java:92–93, SingleConsumerArrayObjectQueue.java:54 and :84)
    returns `null`, taken from its own plain store (`T0:124 … read=null, rf: T0:72`).

  The producer's store is ordered after the consumer's `null` only through `head`.
  An opaque store that another thread reads creates no happens-before edge and does not order the writer's *earlier*
  plain store before it (`VarHandle.setOpaque`: "in program order, but with no assurance of memory ordering effects
  with respect to other threads"), so the two stores to the slot are unordered and a later read may return either.
  On hardware it is the "S" shape: the consumer's two stores become visible in the opposite order, the producer acts on
  the new head, and the consumer's `null` lands on top of the element.
  Until 0.7.10 the head store was `UNSAFE.putOrderedLong(this, headOffset, value)` (same line 259, now a comment), a
  release store (`VarHandle.setRelease`: "ensures that prior loads and stores are not reordered after this access"),
  which does order the `null` before it. The slot was cleared with a plain store in 0.7.10 as well.
- Cross-checks with herd7 (no JVM):
  - JAM21, `herd/ScArrayClearVsEnq.java.litmus` (the accesses above plus a volatile flag that tells the consumer the
    producer is done): **Sometimes**; the same with `setRelease` for the head (`ScArrayClearVsEnqRelease`): **Never**.
  - Arm, `herd/ScArrayClearVsEnq-c2.litmus` (`STR slot; LDAR head; STR head ‖ LDAR head; CASAL tail; STLR slot`):
    **Sometimes**; with the 0.7.x head store (`DMB ISH; STR`, `ScArrayClearVsEnq-c2-putOrdered.litmus`): **Never**.
  - Caveat: the two-line form that observes the *final value* of the slot instead of a later read
    (`ScArrayClearVsEnqFinalState.java.litmus`) is **Never** under JAM21 — and so is the same test with a *plain*
    head store (`ScArrayClearVsEnqFinalStatePlain`), an outcome the Arm model allows for two plain stores.
    `jam21.cat` makes the order of final writes part of the relation its volatile "push" order must extend;
    the read-observed form is the one that corresponds to the test.
- Consequence (from the code, not run): the slot keeps `null` while `tail - head` is 1, so `pk()` returns -1 on every
  call (SingleConsumerArrayQueue.java:99–100) and nothing is delivered any more; once the other slots are filled,
  `preEnq` returns -1 for ever (:72–73). The bounded channel stops in both directions.
- Contract: user manual (`docs/index.md`, upstream master): "Channels are queues used to pass messages between
  strands"; "the `tryReceive` method receives a message if one is available, or returns immediately, without blocking,
  if not".
- Hardware: cannot happen on x86 (TSO keeps a thread's stores in order). It needs a weakly ordered CPU and
  C2-compiled code: C2 emits no barrier for an opaque store (openjdk/jdk17u `barrierSetC2.cpp:226` inserts
  `MemBarRelease` only `if (is_volatile || is_release)`; `library_call.cpp:2245` maps Opaque to `MO_RELAXED`),
  whereas the Java body of `Unsafe.putLongOpaque`, used where the intrinsic is not, is `putLongVolatile`
  (`Unsafe.java:2363`). Nothing was run on hardware.
- Upstream: not found in the issue tracker (searched: ArrayQueue, setOpaque, putOrdered, VarHandle, lost message,
  ARM, aarch64); `master` is identical to 0.8.0 for both files; last commit on `master` 2018-11-03.
- Verified: `jmm` FAIL with `sc` PASS; execution explained from the source lines; JAM21 and Arm verdicts for the new
  and the old head store; the upstream commit that changed the access mode.
  Not verified: `classic` (not run); any hardware run; the wedged-queue consequence (read from the code).
- Confidence: high that the relaxed model, JAM21 and the Arm architecture allow it and that it is a regression of the
  VarHandle port; low to medium that it is seen in practice (a producer has to complete a CAS and a store while two
  stores of the consumer are visible out of order). An ARM run with jcstress would raise it.

### F2. `CircularObjectBuffer`: the consumer receives one element twice (slot read validated without a fence) — BUG-JMM-WEAK (candidate)
- Test: `tests/CircularBufferSeqlockTest.kt` (capacity 1, `singleProducer = true`),
  log: `out/logs/CircularBufferSeqlockTest.jmm.log`; `sc` PASS, `classic` not run.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | enq(1): true | |
  | poll(): 2 | enq(2): true |
  | poll(): 2 | |

  Sequentially the two polls return (1, 2) or (2, null); 2 was enqueued once.
- Explanation:
  - producer, `enq` (CircularObjectBuffer.java:33–35): `preEnq()` bumps the volatile `tail`
    (`tail++`, CircularBuffer.java:65; `T1:11 Write Volatile …tail write=2`), `orderedSet` stores the slot with
    `ARRAY.setOpaque` (CircularObjectBuffer.java:66; `T1:18 Write Opaque Object[]#4[0] write=Integer#7(2)`),
    `postEnq()` bumps the volatile `lastWritten` (CircularBuffer.java:76);
  - consumer, `poll0` (CircularBuffer.java:125–131): waits for `lastWritten > head` (volatile read, :125), copies the
    slot with a plain array load (`grabValue`, CircularObjectBuffer.java:49;
    `T0:58 Read^rsp Plain Object[]#4[0] read=Integer#7(2), rf: T1:18`) and only then validates it:
    `oldest = tail - capacity` (volatile read, :128; `T0:63 … tail read=1, rf: T0:12`, the initial `enq`),
    `if (head >= oldest) { head++; return; }`.

  This is a sequence-lock read without a fence: the data is loaded first, the version (`tail`) afterwards, and nothing
  orders a plain load before a later volatile load. The consumer takes the slot's new content together with the old
  `tail`, accepts it as element 0 and advances `head` to 1, where the same element is read again.
  (`StampedLock.validate` issues `U.loadFence()` before its re-read, jdk17u StampedLock.java:639.)
- Cross-checks with herd7: JAM21 `herd/CircularSeqlock.java.litmus`: **Sometimes**, and still Sometimes with a release
  store for the slot (`CircularSeqlockRelease`) — so this one is *not* a regression of the VarHandle port.
  Arm `herd/CircularSeqlock-c2.litmus` (`STLR tail; STR slot; STLR lastWritten ‖ LDAR lastWritten; LDR slot; LDAR tail`):
  **Sometimes**; with the 0.7.x slot store (`DMB ISH; STR`): Sometimes (the consumer's two loads are unordered).
- Contract: Javadoc of `Channels.newTickerConsumerFor` (Channels.java:455–456) and of `TickerChannelConsumer`:
  "Each ticker consumer will yield monotonic messages, namely no message will be received more than once, and the
  messages will be received in the order they're sent, but if the consumer is too slow, messages could be lost."
  The test polls the built-in consumer (`CircularBuffer.poll` → `Consumer.poll` → `poll0`);
  `TickerChannelConsumer` calls the same `poll0` (TickerChannelConsumer.java:92).
- Hardware: not on x86 (loads are not reordered there; the JIT would have to move the plain load below the volatile
  one). The Arm model allows it (above). Nothing was run on hardware.
- Upstream: not found (searched: CircularBuffer, CircularObjectBuffer, DISPLACE, ticker, twice, duplicate message).
- Verified: `jmm` FAIL with `sc` PASS; execution explained from the source; JAM21 and Arm verdicts; contract quoted.
  Not verified: `classic`; capacities above 1 (by reading, the consumer returns the element one lap ahead and
  receives it again in its own place); multi-producer mode and `TickerChannelConsumer` views (same `poll0`).
- Confidence: high that the model and the Arm architecture allow it; medium for practice (the producer has to lap the
  consumer exactly between its two loads).

### F3. `SingleConsumerArrayObjectQueue.enq` reports "full" although a completed `poll` has freed a slot — BUG-JMM-SB (candidate)
- Test: `tests/ScArrayHeadSbTest.kt` (capacity 2), log: `out/logs/ScArrayHeadSbTest.jmm.log`;
  `sc` PASS, `classic` not run, jcstress not run (scout mode).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | enq(0): true | |
  | poll(): 0 | enq(1): true |
  | poll(): null | enq(2): false |

  `poll(): null` puts `enq(1)` after the second poll, so at `enq(2)` the queue of capacity 2 held one element.
- Explanation: the consumer stores `head` with `HEAD.setOpaque` (SingleConsumerArrayQueue.java:259;
  `T0:55 Write Opaque …head write=1`) and then, in the next `poll`, reads slot 1 (volatile,
  SingleConsumerArrayObjectQueue.java:84; `T0:71 … read=null, rf: T-1:0`).
  The producer stores slot 1 (volatile, :76; `T1:22`) and then, in the next `enq`, reads `head`
  (volatile, SingleConsumerArrayQueue.java:72; `T1:32 … read=0, rf: T-1:0`) and returns -1 (:73).
  Store buffering: the opaque store is not followed by a StoreLoad barrier, so each thread misses the other's store.
  The 0.7.x `putOrderedLong` has the same shape; the primitive array queues share `preEnq` and `deq`.
- Cross-check: JAM21 `herd/ScArrayHeadSb.java.litmus`: **Sometimes**.
- Contract: user manual: "the `trySend` method sends a message if the channel's buffer has room, or returns
  immediately, without blocking, if not"; `SendPort.trySend` (SendPort.java:76): "Sends a message to the channel if the
  channel has room available." `QueueChannel.send0` turns the `false` into the overflow policy
  (QueueChannel.java:229, :253–256) — `DROP`: "The message will be silently dropped", `THROW`: "The sender will get an
  exception" (Channels.java:68–72) — for a buffer that is not full.
  With `BLOCK` the sender is signalled by the consumer and retries, so only `DROP`, `THROW` and `trySend` can show it.
- Hardware: store buffering is possible on x86 (the opaque store is a plain `mov` in C2 code); not run, no counts.
- Upstream: not found.
- Verified: `jmm` FAIL with `sc` PASS; execution explained from the source; JAM21 verdict; contract quoted.
  Not verified: `classic`; hardware (jcstress is the lead's step).
- Confidence: high that it is allowed; low on severity — the "full" answer is stale for the lifetime of a store-buffer
  entry, and the maintainers may well call it by design.

### F4. `CircularObjectBuffer` with several producers: `poll()` returns `null` and a message is lost without overflow — BUG-SC (candidate)
- Test: `tests/CircularBufferTwoProducersTest.kt` (capacity 2, `singleProducer = false`),
  logs: `out/logs/CircularBufferTwoProducersTest.{classic,sc,jmm}.log` — all three FAIL with the same results.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | enq(1): true | enq(2): true |
  | | poll(): null |
  | poll(): 2 | |
  | poll(): null | |

- Explanation (the interleaving `classic` prints): producer 1 claims position 0 (`casTail(0, 1)`,
  CircularBuffer.java:69) and is pre-empted before `orderedSet`. Producer 2 claims position 1, stores its slot and
  bumps `lastWritten` to 1 (`casLastWritten`, CircularBuffer.java:78–81).
  The consumer passes `hasNext` (tail 2 > head 0); its loop "wait for enq to complete", `while (lastWritten <= head)`
  (:125), falls through because `lastWritten` only *counts* completed enqueues; `grabValue` reads the unwritten slot 0;
  the validation `head >= tail - capacity` passes and `head++` (:128–130).
  `poll()` returns `null`, position 0 is skipped for good, and producer 1's element is never delivered.
- Contract: `OverflowPolicy.DISPLACE` (Channels.java:84): "The oldest message in the queue will be removed to make room
  for the new message" — nothing overflowed here (two messages, capacity 2); the ticker Javadoc quoted in F2 allows
  losses "if the consumer is too slow". `Channels.newChannel(n, OverflowPolicy.DISPLACE)` uses `singleProducer = false`
  (Channels.java:89, :154, :132), so this is the default configuration of a ticker channel.
  From the code, not run: in the same interleaving `TickerChannelConsumer.receive()` returns
  `consumer.getAndClearReadValue()`, i.e. `null` (TickerChannelConsumer.java:92, :136), which `ReceivePort.receive`
  (ReceivePort.java:31) reserves for a closed channel.
- Hardware: a plain interleaving; no relaxed memory involved.
- Upstream: not found.
- Verified: `classic`, `sc` and `jmm` FAIL; interleaving explained from the source; contract quoted.
  Not verified: a reproduction through `Channels`/`TickerChannelConsumer`.
- Confidence: high.

### F5. `ArrayQueue`: an element is delivered to two consumers and a later one is lost — BUG-SC (candidate)
- Tests: `tests/ArrayQueueStaleSlotTest.kt` (capacity 1) and `tests/ArrayQueueStaleSlotCap2Test.kt` (capacity 2, the
  smallest `ArrayQueue` that `Channels` creates); logs `out/logs/ArrayQueueStaleSlot{,Cap2}Test.{classic,sc,jmm}.log` —
  all six runs FAIL.
- Scenario and results, capacity 1 and capacity 2:

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | enq(1): true | | |
  | poll(): 1 | poll(): 1 | enq(2): true |
  | poll(): null | | |

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | enq(1): true | | |
  | enq(2): true | | |
  | poll(): 1 | | |
  | poll(): 2 | poll(): 3 | enq(3): true |
  | | poll(): 2 | enq(4): true |
  | poll(): null | | |

- Explanation (the interleaving `classic` prints for capacity 2): consumer A reads `head` = 1 and the slot (2), wins
  `compareAndSetHead(1, 2)` (ArrayQueue.java:93) and is pre-empted before `cas(slot, v, null)` (:94) — `poll` clears
  the slot only *after* it has advanced `head`. A producer enqueues 3 and then, for 4, wins `compareAndSetTail(3, 4)`
  (:76) and is pre-empted before `set` (:61). Consumer B polls 3; at `head` = 3 the emptiness check passes (tail is 4,
  :86–89), `get` returns the *old* content of the slot, 2 (:92), and `compareAndSetHead(3, 4)` succeeds: 2 is returned
  a second time. The producer then stores 4 into a slot that is already behind `head`:
  `poll()` returns `null` and the next `enq` into that slot overwrites 4.
- Contract: user manual: "Channels are queues used to pass messages between strands"; `ArrayQueue` is what
  `Channels.newChannel` creates for `singleConsumer = false` (Channels.java:135–136).
- Hardware: a plain interleaving.
- Upstream: an earlier bug of this `poll` was fixed in 2014 (commit 2c317beba9, "Fix ArrayQueue bug (MPMC)":
  consumers spinning on a nulled slot); this interleaving is not discussed anywhere I searched; `master` is identical.
- Verified: `classic`, `sc` and `jmm` FAIL for both capacities; interleaving explained from the source.
  Not verified: a reproduction through a multi-consumer channel.
- Confidence: high.

### F6. `ArrayQueue.enq` returns `false` for a queue with a free slot (racy `cachedHead`) — BUG-SC (candidate)
- Test: `tests/ArrayQueueCachedIndexTest.kt` (capacity 2),
  logs: `out/logs/ArrayQueueCachedIndexTest.{classic,sc,jmm}.log` — all three FAIL.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | enq(1): true | |
  | enq(2): true | |
  | enq(3): false | poll(): 1 |
  | | enq(4): false |

- Explanation: `preEnq` (ArrayQueue.java:71–74) is
  `if (cachedHead <= w) { cachedHead = head; if (cachedHead <= w) return -1; }`. `cachedHead` is a plain field shared
  by all producers (:31), and the decision re-reads the *field* instead of the value just loaded.
  `classic`'s interleaving: producer 1 loads `head` = 0 and is pre-empted; thread 2 polls 1, calls `enq(4)`, loads
  `head` = 1, stores `cachedHead = 1` and is pre-empted; producer 1 stores `cachedHead = 0`, reads 0 and returns
  `false` (legal, it overlapped the poll); thread 2 re-reads `cachedHead` = 0 and returns `false` although its own
  `poll` has just freed a slot.
- Contract: as in F3 ("sends a message if the channel's buffer has room").
- Hardware: a plain interleaving.
- Upstream: not found.
- Verified: `classic`, `sc` and `jmm` FAIL; interleaving explained from the source.
  Not verified (from reading only): the mirror image for consumers, `cachedTail` (ArrayQueue.java:86–89), which would
  let `poll()` return `null` for a non-empty queue.
- Confidence: high for the behaviour; low severity (with `BLOCK` the sender retries).

## Tool gaps and limitations met
- No checker gap met: `VarHandle` field and array-element accesses in the modes quasar uses
  (`getVolatile`, `setVolatile`, `setOpaque`, `compareAndSet`) are modelled, and the three relaxed candidates pass `sc`.
- Relaxed model: a plain store has no place in the coherence order when it races with a stronger store to the same
  location (F1's graph lists it under "Additional coherence edges involving plain writes"), so a read that
  happens-after both may return either one. For F1 this coincides with an outcome the Arm model allows.
  By my reading of the checker's `WritesBeforeOrder.kt` (not exercised here) the same rule would also accept an
  outcome no hardware shows: a volatile read of the new value followed by a plain read of the older one.
  F1's test therefore observes with `hasNext()` (one volatile read) instead of `poll()` (volatile read, then plain
  read), so that its only failing execution is the hardware-realizable one.
- JAM21 cross-check: the verdict on a write-write race depends on whether the outcome is observed by a read or as the
  final state (F1, `ScArrayClearVsEnqFinalState*.java.litmus`).
- `hunt-herd` covers JAM21 and the Arm model only; no x86-TSO or POWER model was consulted.
- A PASS log carries no exploration statistics: it cannot be told whether the nine scenarios of
  `LinkedArrayQueueTest` were exhausted within their 1000 executions.

## Notes
- What ran: 10 `hunt-*` calls — 1 `hunt-fetch`, 1 `hunt-compile` (8 files, first attempt), 8 `hunt-run-class`,
  i.e. 19 test runs (8 `jmm`, 7 `sc`, 4 `classic`); `out/summary.txt` lists every verdict line with its log.
  `hunt-herd` on the 11 files in `herd/`, plus throw-away access-mode variants run with `herd7 -model jam21.cat`
  while distilling F1 (not kept). No jcstress. Two calls were left unused.
- Not run: `classic` of the three relaxed candidates (`hunt-run-class` stops once `sc` passes);
  `sc` and `classic` of `LinkedArrayQueueTest`.
- Each candidate's test is already one minimized custom scenario (`iterations(0)`, `minimizeFailedScenario(false)`),
  so no separate `Finding…` classes were written; the `jmm` methods do not assert the failure.
- Every test runs the code paths once before a checker is attached (`warmUp()`), so that class loading and the static
  initialisers (VarHandle lookups; `co.paralleluniverse.common.util.Debug`, which queries the runtime MXBean)
  are not part of the explored executions. No run was made without the warm-up.
- Capacities: `Channels` creates `CircularObjectBuffer` for a `DISPLACE` channel of size 1 (Channels.java:127–132),
  so F2's capacity 1 is a real configuration; it never creates an `ArrayQueue` of capacity 1 (`BoxQueue` is used),
  hence the capacity-2 twin of F5.
- By design, avoided in the tests and not counted: with two producers, `SingleConsumerArrayObjectQueue.poll()` and
  `SingleConsumerLinkedArrayObjectQueue.poll()` return `null` while an earlier producer has claimed its slot or block
  but not yet written or linked it, although a later producer's `enq` has completed
  ("we'll get it next time", SingleConsumerLinkedArrayQueue.java:73). The element is delivered by a later poll and
  the channel signals its receiver after every `enq`. The custom scenarios for these two queues use one producer
  thread; the random scenarios of `LinkedArrayQueueTest` stay inside the first block of ten slots,
  where slots are filled in order.
- From reading, not tested: the primitive queues `SingleConsumerArray{Int,Long,Float,Double}Queue` share `preEnq` and
  `deq` (F3's shape; they do not clear slots, so F1 does not apply);
  `CircularIntBuffer` and its siblings share `preEnq`, `postEnq` and `poll0` (F2 and F4);
  `Fiber.orderedSetState` (Fiber.java:1863) is another `putOrderedObject` that became `setOpaque`.
- `out/upstream/` holds the upstream files used for comparison (the 0.7.10 versions of the two array-queue files and
  `docs/index.md` of `master`). The JDK lines quoted in F1 and F2 were read from openjdk/jdk17u on GitHub.
