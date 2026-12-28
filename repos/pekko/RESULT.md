# apache/pekko — org.apache.pekko:pekko-actor_2.13:2.0.0

## Scope
Scout pass on JDK 17 (2.0.0 is the newest release and its Scala 2.13 artifact loads; 1.7.1, the newest 1.x, still has
the `sun.misc.Unsafe` code of Akka 2.8.8 that the first run tested). 9 `hunt-*` calls: 1 fetch, 2 compiles,
6 `hunt-run-class` (8 checker runs). No herd7 or jcstress run (the only candidate is a plain-interleaving bug).

What differs from Akka: Pekko 2.0 replaced `sun.misc.Unsafe` with `VarHandle`s (PR #1990). Every field access I found
was mapped back to volatile/CAS semantics (PRs #3007, #3008; the comments say "restores the getObjectVolatile
semantics"), except in the two node queues. There the consumer-side reads of the tail and of every `next` link are
now `getAcquire` (Akka: `getObjectVolatile`), and the writes stay release writes (`setRelease`, Akka: `putOrderedObject`).
Grep over `sources/` for `Handle.(get|set|getAcquire|setRelease|…)(`: the only acquire/release accesses are in
`AbstractNodeQueue.java` (lines 57, 116, 132, 168, 184, 223, 227) and `AbstractBoundedNodeQueue.java` (lines 220, 224);
the only plain `VarHandle.get/set` are the constructor's `setEnq`/`setDeq` and reads of static or final fields.

Chosen, in the order of GUIDE §3a:

1. `org.apache.pekko.dispatch.AbstractNodeQueue` — the MPSC queue behind `SingleConsumerOnlyUnboundedMailbox`
   (the default mailbox's sibling), the scheduler and `SerializedSuspendableExecutionContext`.
   Release writes of tail and `next`, acquire reads of both, plain `Node.value`.
   `add` "can be used from any thread", `peek`/`poll` "Use this method only from the consumer thread!"
   (`AbstractNodeQueue.java:49, 87, 145`), so consumer operations are one non-parallel group.
   `isEmpty` ("This method can be used from any thread … true if queue was empty at some point in the past", lines 110–113)
   is the one cross-thread reader of the release-written tail; it is tested against linearizability, which is
   more than the Javadoc promises.
2. `org.apache.pekko.dispatch.AbstractBoundedNodeQueue` — "Lock-free bounded non-blocking multiple-producer
   single-consumer queue" (line 20), behind `NonBlockingBoundedMailbox` and the affinity pool's task queues.
   Volatile/CAS pointers, release write and acquire read of `next`, plain `Node.value`/`Node.count`.
3. `org.apache.pekko.util.SerializedSuspendableExecutionContext` — a flag-then-check protocol (an `AtomicInteger`
   state against `AbstractNodeQueue.isEmpty`, called by the submitter) in which the consumer role moves between threads.
4. `org.apache.pekko.dispatch.BoundedNodeMessageQueue` — the message queue of `NonBlockingBoundedMailbox`, i.e.
   structure 2 under the contract of its own class: it mixes in `MultipleConsumerSemantics`
   (`Mailbox.scala:435-439`), the marker that the balancing dispatcher requires. Tested with two consumers (F1).

Left out:
- `AbstractNodeQueue.count` ("an upper bound … may spuriously return smaller values") and
  `AbstractBoundedNodeQueue.size` ("an approximation"): documented as weak.
- `AbstractBoundedNodeQueue.isEmpty`: unchanged from Akka (`getEnq() == getDeq()`, lines 143–145); the first run
  showed it is not linearizable under plain interleavings and classified it BY-DESIGN (akka F2). Not re-run.
- `Mailbox` status/system-queue protocol, `RepointableActorRef`, `PromiseActorRef`, `ActorCell` children,
  `LightArrayRevolverScheduler.TaskHolder`, `AbstractDispatcher` counters: all volatile/CAS through `VarHandle`
  (sc and jmm cannot differ) and they need a running actor system.
- `org.apache.pekko.pattern.CircuitBreaker`: all state is volatile or `Atomic*`, so `jmm` cannot differ from `sc`;
  the Open state reads `System.nanoTime`, draws from `ThreadLocalRandom` and needs a scheduler; and the transition
  races (CAS of the state, then a separate `enter()`) were accepted upstream as "some other thread already swapped
  state" (`CircuitBreaker.scala:651-655`, after akka/akka-core#17415).
- `Index`/`ConcurrentMultiMap` (only `ConcurrentHashMap`, `ConcurrentSkipListSet`, `synchronized`: the checker
  mis-models JDK internals under `jmm`), `Switch` (`AtomicBoolean` + `synchronized`), `AffinityPool`'s
  `FairDistributionHashCache` (one CAS), `ScheduledClock`/`AlwaysIncreasingClock` (atomics and wall-clock time),
  `VirtualizedExecutorService` (threads), `FrequencySketch`/`RecencyList`/`TokenBucket` (not thread-safe).
- `Props` (`_producer`, `_cachedActorClass`, `Props.scala:129-150`): the first run's akka F1 shape (a plain field read
  twice, classified JMM-SPEC-ONLY by the lead) is present unchanged. Not re-run.

## Results
Random scenarios: 8 of up to 1000 executions, 2 threads × 2 operations, 1 before, 1 after; `PekkoNodeQueueTest` and
`PekkoBoundedNodeQueueTest` add two custom scenarios each (one with three threads), `PekkoNodeQueueIsEmptyTest` one.
Litmus classes use the `explore` runner (up to 10 000 executions) and have no `classic` method.
The finding class has one custom scenario and up to 10 000 executions. Checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| PekkoNodeQueueTest | org.apache.pekko.dispatch.AbstractNodeQueue | add, poll, peek | not run | not run | PASS (64 s) | NO-FINDING |
| PekkoNodeQueueIsEmptyTest | org.apache.pekko.dispatch.AbstractNodeQueue | add, poll, isEmpty | not run | not run | PASS (34 s) | NO-FINDING |
| NodeQueueIsEmptyLitmusTest | org.apache.pekko.dispatch.AbstractNodeQueue | litmus: poll, poll ‖ add, isEmpty; then poll | n/a | not run | PASS (exhausted, 157 outcomes, only the 3 sequential ones) | NO-FINDING |
| PekkoBoundedNodeQueueTest | org.apache.pekko.dispatch.AbstractBoundedNodeQueue (capacity 2) | add, poll, peek | not run | not run | PASS (87 s) | NO-FINDING |
| SerializedExecutionContextLitmusTest | org.apache.pekko.util.SerializedSuspendableExecutionContext | litmus: two threads `execute` one task each | n/a | not run | PASS (exhausted, 2484 outcomes, counter always 2) | NO-FINDING |
| FindingBoundedMessageQueueMultiConsumerTest | org.apache.pekko.dispatch.BoundedNodeMessageQueue (capacity 4) | custom: enqueue(2), enqueue(3); dequeue ‖ dequeue; dequeue | FAIL | FAIL | FAIL | BUG-SC, candidate (F1) |

## Findings

### F1. `BoundedNodeMessageQueue` declares multi-consumer support, but two concurrent `dequeue`s deliver one message twice and lose another — BUG-SC (candidate)
- Test: `tests/FindingBoundedMessageQueueMultiConsumerTest.kt`;
  logs: `out/logs/FindingBoundedMessageQueueMultiConsumerTest.{classic,sc,jmm}.log`;
  explanation `explanations/F1.md`, story `stories/F1.json`.
- Scenario and results. `classic`:

  | Thread 1 | Thread 2 |
  |---|---|
  | enqueue(2): void | |
  | enqueue(3): void | |
  | dequeue(): 3 | dequeue(): 3 |
  | dequeue(): null | |

  `sc` and `jmm` (same scenario): `dequeue(): 2` ‖ `dequeue(): null`, then `dequeue(): null` — message 3 is lost and
  a consumer gets `null` from a queue that held a message.
  Sequentially one consumer must get 2 and the other 3.
- Explanation. `dequeue` is `poll()` (`Mailbox.scala:450`), which returns `n.value` of the node `pollNode` hands back
  (`AbstractBoundedNodeQueue.java:170`). `pollNode` (lines 177–190) CASes the dequeue pointer from the dummy `deq` to
  `next` (line 182, volatile CAS) and only then copies the message: `deq.value = next.value` (line 183, plain),
  `deq.setNext(null)` (184, release), `next.value = null` (185, plain), `return deq` (186).
  After the CAS, `next` is already the dummy from which the next consumer starts. In the `classic` interleaving thread 1
  CASes D → A and is switched out; thread 2 CASes A → B, writes B's message 3 into A (line 183, overwriting 2) and
  returns 3; thread 1 then copies A's value — now 3 — into D and returns 3. In the `sc`/`jmm` interleaving thread 1's
  `next.value = null` on A (line 185) lands after thread 2's write of 3 into A (line 183) and before thread 2's read
  at line 170, so thread 2 returns `null`. A plain interleaving: no reordering is involved, and all three checkers fail.
  The comment at line 187 ("else we retry (concurrent consumers)") shows the code expects concurrent consumers; only
  the CAS is safe for them.
- Contract. `Mailbox.scala:529-533`: "This is a marker trait for message queues which support multiple consumers,
  as is required by the BalancingDispatcher." — and `BoundedNodeMessageQueue` mixes it in (`Mailbox.scala:435-439`).
  The routing guide (`docs/src/main/paradox/routing.md:415-417`, tag v2.0.0) defines what the marker promises:
  "`BalancingDispatcher` requires a message queue that must be thread-safe for multiple concurrent consumers. So it is
  mandatory for the message queue backing a custom mailbox for this kind of dispatcher to implement
  org.apache.pekko.dispatch.MultipleConsumerSemantics."
  Pekko enforces exactly the marker: `BalancingDispatcherConfigurator` (`Dispatchers.scala:337-353`) accepts a
  `mailbox`/`mailbox-type` whose produced queue type is a `MultipleConsumerSemantics`; `NonBlockingBoundedMailbox` produces
  `BoundedNodeMessageQueue` (`Mailbox.scala:714-723`), so a `BalancingPool` whose `pool-dispatcher` names it
  (`routing/Balancing.scala:129-140`) passes the check, and all routees then dequeue from one shared queue
  (`BalancingDispatcher.scala:73`). A `null` from `dequeue` ends the actor's turn (`Mailbox.scala:284-285`), so such a
  message is never processed. (From reading; no actor system was started.)
  Against it: the Scaladoc of the same class says "Lock-free bounded non-blocking multiple-producer single-consumer
  queue" (`Mailbox.scala:431-432`), `NonBlockingBoundedMailbox` says "It can't have multiple consumers, which rules out
  using it with BalancingPool (BalancingDispatcher) for instance" (`Mailbox.scala:710`), and `AbstractBoundedNodeQueue`
  says "single-consumer" (`AbstractBoundedNodeQueue.java:20`). So the class contradicts itself: the type-level promise
  that Pekko's own validation relies on is false, the prose warns against the use.
- Hardware: not applicable (plain interleaving; no herd7 or jcstress run).
- Upstream: known in Akka in principle, never fixed. akka/akka-core#17425 (2015, "Possible bug in
  AbstractBoundedNodeQueue", closed): the maintainer wrote "Probably no issue apart from ensuring that the corresponding
  mailbox is marked as SingleConsumerSemantics"; PR #18449 then changed only the documentation to "single-consumer" and
  kept `with MultipleConsumerSemantics`; PR #19876 (2016) mentioned throwing an exception for use with `BalancingPool`,
  which was not done. Pekko: no issue or PR found (searched `MultipleConsumerSemantics`, `NonBlockingBoundedMailbox`,
  `BoundedNodeMessageQueue`, `AbstractBoundedNodeQueue`). Pekko `main` (fetched 2026-12-08,
  `out/upstream/Mailbox.main.scala`, `out/upstream/AbstractBoundedNodeQueue.main.java`) still has the marker and the
  same `pollNode`; 1.7.1 has the same code with `Unsafe`.
- Verified: FAIL under `classic`, `sc` and `jmm` with two different lost-message outcomes; both explained from the
  source lines and the traces (`classic` interleaving trace, `jmm` execution graph: events `T0:82–T0:91`, `T1:17–T1:26`).
  Not verified: that a real `BalancingPool` configured with `NonBlockingBoundedMailbox` starts without error and loses
  messages (needs an actor system).
- Confidence: high that the queue loses and duplicates messages with two consumers; medium that this counts as a bug
  rather than a documentation inconsistency, because the class's prose says single-consumer. Removing
  `MultipleConsumerSemantics` from `BoundedNodeMessageQueue` (what the Akka maintainer proposed) makes the configurator
  reject the combination.

## Tool gaps and limitations met
- No new tool gap. `VarHandle` `getAcquire`/`setRelease`/`getVolatile`/`compareAndSet` on instance fields, Scala
  traits implemented from Kotlin (`scala.concurrent.ExecutionContext`), Scala case classes (`Envelope`) and
  `Thread.onSpinWait()` in the queues' spin loops ran without checker errors. The `jmm` graph of F1 shows the
  library's access modes as in the source (`Read Volatile` for `getDeq`, `Read Acquire` for `next()`,
  `Write Release` for `setNext`, `Write Plain` for `Node.value`), so the `jmm` passes of structures 1–3 ran with the
  acquire/release modes, not with volatile ones.
- Known: PASS logs of Lincheck-style tests carry no exploration statistics, so it is unknown whether their scenarios
  were exhausted. The two litmus runs were exhausted (`exhausted=true`).
- Known: the litmus logs print `[WARN] Failed to get object field offset for field arg$1` / `arg$2`; outcomes unaffected.
  `SerializedExecutionContextLitmusTest` reports 2723 explorations, 2528 consistent, 195 inconsistent, 2484 outcomes;
  `NodeQueueIsEmptyLitmusTest` 160 explorations and 157 outcomes. The difference was not investigated (same as in the
  first run's Akka tests).

## Notes
- Comparison with the first run (akka-actor 2.8.8): akka F1 (`Props` double read, JMM-SPEC-ONLY) present unchanged;
  akka F2 (`AbstractBoundedNodeQueue.isEmpty`, BY-DESIGN) present unchanged; the multi-consumer remark of the Akka
  RESULT.md (from reading only there) is F1 here, now tested. The node queues and `SerializedSuspendableExecutionContext`
  pass under `jmm` with the weaker `getAcquire` reads of 2.0.0, with the same outcome histogram as Akka for the
  `isEmpty` litmus (`2,3,false,null=104, 2,3,true,null=51, 2,null,false,3=2`).
- Pekko 2.0.0-M1 and M2 shipped the VarHandle migration with plain `VarHandle.get` reads of the tail, `next`, `enq`
  and `deq` (`out/upstream/AbstractNodeQueue.v2.0.0-M1.java`, `AbstractBoundedNodeQueue.v2.0.0-M1.java`: 5 plain gets
  in M2); upstream found it as a JDK 25 hang and fixed it in PRs #3007/#3008 (merged 2026-05-29, in M3 and later).
  Those milestones were not tested: their jar cannot share the classpath with 2.0.0.
- From reading, not tested: `ControlAwareMessageQueueSemantics.hasMessages` and the bounded `isEmpty` are two separate
  reads (the akka F2 shape).
- Test values start at 2 (GUIDE-RUN2 §6: a hash code of 1 becomes 0; not needed for these queues, kept for safety).
- `out/tools/fields.py` and `out/tools/methods.py` are JVM-free class-file readers used to check that the nested
  `object`s of `CircuitBreaker` are held in volatile fields and that `Envelope`'s constructor is public in bytecode.
  Upstream files fetched for comparison are in `out/upstream/`.
- All compiled test classes were run once; nothing timed out.
