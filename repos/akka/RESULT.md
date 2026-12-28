# akka/akka-core — com.typesafe.akka:akka-actor_2.13:2.8.8

## Scope
Scout pass: 4 structures, all 12 allowed `hunt-*` calls (1 fetch, 2 compiles, 8 `hunt-run-class`, 1 `hunt-run`), JDK 17.

Chosen, in the order of GUIDE §3a:

1. `akka.dispatch.AbstractNodeQueue` — the Vyukov MPSC linked queue behind `SingleConsumerOnlyUnboundedMailbox`,
   the scheduler's task queue and `SerializedSuspendableExecutionContext`.
   The tail and the `next` links are written with `Unsafe.putOrderedObject` (release), `Node.value` is a plain field.
2. `akka.dispatch.AbstractBoundedNodeQueue` — the bounded MPSC queue behind `NonBlockingBoundedMailbox` and the affinity pool.
   Volatile/CAS enqueue and dequeue pointers, `next` written with `putOrderedObject`,
   `Node.value` and `Node.count` plain ("Piggyback on the HB-edge between getEnq() and casEnq()").
3. `akka.actor.Props` — documented as "immutable, so it is thread-safe and fully shareable",
   with two lazily filled plain fields (`_producer`, `_cachedActorClass`).
4. `akka.util.SerializedSuspendableExecutionContext` — a flag-then-check protocol
   (an `AtomicInteger` state against the queue of item 1) in which the consumer role moves between threads.

The three `putOrderedObject` calls of items 1 and 2 are the only relaxed-order writes in the artifact
(grep for `lazySet|putOrdered|setRelease|setOpaque|getAcquire|getOpaque|getPlain|weakCompareAndSet` over `sources/`);
`Props` has the only lazily initialised plain fields I found that are shared between threads and re-read after the check
(`LocalActorRefProvider.serializationInformationCache`, `ActorRefProvider.scala:753-768`, is a deliberate plain cache
that reads the field once and stores an object with final fields only).

Left out:
- `AbstractNodeQueue.count` ("an upper bound ... may spuriously return smaller values") and
  `AbstractBoundedNodeQueue.size` ("an approximation"): documented as weaker than linearizable.
  `AbstractNodeQueue.isEmpty` promises only "true if queue was empty at some point in the past";
  it is the one cross-thread reader of the release-written tail, so it is tested in separate classes against linearizability,
  which is more than the Javadoc promises (a failure there would have been BY-DESIGN at most).
- `akka.util.Index` / `ConcurrentMultiMap`, `akka.util.Switch`: only `ConcurrentHashMap`, `ConcurrentSkipListSet`,
  `AtomicBoolean` and `synchronized`, so `sc` and `jmm` cannot differ; dropped for the 4-structure cap.
- `akka.dispatch.Mailbox` (status bits, system-message list), dispatchers, `ActorCell` children, `RepointableActorRef`,
  `PromiseActorRef`, `EventStream`: volatile fields updated by CAS through `Unsafe`, and they need a running actor system.
  Item 4 exercises the same "go idle, then look at the queue again" protocol in miniature.
- `LightArrayRevolverScheduler` (a real timer thread and `System.nanoTime`; `TaskHolder` is one CAS on a volatile field),
  `akka.pattern.CircuitBreaker` (wall-clock time, a scheduler, futures), `BoundedControlAwareMailbox.MessageQueue`,
  `BoundedBlockingQueue`, `StablePriorityBlockingQueue` (JDK locks and queues, timed blocking).

Threading contracts used in the tests:
`AbstractNodeQueue.add` "can be used from any thread", `peek`/`poll` "Use this method only from the consumer thread!";
`AbstractBoundedNodeQueue` is a "Lock-free bounded non-blocking multiple-producer single-consumer queue".
Consumer operations are therefore in one non-parallel group.

