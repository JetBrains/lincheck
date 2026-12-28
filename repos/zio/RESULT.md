# zio/zio — dev.zio:zio_2.13:2.1.27

Scouting pass: 12 of 12 `hunt-*` calls used, no jcstress, every finding below is a *candidate* for the lead to re-verify.
JDK 17. Sources read from the sources jar; they are identical to upstream `series/2.x` at commit `4d43bfcd3341`
(2026-11-18) for `RingBuffer`, `BoundedHubPow2`, `BoundedHubArb`, `UnboundedHub` and `internal/Hub`.

## Scope
Three structures of `zio.internal`, the lock-free cores of the public `zio.Queue` and `zio.Hub`,
chosen because they mix volatile accesses with plain and `lazySet` ones (GUIDE §3a, items 1 and 2):

- `RingBuffer` (tested as `RingBufferPow2`, capacity 2, through `MutableConcurrentQueue.bounded(2)`):
  volatile `head`/`tail` (`AtomicLongFieldUpdater`), a plain `Object[]` for the elements,
  an `AtomicLongArray` of sequence numbers written with `lazySet`.
- `BoundedHubPow2` (`Hub.bounded(2)`): a plain `Object[]` for the values, `AtomicIntegerArray`s for the sequence numbers,
  the per-slot subscriber counts and the "sliding" stamps; `seq.lazySet` when a slot is released.
- `UnboundedHub` (`Hub.unbounded`): a linked list whose nodes carry a plain mutable `value`,
  `publisherHead` advanced with `lazySet`.

Threading contract used by the tests: the class comments promise concurrent use without restriction —
`RingBuffer`: "It is thread-safe and can be used in multiple-producer/multiple-consumer (MPMC) setting"
(`RingBuffer.scala:54`); `Hub`: "a concurrent data structure that allows multiple publishers to publish `A` values and
multiple subscribers to poll `A` values with the guarantee that all subscribers will receive all values published to the
hub while they are subscribed" (`internal/Hub.scala:23`). Nothing is said about one `Subscription` being used from
several threads; `zio.Hub` does call `poll`/`pollUpTo` and `unsubscribe` of one subscription from different fibers
(`Hub.scala:271`, `:360`, `:563`, `:256`), which matters for F3.

Left out:
- `size()`, `isEmpty()`, `isFull()` in parallel parts — `MutableConcurrentQueue.size` is documented as approximate
  ("this method can be non-atomic and return the approximate number in a concurrent setting"),
  the hub variants are two separate reads or a list traversal. `RingBuffer.size()` is used only in a post part (F1).
- `UnboundedHub.slide` — never called: `zio.Hub.unbounded` uses the dropping strategy.
- `RingBufferArb`, `BoundedHubArb` — same code as the tested classes (`RingBufferArb` differs only in the index
  computation; `BoundedHubArb` has the lines of F2 and F4 verbatim with `AtomicLongArray`s). Not run.
- `BoundedHubSingle`, `OneElementConcurrentQueue` — volatile accesses only. A test for the first is written, not run.
- `LinkedQueue`, `PartitionedLinkedQueue` (wrappers of `ConcurrentLinkedQueue`), `PartitionedRingBuffer`
  (picks a partition with `ThreadLocalRandom`), `WeakConcurrentBag`/`ConcurrentWeakHashSet` (weak references, GC),
  `OneShot` (blocking `Condition.await`), `Sync` (a `synchronized` wrapper), `UpdateOrderLinkedMap` (immutable),
  `ZScheduler`/`FiberRuntime` (need the running runtime).

