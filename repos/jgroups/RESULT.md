# belaban/JGroups — org.jgroups:jgroups:5.5.8.Final

JDK 17 (the class files are version 61).

## Scope
JGroups' `org.jgroups.util` is almost entirely lock-based: `Table`, `FixedBuffer`, `DynamicBuffer`, `RequestTable`,
`Credit`, `CreditMap`, `AckTable`, `Promise`, `CondVar` take a `ReentrantLock` in every mutator, and the only
`VarHandle`s in the jar are the byte-array views in `Util` (no `lazySet`/`setRelease`/`Unsafe` anywhere, grep of
`sources/`). The few classes built from atomics, which §3a puts first, were chosen:

- `org.jgroups.util.ConcurrentBlockingRingBuffer` (new in 5.5.0, JGRP-2900): the MPSC queue of
  `TransferQueueBundler` and `PerDestinationBundler` (default `use_ringbuffer=true`, `BaseBundler.java:72`) and of
  `ReliableMulticast.become_server_queue`. Built from `AtomicInteger size/wi`, an `AtomicReferenceArray` and a
  consumer-only plain `ri`. Contract: "MPSC queue" (line 16); "Note that this class is designed for a single consumer
  and has undefined behavior if multiple consumers are used." (line 29) — `poll`/`drainTo` are bound to one
  non-parallel group, `offer` runs on any thread (and, in a second class, on a single producer thread).
- `org.jgroups.util.ConcurrentLinkedBlockingQueue` (the `use_ringbuffer=false` alternative): a `ConcurrentLinkedQueue`
  with an `AtomicInteger` capacity counter. Contract: "Designed for multiple producers, but only a single consumer."
  (lines 17–18). Same operation groups.