## Results
Random scenarios: 8 iterations of up to 1000 executions, 2 threads × 2 operations, 1 before, 1 after;
`AkkaNodeQueueTest` and `AkkaBoundedNodeQueueTest` add two custom scenarios each (one with three threads),
`AkkaNodeQueueIsEmptyTest` adds one, also up to 1000 executions.
Custom-scenario classes: `iterations(0)`, up to 10 000 executions. Litmus classes use the `explore` runner and have no `classic`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AkkaNodeQueueTest | akka.dispatch.AbstractNodeQueue | add, poll, peek | not run | not run | PASS | NO-FINDING |
| AkkaNodeQueueIsEmptyTest | akka.dispatch.AbstractNodeQueue | add, poll, isEmpty | not run | not run | PASS | NO-FINDING |
| NodeQueueIsEmptyLitmusTest | akka.dispatch.AbstractNodeQueue | litmus: poll, poll ‖ add, isEmpty (store-buffering shape on the tail) | n/a | not run | PASS (exhausted, 157 outcomes, only the 3 sequentially explainable ones) | NO-FINDING |
| AkkaBoundedNodeQueueTest | akka.dispatch.AbstractBoundedNodeQueue (capacity 2) | add, poll, peek | not run | not run | PASS | NO-FINDING |
| BoundedNodeQueueIsEmptyTest | akka.dispatch.AbstractBoundedNodeQueue (capacity 2) | custom scenario: add, poll, isEmpty | FAIL | FAIL | FAIL | BY-DESIGN, candidate (F2) |
| FindingPropsActorClassTest | akka.actor.Props | custom scenario: actorClass ‖ actorClass | PASS | PASS | FAIL | BUG-JMM-WEAK, candidate (F1) |
| PropsActorClassLitmusTest | akka.actor.Props | litmus: the same program, all outcomes | n/a | PASS (exhausted, 5 executions, never null) | FAIL (exhausted, 8 executions, 2 with null) | BUG-JMM-WEAK, candidate (F1) |
| SerializedExecutionContextLitmusTest | akka.util.SerializedSuspendableExecutionContext | litmus: two threads `execute` one task each | n/a | not run | PASS (exhausted, 2484 outcomes, counter always 2) | NO-FINDING |

## Findings

### F1. `Props.actorClass()` can return `null` to a second thread — BUG-JMM-WEAK (candidate, compiler reordering only)
- Test: `tests/FindingPropsActorClassTest.kt` (`FindingPropsActorClassTest`, `PropsActorClassLitmusTest`);
  logs: `out/logs/FindingPropsActorClassTest.{jmm,sc,classic}.log`, `out/logs/PropsActorClassLitmusTest.{jmm,sc}.log`;
  herd7: `herd/PropsRacyCache.java.litmus`, `herd/CorrPlain.java.litmus`, `herd/CorrVolatile.java.litmus`, `herd/PropsRacyCacheArm.litmus`.
- Scenario and results. One `Props`, created with `Props.create(Props.EmptyActor.class)` before the threads start:

  | Thread 1 | Thread 2 |
  |---|---|
  | actorClass(): akka.actor.Props$EmptyActor | actorClass(): null |

  Litmus form of the same program, all outcomes:
  SC `{class/class=5}` (exhausted); JMM `{class/class=6, class/null=1, null/class=1}` (exhausted).
- Explanation. `Props.scala:123-124` declares `@transient private[this] var _cachedActorClass` (bytecode: `private transient`, not volatile),
  and `Props.scala:136-141` is
  ```scala
  private[this] def cachedActorClass: Class[_ <: Actor] = {
    if (_cachedActorClass eq null)              // 137: plain read
      _cachedActorClass = producer.actorClass   // 138: plain write
    _cachedActorClass                           // 140: plain read, again
  }
  ```
  (`actorClass()` at line 216 returns it; the class file has two `getfield`s, at offsets 1 and 24 of `cachedActorClass`).
  In the failing execution thread 1 writes the class at line 138 (event `T0:15`),
  thread 2 reads it at line 137 (`T1:6`, `rf: T0:15`), skips the initialisation,
  and its second read at line 140 takes the field's initial value (`T1:8`, `read=null`, `rf: T-1:0`).
  All three accesses are plain and thread 1's write is not ordered by happens-before with either read,
  so each read may independently see the initial `null` or the racing write: read-read incoherence on a plain field.
  herd7 agrees for the distilled shape under JAM21 (`PropsRacyCache`: `Sometimes 1 6`, `CorrPlain`: `Sometimes 1 3`;
  the volatile control `CorrVolatile`: `Never 0 3`).
  `producer` (`Props.scala:129-134`) has the same check-then-reread on `_producer`;
  that field is assigned in the constructor (line 144), so it is `null` only after Java deserialization (`@transient`) — not tested.
- Contract. `Props.scala:91-92`: "Props is a configuration object using in creating an [[Actor]]; it is
  immutable, so it is thread-safe and fully shareable."
  `Props.scala:18`: "Props is a ActorRef configuration object, that is immutable, so it is thread safe and fully sharable."
  Reference documentation (`actors.md`, v2.8.8): "think of it as an immutable and thus freely shareable recipe for creating an actor".
  Actor creation calls `props.actorClass()` (`Mailboxes.scala:151`, `dungeon/Dispatch.scala:80`);
  a `null` would reach `rmqClass.isAssignableFrom(actorClass)` (`Mailboxes.scala:204`) — from reading, not run.