## Results
Random tests: 8 random scenarios (2 threads × 2 operations, 1 before, 1 after, up to 1000 executions each)
after the custom scenarios named in the table. Finding tests: one custom scenario, up to 10 000 executions,
scenario minimization off.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| RingBufferTest | zio.internal.RingBufferPow2 | offer, poll, pollUpTo(2); 2 custom scenarios + random | not run | not run | PASS | NO-FINDING |
| FindingRingBufferOfferAllTest | zio.internal.RingBufferPow2 | custom: offerAll ‖ poll, offer; then size, pollUpTo | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| FindingRingBufferOfferAllHangTest | zio.internal.RingBufferPow2 | custom: as above; then offer | FAIL (hung) | not run | not run | BUG-SC candidate (F1, consequence) |
| FindingRingBufferOfferAllFullTest | zio.internal.RingBufferPow2 | custom: offerAll ‖ poll, offer on a half-full queue | not run | not run | not run | not run (mild form of F1) |
| BoundedHubTest | zio.internal.BoundedHubPow2 | publish, poll of 2 subscriptions, unsubscribe; 2 custom scenarios + random | not run | not run | PASS | NO-FINDING |
| FindingBoundedHubSlidePollTest | zio.internal.BoundedHubPow2 | custom: slide ‖ poll | not run | PASS | FAIL | BUG-JMM-WEAK candidate (F2) |
| FindingBoundedHubSlidePollUpToTest | zio.internal.BoundedHubPow2 | custom: slide ‖ pollUpTo(2) | FAIL | FAIL | FAIL | WRONG-TEST for sc/classic (BY-DESIGN result `[1]`); jmm result `[null, 2]` is F2's, not isolated |
| FindingBoundedHubSlidePollUpTo1Test | zio.internal.BoundedHubPow2 | custom: slide ‖ pollUpTo(1) | not run | not run | not run | not compiled, not run (clean bulk form of F2, written after the last call) |
| FindingBoundedHubPollUpToTest | zio.internal.BoundedHubPow2 | custom: publish ‖ pollUpTo(2) | FAIL | FAIL | FAIL | BUG-SC candidate (F4) |
| UnboundedHubTest | zio.internal.UnboundedHub | publish, poll of 2 subscriptions, unsubscribe (one subscription's operations in one thread); random | not run | not run | PASS | NO-FINDING |
| FindingUnboundedHubPollUnsubscribeTest | zio.internal.UnboundedHub | custom: poll ‖ unsubscribe of one subscription; then poll of the other | FAIL | FAIL | FAIL | BUG-SC candidate (F3) |
| BoundedHubSingleTest | zio.internal.BoundedHubSingle | publish, poll of 2 subscriptions, unsubscribe | not run | not run | not run | not run |

## Findings

### F1. `RingBuffer.offerAll` moves `tail` backwards; afterwards every `offer` spins forever — BUG-SC (candidate)
- Test: `tests/FindingRingBufferOfferAllTest.kt`, logs: `out/logs/FindingRingBufferOfferAllTest.{classic,sc,jmm}.log`;
  consequence: `tests/FindingRingBufferOfferAllHangTest.kt`, log `out/logs/FindingRingBufferOfferAllHangTest.classic.log`.
- Scenario and results (capacity 2; `offerAll1(x)` offers the one-element collection `[x]` and returns the number of
  rejected elements; `drain()` is `pollUpTo(4)`), identical under all three checkers:

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | offerAll1(7): 1 | poll(): 1 |
  | | offer(3): true |
  | size(): 1 | |
  | drain(): [2] | |

  The queue holds 2 and 3 at the end in every sequential order, so `size()` must be 2 and `drain()` must be `[2, 3]`.
  With `offer(9)` as the final operation the classic checker reports
  "= The execution has hung =", `offer(9): <hung>`, "All unfinished threads are in livelock due to non-terminating loops".
- Explanation: the bulk offer reads the two indices one after the other and treats only "exactly zero" as full
  (`RingBuffer.scala:279`–`284`):
  ```scala
  curHead = aHead.get(this)                    // 279, volatile
  curTail = aTail.get(this)                    // 280, volatile
  val size      = curTail - curHead
  val available = aCapacity - size
  val forQueue  = math.min(offers, available)
  if (forQueue == 0) {                         // 284
  ```
  The queue is full at line 279 (head 0, tail 2). Before line 280 the other thread completes `poll`
  (CAS of `head`, `:397`) and `offer` (CAS of `tail` 2 → 3, `:211`). Now `size` = 3, `available` = `forQueue` = −1,
  `enqTail = curTail + forQueue` (`:293`) is below `curTail`, the slot check (`:295`) does not run, and
  `aTail.compareAndSet(this, curTail, enqTail)` (`:308`) moves `tail` from 3 to 2. The classic trace shows exactly this:
  `headCounter.get(): 0`, switch, `poll(): 1`, `offer(3): true`, `tailCounter.get(): 3`, `Math.min(1, -1): -1`,
  `tailCounter.compareAndSet(3, 2): true`. Every access involved is volatile; relaxed memory plays no part
  (in the `jmm` graph: `T0:90` head read 0, `T1:21`/`T1:44` the two CASes, `T0:92` tail read 3, `T0:97` write 2).
  Afterwards `tail` − `head` = 1 although two elements are stored, and `offer` can never succeed again:
  it reads `tail` = 2, finds `seq[0]` = 3 > 2, takes the branch "curSeq > curTail" (`:219`–`:224`) and re-reads the
  unchanged `tail` (trace of the hang test: `tailCounter.get(): 2`, 50 × { `seq[0].get(): 3`, `tailCounter.get(): 2` }).
  From reading: a later `poll` does not repair it (it raises `seq[0]` further),
  and a later `offerAll` loops as well (its slot check at `:298` can never pass).
- Contract: `RingBuffer.scala:54`: "A lock-free array-based bounded queue. It is thread-safe and can be used in
  multiple-producer/multiple-consumer (MPMC) setting."; `MutableConcurrentQueue.offer`: "A non-blocking enqueue."
  Reachable through the public API: `zio.Queue#offerAll` on a bounded, dropping or sliding queue of capacity ≥ 2 calls
  `RingBuffer.offerAll` (`Queue.scala:204`, `:542`).
- Hardware: not applicable (plain interleaving); no stress test on a real JVM was written or run.
- Upstream: not found in the issue tracker (searched `offerAll`, `RingBuffer`, "hang"); `RingBuffer.scala` at
  `series/2.x` head is identical. Open PR #11227 changes `Queue.Strategy.Sliding` to place values "with one `offerAll`"
  (its description), which would put this path on the sliding queue's hot path; it does not touch `RingBuffer`.
- Verified: fails with the same results under classic, sc and jmm; explained from the source lines above;
  the hang of a later `offer` under classic. Not verified: the hang test under sc/jmm (not run); the mild form
  (a half-full queue, `offerAll` sees size = capacity and rejects its element although the queue never held more than
  one — `tests/FindingRingBufferOfferAllFullTest.kt`, not run); a reproduction through `zio.Queue`.
- Confidence: high that the interleaving exists and corrupts the queue permanently; the window is two adjacent reads,
  so it needs a preemption there plus a completed `poll` and `offer` — rare, but with an unrecoverable result.
  `ZScheduler` also calls `offerAll` on worker-local queues (`ZScheduler.scala:344`), but only the owning worker
  offers there, so `tail` cannot move between the two reads (from reading, not tested).

### F2. `BoundedHubPow2` (and, from reading, `BoundedHubArb`): `poll` racing with `slide` returns `null` — BUG-JMM-WEAK (candidate)
- Test: `tests/FindingBoundedHubSlidePollTest.kt`, logs `out/logs/FindingBoundedHubSlidePollTest.{jmm,sc}.log`;
  herd7: `herd/HubSlidePoll.java.litmus`, `herd/HubSlidePoll-casal.litmus`, `herd/HubSlidePoll-llsc.litmus`.
- Scenario and results (capacity 2, one subscriber, `poll()` is `subscription.poll(-1)`); `sc` passes, `jmm` fails:

  | Thread 1 | Thread 2 |
  |---|---|
  | publish(1): true | |
  | publish(2): true | |
  | slide(): void | poll(): null |

  Sequentially the poll returns 1 (before the slide) or 2 (after it); `null` is neither a published value nor the default.
- Explanation: a subscriber reads the value slot first and validates afterwards (`BoundedHubPow2.scala:221`–`222`, `:233`):
  ```scala
  polled = array(currentIndex).asInstanceOf[A]                 // 221, plain read of Object[]
  val currentSliding     = sliding.get(currentIndex)           // 222, volatile read
  ...
  if (currentSubscriberIndex + 1 == currentSliding) loop = false   // 233: accept `polled`
  ```
  `slide()` invalidates in the opposite order (`:170`–`:171`):
  ```scala
  if (sliding.compareAndSet(currentIndex, currentSubscribersIndex + 1, currentSubscribersIndex + capacity)) {  // volatile CAS
    array(currentIndex) = null                                 // 171, plain write
  ```
  Under SC a subscriber that still sees the old stamp at line 222 has read the slot before the CAS, hence before the
  clearing. The plain write and the plain read give no such order. In the reported execution the plain read `T1:33`
  (`:221`) takes `null` from the slide's plain write `T0:101` (`:171`), while the volatile read `T1:39` (`:222`) takes 1
  from `publish`'s `sliding.set` (`T0:31`, `:71`), i.e. from before the slide's CAS `T0:98` (`:170`); the subscriber's own
  CAS at `:226` then reads 2 from `T0:98` and fails. Pattern: a plain store after a volatile store, observed by a plain
  load before a volatile load — it needs the two stores to become visible out of order or the two loads to be
  satisfied out of order (GUIDE §5 "stale read / missing volatile" family; two threads, no relayed visibility).
  `pollUpTo` has the same pair of reads (`:289`–`:290`, accepted at `:305`–`:306` with `builder += a`), and
  `BoundedHubArb` has the same code (`BoundedHubArb.scala:169`–`170`, `:221`–`222`, `:289`–`290`).
- Contract: `Subscription.poll`: "Takes a value from the hub if there is one or else returns the specified default
  value." (`internal/Hub.scala:105`). `slide` is what `zio.Hub.sliding` calls when the hub is full (`Hub.scala:513`).
  From reading: in `zio.Hub` the single `poll` is called with `null` as the default (`Hub.scala:270`–`271`), so there
  the result is taken for "empty" and polled again; the bulk `pollUpTo` behind `takeAll`/`takeUpTo`
  (`Hub.scala:563`, `:569`) would hand the `null` to the user.
- Hardware: not run (scout mode: no jcstress). Not expected on x86 hardware as compiled in program order (TSO keeps the
  order of the two stores and of the two loads). herd7 on the distilled pattern: JAM21 `Sometimes`
  (`HubSlidePoll.java.litmus`), AArch64 `Sometimes` for both CAS encodings (`-casal`, `-llsc`).
- Upstream: not found (searched "Hub sliding", "slide", "null"; the open issue #10885 / PR #11227 are about the
  sliding strategy spinning, not about this read). Hub sources at `series/2.x` head are identical.
- Verified: `jmm` FAIL with `sc` PASS on the minimized scenario; explained from the source lines and the execution graph;
  contract quoted; the pattern cross-checked with herd7 (JAM21 and AArch64). Not verified: any hardware run;
  the bulk variant in isolation — `FindingBoundedHubSlidePollUpToTest` does report `pollUpTo2(): [null, 2]` under `jmm`
  with the same reads (`T1:60` at `:289` from `T0:101`, `T1:66` at `:290` from `T0:31`), but that class also fails under
  `sc`/`classic` for another reason (see Notes), so it is not evidence by the guide's rule; `BoundedHubArb` (not run).
- Confidence: high that the model allows it; low to medium that a real ARM core shows it (the window is a few
  instructions); what would raise it: jcstress on AArch64, or a look at the JIT's order of the two loads.

### F3. `UnboundedHub`: `poll` racing with `unsubscribe` of the same subscription makes another subscriber lose a value — BUG-SC (candidate)
- Test: `tests/FindingUnboundedHubPollUnsubscribeTest.kt`,
  logs `out/logs/FindingUnboundedHubPollUnsubscribeTest.{classic,sc,jmm}.log`.
- Scenario and results (two subscriptions; `pollN()` is `sN.poll(-1)`), identical under all three checkers:

  | Thread 1 | Thread 2 |
  |---|---|
  | publish(1): true | |
  | poll2(): 1 | unsubscribe2(): void |
  | poll1(): -1 | |

  Subscriber 1 was subscribed before the publish and never polled: sequentially `poll1()` returns 1.
- Explanation: every node carries the number of subscribers that still have to take it. `poll` takes a node with
  `subscriberHead.compareAndSet(currentSubscriberHead, currentNode)` (`UnboundedHub.scala:220`) and then decrements
  that count (`:221`–`:223`); when it reaches 0 it clears the node, `currentNode.value = null` (`:226`).
  `unsubscribe` sets its flag (`:274`), reads the subscriber's head **once** (`:275`) and decrements the count of every
  node from that head to the tail (`:293`–`:304`). A `poll` that has passed its check `!unsubscribed.get` (`:206`)
  before the flag was set still succeeds with its CAS afterwards, so the node is counted down twice — once by
  `unsubscribe` for "not yet taken", once by `poll` for "taken" — the count of 2 reaches 0, the value is cleared,
  and the other subscriber finds `value == null` and skips the node (`:218`–`:219`, `:233`).
  Classic trace: `unsubscribed.get(): false`, `subscriberHead.get(): Node#1`, switch, `unsubscribe2()`,
  `subscriberHead.compareAndSet(Node#1, Node#2): true`, `Pointer#6.subscribers(): 0`, `currentNode.value_$eq(null)`.
  The bounded hubs close this window: `unsubscribe` does `subscriberIndex.getAndAdd(Int.MaxValue)`
  (`BoundedHubPow2.scala:351`), which makes the poll's CAS (`:220`) fail; the same scenario is a custom scenario of
  `BoundedHubTest` and passes.
- Contract: "The guarantee is that a subscriber will receive all values published to hub while it is subscribed."
  (`internal/Hub.scala:94`). The internal classes do not say whether one subscription may be polled and unsubscribed
  concurrently; `zio.Hub` does it — `take`/`takeAll` check `shutdownFlag` and then call `subscription.poll`/`pollUpTo`
  (`Hub.scala:268`–`271`, `:291`), a publisher polls on behalf of waiting takers (`:360`),
  and `shutdown` calls `subscription.unsubscribe()` (`:256`) without excluding them.
- Hardware: not applicable (plain interleaving).
- Upstream: not found (searched "UnboundedHub", "unsubscribe", "lost message"); source at `series/2.x` head is identical.
- Verified: fails with the same results under classic, sc and jmm; explained from the source and the classic trace;
  the bounded sibling passes the same scenario (`jmm` PASS, hence `sc`). Not verified: a reproduction through
  `zio.Hub` (a `take` or a publisher's delivery racing with the subscription's scope closing).
- Confidence: high that the interleaving exists; medium that upstream counts it as a bug rather than as misuse of an
  internal class — the wrapper's own call pattern argues for a bug.

### F4. `BoundedHubPow2` (and, from reading, `BoundedHubArb`): `pollUpTo` returns an empty chunk although a published value is available — BUG-SC (candidate, low severity)
- Test: `tests/FindingBoundedHubPollUpToTest.kt`, logs `out/logs/FindingBoundedHubPollUpToTest.{classic,sc,jmm}.log`.
- Scenario and results (capacity 2, one subscriber, `pollUpTo2()` is `subscription.pollUpTo(2)`),
  identical under all three checkers:

  | Thread 1 | Thread 2 |
  |---|---|
  | publish(1): true | |
  | publish(2): true | pollUpTo2(): [] |

  Value 1 is available during the whole bulk poll: sequentially the result is `[1]` or `[1, 2]`.
- Explanation: `publish` reserves its slot with a CAS of `state` (`BoundedHubPow2.scala:68`) and makes it visible to
  subscribers only at `seq.compareAndSet` (`:80`). A bulk poll that arrives in between computes `size` = 2, finds slot 0
  ready and slot 1 not (`:276`–`:283`; the loop variable `currentSubscriberIndex`, declared at `:263`, is now 2)
  and goes to the retry branch, which re-reads the subscriber index into a **new** local of the same name:
  ```scala
  val currentSubscriberIndex = subscriberIndex.get             // 317: shadows the loop variable of line 263
  ```
  (the single `poll` assigns the loop variable at the same point, `:254`). The loop variable keeps the value 2,
  the next round computes `size = currentPublisherIndex - currentSubscriberIndex` = 0 (`:269`) and leaves (`:271`–`:272`).
  Classic trace: `Math.min(2, 2): 2` (`:270`), the `seq` reads of `:278` `AtomicIntegerArray#1[0].get(): 1` and
  `AtomicIntegerArray#1[1].get(): 1`, `subscriberIndex.get(): 0` (`:317`), next round `Math.min(2, 0): 0`,
  `builder.result(): Empty$#1`. `BoundedHubArb.scala:317` is the same line.
  No value is lost: the next call returns it.
- Contract: `Subscription.pollUpTo`: "Takes up to the specified number of values from the hub."
  (`internal/Hub.scala:111`) — literally satisfied by fewer values; the public method behind it is stricter:
  `Dequeue.takeAll`: "Removes all the values in the queue and returns the values. If the queue is empty returns an
  empty collection." (`Dequeue.scala:61`).
- Hardware: not applicable (plain interleaving).
- Upstream: not found (searched "pollUpTo", "takeAll", "takeUpTo" with "Hub"); source at `series/2.x` head is identical.
- Verified: fails with the same results under classic, sc and jmm; explained from the source and the classic trace.
  Not verified: `BoundedHubArb` (not run); a reproduction through `zio.Hub`'s `takeAll`/`takeUpTo`.
- Confidence: high that the behaviour exists and that the shadowing is unintended; whether a spuriously short
  `takeAll` counts as a bug is the maintainers' call (callers that retry are unaffected).

## Tool gaps and limitations met
- No new gap of the checker: the Scala bytecode of ZIO and of scala-library (static forwarders of companion objects,
  `AtomicLongFieldUpdater` on fields of a Java superclass, `ChunkBuilder`/`ArrayBuilder`, Scala lambdas passed to
  `updateAndGet`) ran under classic, sc and jmm without warnings or internal errors.
- A PASS log carries no exploration statistics, so the three `jmm` PASS rows say "no failure found within
  8 × 1000 executions plus the custom scenarios", not "exhausted".
- Linearizability against a deterministic specification cannot express "up to n values": a bulk operation that is
  legitimately non-atomic fails under `sc` and hides a relaxed-memory result of the same class
  (`FindingBoundedHubSlidePollUpToTest`); such a property needs the litmus runner with an explicit assertion.
- Call budget: 12 of 12 used (1 fetch, 2 compiles, 8 `hunt-run-class`, 1 `hunt-run`); the longest wait for a slot
  was about two minutes.

## Notes
- WRONG-TEST (kept as a record): `FindingBoundedHubSlidePollUpToTest` expected `[1, 2]` or `[2]` under `sc`.
  `sc` and `classic` report `slide(): void ‖ pollUpTo2(): [1]`: the bulk poll takes 1 and releases its slot, the slide
  then drops 2, the bulk poll finds slot 1 slid and returns `[1]` — the bulk poll is not atomic with respect to `slide`,
  which nothing promises (and a sliding hub may drop values by design). I classify that result as BY-DESIGN and the
  test's specification as too strong. A clean bulk variant of F2 is `slide ‖ pollUpTo(1)`
  (sequentially `[1]` or `[2]`, relaxed `[null]`): `tests/FindingBoundedHubSlidePollUpTo1Test.kt`, written after the
  last call, **not compiled and not run**; its expected outcome (sc PASS, jmm FAIL) is analysis only.
- The second subscription's operations in `UnboundedHubTest` are bound to one thread (`nonParallelGroup`) to keep
  the race of F3 out of the random scenarios; `BoundedHubTest` has no such restriction.
- Comment-only notes were appended to four test files after the last compile
  (`FindingBoundedHubSlidePollUpToTest`, `FindingRingBufferOfferAllFullTest`, `FindingRingBufferOfferAllHangTest`,
  `BoundedHubSingleTest`); the code and its line numbers are those of the compiled classes and of the logs.
- Written and compiled but not run: `FindingRingBufferOfferAllFullTest`, `BoundedHubSingleTest`;
  `FindingRingBufferOfferAllHangTest` ran under classic only;
  `FindingBoundedHubSlidePollUpTo1Test` is neither compiled nor run.
- From reading, not tested:
  - `RingBuffer.isEmpty()` reads `tail` before `head` (`RingBuffer.scala:507`) and can report "empty" for a queue that
    was never empty (tail 1 / head 0, then an offer and a poll, then head 1 = the stale tail). It has no documentation;
    `zio.Queue` uses it to decide whether to hand a value directly to a waiting taker (`Queue.scala:186`, `:199`).
  - `UnboundedHub.size()`/`isEmpty()` read the plain `Node.value` and `publisherHead` (advanced with `lazySet`,
    `UnboundedHub.scala:226`–`227`): a store-buffering shape against a publisher that publishes and then calls `size()`.
    Not pursued: `size()` is a list traversal and not atomic under SC either.
  - `UnboundedHub.unsubscribe` waits for a lagging `publisherTail` instead of helping it forward
    (`UnboundedHub.scala:289` CASes `subscriberHead` where `publish`, `subscribe` and `poll` CAS `publisherTail`):
    a busy wait on another thread, not a safety problem by itself.
  - In a hub of boxed primitives a `null` that is not the first element of a `pollUpTo` chunk would be stored as 0:
    `ChunkBuilder` picks an `ArrayBuilder.ofInt` from the first element and Scala's `BoxesRunTime.unboxToInt(null)` is 0.
- `tools/classdump.py` is a small class-file reader (no JVM) used to check the bytecode signatures the Kotlin tests
  call; `upstream/` holds the upstream copies the sources were compared with.