- `org.jgroups.util.Table` (the brief's first starting point): the message store of `NAKACK2` and `UNICAST3`, which
  are the protocols of the default `udp.xml`. Lock-based, so `jmm` cannot differ from `sc`; tested for plain
  interleaving bugs. The unlocked statistics getters (`size()`, documented "an appromximation of the number of
  elements", `isEmpty()`, `getHighestDelivered()`) were left out; `max_compaction_time=0` keeps `System.nanoTime()` out
  of `purge`.

All instances are non-blocking (`block_on_empty=block_on_full=false`), capacity 2; `size()`, `isEmpty()` and `peek()`
(which always returns `null` in the ring buffer) are left out.
Left out: `RingBuffer`, `RingBufferSeqno*`, `SizeBoundedQueue` (no longer in 5.5.8); `FixedBuffer`/`DynamicBuffer`
(lock-based like `Table`, budget); `FastArray` and `BoundedList` (documented "unsynchronized" / "not synchronized");
`Average`/`AverageMinMax` (documented approximate); `ProcessingQueue` (unused by the library); `MaxOneThreadPerSender`,
`Credit`, `CondVar`, `Promise`, bundlers and protocols (need a transport, thread pools, timed waits).
No JCTools/Agrona/CLHM copy is bundled, so no first-run finding applies.

## Results
Random scenarios: 8 × 1000 executions, 2 threads × 3 operations, 2 before, 2 after (Table: 2 before, 1 after;
`TableSmallTest`: 3 × 300, 2 × 2, 1 before, 1 after). `hunt-run-class` with a 120 s timeout per checker.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingRingBufferLostOfferTest | org.jgroups.util.ConcurrentBlockingRingBuffer | custom scenario: offer / poll (consumer) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ConcurrentBlockingRingBufferTest | org.jgroups.util.ConcurrentBlockingRingBuffer | offer (any thread), poll, drainTo (consumer) | FAIL | FAIL | FAIL | BY-DESIGN (F2) |
| ConcurrentBlockingRingBufferSpscTest | org.jgroups.util.ConcurrentBlockingRingBuffer | offer (producer), poll, drainTo (consumer) | FAIL | FAIL | FAIL | BY-DESIGN (F2) |
| ConcurrentLinkedBlockingQueueTest | org.jgroups.util.ConcurrentLinkedBlockingQueue | offer (any thread), poll, drainTo (consumer) | FAIL | FAIL | FAIL | BY-DESIGN (F3) |
| TableTest | org.jgroups.util.Table | add, get, remove, removeMany, purge, getHighestDeliverable, getDigest | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| TableSmallTest | org.jgroups.util.Table | same, smaller scenarios | PASS | TIMEOUT | TIMEOUT | NO-FINDING |

No `jmm`-only failure: every `jmm` failure above fails `sc` and `classic` with the same results.

## Findings

### F1. `ConcurrentBlockingRingBuffer.poll` on a full buffer erases the element of a concurrent `offer` that returned `true`, and the buffer stays wedged — BUG-SC
- Test: `tests/FindingRingBufferLostOfferTest.kt`; logs: `out/logs/FindingRingBufferLostOfferTest.{classic,sc,jmm}.log`
  (all three FAIL with the same results); explanation `explanations/F1.md`, story `stories/F1.json`.
- Scenario and results (capacity 2):

  | Thread 1 (consumer) | Thread 2 (producer) |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | poll(): 1 | offer(3): true |
  | poll(): 2 | |
  | poll(): null | |
  | offer(4): true | |
  | poll(): null | |
  | offer(5): false | |

  `offer(3): true` means it found room, so it came after the `poll`; then the buffer holds 2 and 3 and the next polls
  return 2 and 3. Instead 3 is gone, `poll` never returns an element again (4 is in the buffer), and `offer(5)`
  reports a full buffer that holds one element.
- Explanation (interleaving from the `classic` trace): `poll` reads `array.get(ri)` (`ConcurrentBlockingRingBuffer.java:148`),
  gives the slot back with `size.getAndUpdate(DECR)` (line 151) and only then clears it with `array.set(ri, null)`
  (line 156) and advances `ri` (line 157). On a full buffer `wi == ri`. Thread 2's `offer` runs between lines 151 and
  156: `size.getAndUpdate(INCR)` returns 1 < 2 (lines 117–118), `wi.getAndUpdate(INCR_INDEX)` returns slot 0 (line 119),
  `array.set(0, 3)` (line 120), `true`. Line 156 then erases the 3. From then on `size` counts one element more than
  the buffer holds, and the erased slot is the last one `wi` will hand out: the consumer waits at it while producers
  fill the other slots until `size == capacity`, so the buffer never delivers or accepts again (lines 148–150 return
  `null`, line 125 returns `false`; `drainTo` breaks on the same null slot, line 179). All accesses are volatile/CAS
  (`AtomicInteger`, `AtomicReferenceArray`); no memory-model step is involved. `drainTo` uses the safe order: clear
  each slot (line 180), lower `size` after the loop (line 187).
- Contract: class Javadoc, "MPSC queue, based on a ring buffer implementation" (line 16); "A producer tries to
  increment size. If unsuccessful, it drops the message (or blocks). If successful, it increments wi and writes the
  element to array[wi]." (lines 21–22); "The single consumer tries to remove size elements (drainTo() or poll()) ...
  It then decrements size by the number of removed elements (N for drainTo() and 1 for a successful poll())"
  (lines 24–26) — `poll` decrements before it removes. The class implements `java.util.concurrent.BlockingQueue`:
  `offer` "@return true if the element was added to this queue" (jdk17u `BlockingQueue.java:200–210`, copy in
  `upstream/`).
- Impact (read from the code, not run): `TransferQueueBundler` (`bundler_type="transfer-queue"`) creates the buffer
  (`TransferQueueBundler.java:56`), its thread calls `take()` (line 105), which calls `poll()` (line 216); `send` drops
  a message when `offer` fails (lines 97–98). After the wedge, `take()` no longer waits (`size` is not 0, line 221) and
  every later message is dropped. `PerDestinationBundler` with `use_single_sender_thread=false` calls `take()`
  (`PerDestinationBundler.java:225`); `ReliableMulticast.flushBecomeServerQueue` calls `poll()`
  (`ReliableMulticast.java:973`). The default `PerDestinationBundler` with one sender thread only calls `drainTo`
  (lines 147, 238) and is not affected. The race window is a few instructions in `poll`, open on every `poll` of a
  full buffer (capacity 16384 by default, `BaseBundler.java:64`), i.e. under overload.
- Hardware: not applicable (plain interleaving; no jcstress run).
- Upstream: the same `poll()` is on the `5.5.x` branch and on `master` (fetched 2026-12-08, `upstream/`). The JIRA
  search (JQL `project=JGRP AND text~"ConcurrentBlockingRingBuffer"`) finds only feature work (JGRP-2900, 2913, 2924,
  2927, 2928); JGRP-3008 ("PerDestinationBundler spinning on removal of node", fixed in 5.5.6) has a different cause.
  Not found.
- Confidence: high that the loss and the wedge happen (plain interleaving, full `classic` trace, all three checkers);
  medium on how often it hits production (short window, non-default bundler configurations).

### F2. `ConcurrentBlockingRingBuffer`: `poll` sees "empty" during a concurrent `offer`, `offer` sees "full" during a concurrent `drainTo` — BY-DESIGN
- Tests: `ConcurrentBlockingRingBufferTest` and `ConcurrentBlockingRingBufferSpscTest` in `tests/RingBufferQueuesTest.kt`
  (all three checkers FAIL with the same results). The random scenarios stopped at these shapes before reaching F1.
- MPSC: T1 `offer(5): true`, `poll(): null` ‖ T2 `offer(5): true`. T2 claimed `size` and slot 0 (lines 117–119) but
  had not written it; T1's offer got slot 1; T1's `poll` reads slot 0 = `null` (lines 148–150). Documented: "P1 woke up
  the consumer, but the consumer saw array[1]=null, array[2]=null, array[3]=el3 (written by P3). The consumer
  therefore returns on the first element because it is null" (lines 31–37).
- SPSC: init `offer(5): true`; T1 `drainTo(): [5]` ‖ T2 `offer(5): true`, `offer(5): false`. `drainTo` clears its
  slot (line 180) but lowers `size` only after its loop (line 187), so the second offer sees a full buffer. A "false
  means full" answer during a concurrent `drainTo`; no exactness is documented (addendum B4). This order is the one
  that keeps `drainTo` free of the F1 loss.

### F3. `ConcurrentLinkedBlockingQueue` is not linearizable — BY-DESIGN
- Test: `ConcurrentLinkedBlockingQueueTest` in `tests/RingBufferQueuesTest.kt`. `sc`/`jmm`: init `offer(6)`, `offer(5)`;
  T1 `drainTo(): [6, 5, 6]` ‖ T2 `offer(6): true` — a capacity-2 queue drains three elements, because `drainTo`
  (`ConcurrentLinkedBlockingQueue.java:150–165`) is a loop of `poll()`. `classic`: init `offer(5)`; T1 `offer(5): false`,
  `poll(): 5`, `offer(6): true` ‖ T2 `offer(5): true`; after `drainTo(): [6, 5]` — `offer` raises `size` (line 81) before
  `ConcurrentLinkedQueue.offer` links the node (line 83), so T1 is told "full" by a reservation whose element is then
  queued behind a later one. No element is lost.
- Contract: the class Javadoc promises nothing beyond "Designed for multiple producers, but only a single consumer."
  (lines 16–19). The `BlockingQueue` Javadoc says "All queuing methods achieve their effects atomically"
  (jdk17u `BlockingQueue.java:107–108`), but JDK 17's own `LinkedTransferQueue.drainTo` is the same `poll()` loop
  (jdk17u `LinkedTransferQueue.java:1308–1316`), and "false means full" has no documented exactness. Classified
  BY-DESIGN, confidence medium; no effect on a bundler.

## Tool gaps and limitations met
- `Table` (every operation under a `ReentrantLock`) is too slow for the event-structure checker: `sc` and `jmm`
  TIMEOUT at 120 s with 8 × 1000 and again with 3 × 300 random executions (2–3 operations per thread; the logs show
  scenarios 2/8 and 3/3 reached). Known shape (addendum B3). `classic` passed both configurations. Since every shared
  access of `Table`'s tested operations happens under the lock, `jmm` could not differ from `sc` here.
- `[WARN] Failed to get object field offset for field arg$1` in every ring-buffer and queue log: the capacity captured
  by the `INCR`/`INCR_INDEX` lambdas (`ConcurrentBlockingRingBuffer.java:69–70`). No effect on the results.

## Notes
- 9 `hunt-*` calls: 1 fetch, 2 compiles, 6 `hunt-run-class`. No herd or jcstress (no relaxed-memory candidate).
- `Util`'s static initializer (resource bundle, IP stack detection) is triggered before the checker starts
  (`warmUp()` in `TableTest.kt`), so it does not run inside the analysed scenario.
- `upstream/` holds the GET-fetched copies used for the upstream check (ring buffer on `5.5.x` and `master`; JDK 17
  `BlockingQueue` and `LinkedTransferQueue`).