- Hardware: jcstress not run (scout mode; not a store-buffering shape) and not expected to reproduce anywhere:
  two loads of one address by one thread are coherent on x86 and on ARMv8
  (herd7, `PropsRacyCacheArm.litmus`, `STR` against two `LDR`: `Never 0 3`).
  The outcome needs a compiler that reorders the two loads; I have no evidence that any JVM does.
- Upstream: not found (issue and PR search for `_cachedActorClass`, `cachedActorClass`, "Props actorClass race";
  only PRs #1454 from 2013 and #18697 from 2015 mention the cache, neither discusses the race).
  `Props.scala` on `main` has the same code (`out/upstream/Props.main.scala`, fetched 2026-11-18).
- Verified: `jmm` FAIL / `sc` PASS / `classic` PASS on the minimized scenario; exhaustive outcome sets under both models;
  explanation from source lines, bytecode and the execution graph; contract quoted; JAM21 and AArch64 cross-checks.
  Not verified: any real-JVM reproduction; the `NullPointerException` consequence at the call sites.
- Confidence: high that the code reads the field twice and that JLS §17.4 and JAM21 allow the `null`;
  low that it is observable on a current JVM.
  A JIT-level argument for (or against) reordering the two loads would settle its practical weight;
  reading the field once into a local, or `@volatile`, removes it.
- Classification: BUG-JMM-WEAK by the letter of the vocabulary (JAM21 allows it, it needs compiler reordering);
  JMM-SPEC-ONLY if "no hardware produces it" decides — the lead's `VERIFY.md` files it there.

### F2. `AbstractBoundedNodeQueue.isEmpty()` returns `true` although the queue holds an element throughout the call — BY-DESIGN (candidate; plain interleaving)
- Test: `tests/BoundedNodeQueueIsEmptyTest.kt`, logs: `out/logs/BoundedNodeQueueIsEmptyTest.{classic,sc,jmm}.log`.
- Scenario and results (capacity 2; the first row is the initial part):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): true | |
  | add(2): true | isEmpty(): true |
  | poll(): 1 | |

  The queue holds `[1]`, then `[1, 2]`, then `[2]`; no sequential order gives `true`.
- Explanation. `AbstractBoundedNodeQueue.java:128-130`: `isEmpty() { return getEnq() == getDeq(); }` —
  two volatile reads (`getObjectVolatile`), the enqueue pointer first.
  Interleaving from the `classic` log: thread 2 `getEnq(): Node#2` (the node of element 1); thread 1 `add(2)`, `poll(): 1`,
  which moves the dequeue pointer onto `Node#2` (`casDeq`, line 167); thread 2 `getDeq(): Node#2`, result `true`.
  Not a relaxed-memory effect: `classic`, `sc` and `jmm` all fail with the same results.
  The unbounded sibling reads the consumer side first (`AbstractNodeQueue.java:104`: tail, then head),
  which makes a `true` exact at the second read; its `isEmpty` passed the same kind of test under `jmm`
  (`AkkaNodeQueueIsEmptyTest`, `NodeQueueIsEmptyLitmusTest`).
- Contract. The method has no Javadoc. Akka exposes it as `BoundedNodeMessageQueue.hasMessages` (`Mailbox.scala:437`, `!isEmpty()`),
  and `MessageQueue.hasMessages` (`Mailbox.scala:378-381`) says "Indicates whether this queue is non-empty."
  The sibling documents the weaker "@return true if queue was empty at some point in the past" (`AbstractNodeQueue.java:101`);
  here the queue was not empty at any point since its first element was added, before the call began.
- Impact inside Akka (from reading, not tested): `Mailbox.run` ends with `setAsIdle()` and
  `dispatcher.registerForExecution(this, false, false)` (`Mailbox.scala:234-235`), which asks `hasMessages`.
  A wrong "empty" needs a `poll` between the two reads, i.e. another thread already runs the mailbox
  and repeats the check at the end of its own run; I found no path to a lost wakeup.
- Hardware: n/a (plain interleaving). Upstream: not found.
- Verified: fails under all three checkers; interleaving and source lines identified.
  Not verified: the "no lost wakeup" argument; whether the maintainers regard `isEmpty`/`hasMessages` as exact.
- Classification: BY-DESIGN because nothing documents the method as linearizable and Akka's own use tolerates it;
  it is BUG-SC (minor) if `hasMessages` is read literally. Confidence in the behaviour: high.

## Tool gaps and limitations met
- No new tool gap. Scala code (scala-library collections, `invokedynamic` closures, static forwarders of companion objects)
  and an `AtomicReference` subclass with extra `Unsafe`-accessed fields (`AbstractNodeQueue`) ran without checker errors.
- Known: a PASS log of a Lincheck-style test carries no exploration statistics, so it is unknown whether the scenarios of
  `AkkaNodeQueueTest`, `AkkaNodeQueueIsEmptyTest` and `AkkaBoundedNodeQueueTest` were exhausted.
- Known: `explore` logs print `[WARN] Failed to get object field offset for field arg$1` / `arg$2`; outcomes unaffected.
- The `sc` graph prints every access as `Volatile`, plain ones included (`BoundedNodeQueueIsEmptyTest.sc.log`);
  access modes have to be read from the `jmm` log.
- Litmus runs report more consistent explorations than outcomes (`SerializedExecutionContextLitmusTest`: 2528 against 2484,
  `NodeQueueIsEmptyLitmusTest`: 160 against 157); the explorations without an outcome were not investigated.

## Notes
- The `jmm` graph of F2 shows akka's `sun.misc.Unsafe` accesses with the modes of the source
  (`Write Plain` for `Node.value`/`Node.count`, `Volatile` reads and `compareAndSet` for `_enq`/`_deq`,
  `Write Release` for `_next` at `AbstractBoundedNodeQueue.java:200`), so the PASS of `AkkaBoundedNodeQueueTest` is not vacuous.
  For `AbstractNodeQueue` the only such evidence is indirect: the litmus over `SerializedSuspendableExecutionContext`
  (which extends it) explored 2723 executions of 385 events on average,
  `NodeQueueIsEmptyLitmusTest` 160 executions of 304 events on average.
- Why the queues pass, from the code: every plain field (`Node.value`, `Node.count`) is written before the node is published
  by a CAS/exchange and a release write of `next`, and is read only after a volatile read that takes its value from that publication.
  The only release-written field read by other threads is the tail of `AbstractNodeQueue` (`isEmpty`, `count`).
  For `isEmpty` a stale tail can only make the answer `false`, never a wrong `true`
  (the tail does not overtake the head, so a tail that equals the head read after it is the current tail).
  `NodeQueueIsEmptyLitmusTest` enumerates the store-buffering scenario under `jmm`:
  `{1,2,false,null=104, 1,2,true,null=51, 1,null,false,2=2}` (first poll, second poll, isEmpty after add(2), final poll).
- From reading, not tested (calling `poll` from two threads violates the documented single-consumer contract, so it would be a WRONG-TEST):
  `AbstractBoundedNodeQueue.pollNode` is unsafe for two consumers — after `casDeq(deq, next)` it copies `next.value` into `deq`
  (lines 167-170) while a second consumer may already overwrite or clear that field, losing or duplicating elements.
  Upstream knows (PR #17267, issue #17425, PR #18449 "Document NonBlockingBoundedMailbox to be single-consumer");
  the Scaladoc of `NonBlockingBoundedMailbox` says "It can't have multiple consumers, which rules out using it with
  BalancingPool (BalancingDispatcher) for instance." (`Mailbox.scala:683`).
  Yet `BoundedNodeMessageQueue` still mixes in `MultipleConsumerSemantics` (`Mailbox.scala:422`, also on `main`),
  "a marker trait for message queues which support multiple consumers, as is required by the BalancingDispatcher",
  so the requirement check of `BalancingDispatcherConfigurator` (`Dispatchers.scala:328-341`) appears not to reject the combination.
- From reading, not tested: `ControlAwareMessageQueueSemantics.hasMessages` (`Mailbox.scala:888`,
  `!(queue.isEmpty && controlQueue.isEmpty)`) is two separate emptiness checks and has the weak shape of F2.
- The Lincheck-style tests need no warm-up (JUnit constructs the test class, which loads and initialises the library classes,
  before the checker starts); the litmus tests run their program once outside the checker for the same purpose.
- `tools/classdump.py` is a JVM-free class-file reader used to check signatures and the two `getfield`s of F1.
  Upstream files fetched for comparison are in `out/upstream/`; `out/summary.txt` lists every run.
- Two compiles: the two `isEmpty` classes for `AbstractNodeQueue` (`tests/NodeQueueIsEmptyTest.kt`) were added after the first
  round of runs; the other test sources were not changed in between
  (the comment in `tests/AkkaNodeQueuesTest.kt` that calls `isEmpty` "left out" refers to that class only).
- All compiled test classes were run; nothing timed out; no call waited noticeably in the queue.
- `VERIFY.md` in this directory is the lead's. It was written at 15:57 UTC against an earlier revision of this file,
  before the rows `AkkaNodeQueueIsEmptyTest` and `NodeQueueIsEmptyLitmusTest` (both NO-FINDING) and the wording that
  refers to them were added; F1 and F2 are unchanged in substance.
