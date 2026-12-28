# reactor/reactor-core — io.projectreactor:reactor-core:3.8.8

## Scope
Chosen, most valuable first:

- `reactor.util.concurrent` queues behind the public `Queues` factory (`SpscArrayQueue`, `SpscLinkedArrayQueue`,
  `MpscLinkedQueue`, `Queues.OneQueue`): slots and indices are published with `lazySet` (release writes) and
  read with volatile reads — the code where relaxed memory can differ from SC.
  The classes are package-private, so these tests live in package `reactor.util.concurrent`;
  the finding tests go through the public `Queues.get(n)`.
  Threading contract (`Queues` Javadoc: "Queue utilities and suppliers for 1-producer/1-consumer ready queues";
  `unboundedMultiproducer()`: "an unbounded queue suitable for multi-producer/single-consumer (MPSC) scenarios"):
  producer-side and consumer-side operations are bound to non-parallel groups.
- `Sinks` (`Sinks` Javadoc: "these sinks are thread safe in the sense that they will detect concurrent access
  and fail fast on one of the attempts"): one emitting thread (Reactive Streams rule 1.3) against a subscriber
  that subscribes, requests and cancels from another thread (rule 2.7: request/cancel serially; rule 3.5:
  `cancel` must be thread-safe).
  `Sinks.many().multicast().directBestEffort()` (`SinkManyBestEffort`, plain `error` field),
  `Sinks.many().unicast().onBackpressureError()` (`SinkManyUnicastNoBackpressure`),
  `Sinks.many().unicast().onBackpressureBuffer(queue)` (`SinkManyUnicast`: `lazySet` queue + `wip` drain loop),
  and the guard of all default sinks, `SinksSpecs.AbstractSerializedSink`
  (`LOCKED_AT.lazySet(this, currentThread)` with a correctness argument in a source comment), through `Sinks.one()`.
- `Disposables.composite()` (lock + volatile flag, unsynchronized `size()`): tests written, **not run** (machine time).

Left out: `reactor.core.scheduler.*` (thread pools, wall-clock time), `reactor.util.context` (immutable),
operators (need a pipeline, out of budget; their `lazySet` uses were listed but not analysed),
`Operators.addCap/produced/terminate/set/replace` and `Disposables.swap()` (CAS loops on volatile fields only),
`Sinks.many().replay()` / `multicast().onBackpressureBuffer()` (read, not tested: `tryEmitError` stores the error
before the subscriber array is swapped to `TERMINATED`; the unbounded replay buffer publishes plain slots through
a volatile `size`), `currentSubscriberCount()` ("best effort peek") and `Scannable` attributes.

## Results
Random tests: 30 scenarios, 2 threads × 2 operations (3 for `SinkManyUnicastNoBackpressureTest`), 1 before, 1 after,
up to 3000 executions each. Finding tests: one custom scenario, up to 10,000 executions.
Litmus tests: outcome assertions over two programs each, explored exhaustively.
JDK 17. "not run" means not run (the machine was shared; the run budget was cut).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| reactor.util.concurrent.SpscArrayQueueTest | reactor.util.concurrent.SpscArrayQueue (capacity 2) | offer, poll, peek | not run | PASS | FAIL | BUG-JMM-SB (F1) |
| reactor.util.concurrent.SpscLinkedArrayQueueTest | reactor.util.concurrent.SpscLinkedArrayQueue (link size 8) | offer, poll, peek; 2 custom scenarios across an array link | not run | not run | PASS | NO-FINDING |
| reactor.util.concurrent.MpscLinkedQueueTest | reactor.util.concurrent.MpscLinkedQueue | offer, poll, peek; 1 custom scenario with 2 producers | not run | not run | PASS | NO-FINDING |
| reactor.util.concurrent.OneQueueTest | reactor.util.concurrent.Queues.OneQueue | offer, poll, peek | not run | not run | not run | not run |
| SinkManyBestEffortTest | reactor.core.publisher.SinkManyBestEffort via `Sinks.many().multicast().directBestEffort()` | tryEmitNext, tryEmitError, tryEmitComplete, subscribe | FAIL | FAIL | FAIL | BUG-SC (F2) |
| SinkManyUnicastNoBackpressureTest | reactor.core.publisher.SinkManyUnicastNoBackpressure via `Sinks.many().unicast().onBackpressureError()` | tryEmitNext, tryEmitComplete, tryEmitError, subscribe, request, cancel | FAIL | FAIL | FAIL | BUG-SC (F3) |
| SerializedSinkLitmusTest | reactor.core.publisher.SinksSpecs.AbstractSerializedSink (SinkOneSerialized + SinkOneMulticast) via `Sinks.one()` | litmus: two racing tryEmitValue; the same with a re-entrant subscriber | not run | not run | PASS (exhaustive: 24 and 40 executions) | NO-FINDING |
| SinkManyUnicastDrainLitmusTest | reactor.core.publisher.SinkManyUnicast via `Sinks.many().unicast().onBackpressureBuffer(queue)` | litmus: emit+complete vs subscribe+request; two emits vs two requests | not run | not run | PASS (exhaustive: 162 and 376 executions) | NO-FINDING |
| CompositeDisposableTest | reactor.core.Disposables.ListCompositeDisposable via `Disposables.composite()` | add, remove, dispose, isDisposed | not run | not run | not run | not run |
| CompositeDisposableSizeTest | same, with the unsynchronized `size()` | add, remove, size | not run | not run | not run | not run |
| FindingSpscArrayQueueOfferFullTest | reactor.util.concurrent.SpscArrayQueue via `Queues.get(8)` | custom scenario | PASS | PASS | FAIL | BUG-JMM-SB (F1) |
| FindingSinkBestEffortErrorReplayTest | reactor.core.publisher.SinkManyBestEffort | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingSinkUnicastCancelNpeTest | reactor.core.publisher.SinkManyUnicastNoBackpressure | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingSinkUnicastSubscribeNpeTest | reactor.core.publisher.SinkManyUnicastNoBackpressure | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingSpscArrayQueueNegativeSizeTest | reactor.util.concurrent.SpscArrayQueue via `Queues.get(8)` | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F4, low severity) |

## Findings

### F1. The bounded SPSC queue of `Queues.get(n)` reports "full" although completed `poll`s have made room, while the consumer finds it empty — BUG-JMM-SB
- Test: `tests/FindingSpscArrayQueueOfferFullTest.kt` (public API, capacity 8),
  log: `out/logs/FindingSpscArrayQueueOfferFullTest.jmm.log`.
  Also found by the random test on capacity 2: `out/logs/reactor.util.concurrent.SpscArrayQueueTest.jmm.log`.
  Hardware: `jcstress/hunt/ReactorSpscOfferFullPublicApi.java`,
  `jcstress/reactor/util/concurrent/ReactorSpscOfferFullCap2.java`, log: `out/logs/jcstress.ReactorSpscOfferFull.log`.
- Scenario and results (`Queues.get(8)`, 7 of 8 slots taken):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0..6): true (7 calls) | |
  | poll(): 0 | offer(7): true |
  | poll(): 1 | offer(8): false |
  | poll(): 2 … poll(): 6 | |
  | poll(): null | |

  The eighth `poll()` returning `null` puts `offer(7)` after all seven polls; `offer(8)` then finds one element
  in a queue of eight and must succeed. No sequential order explains `false`.
  Random test, capacity 2: `offer(1): true` initially; then `offer(1): true, offer(-1): false` against
  `poll(): 1, peek(): null`.
- Explanation (`sources/reactor/util/concurrent/SpscArrayQueue.java`):
  `poll` clears its slot with a release write, `lazySet(offset, null)` (line 69), and a later `poll` reads the
  next slot with a volatile read, `get(offset)` (line 67).
  `offer` fills its slot with a release write, `lazySet(offset, e)` (line 57), and the next `offer` reads the
  slot it wraps around to, `if (get(offset) != null) return false;` (lines 54–55).
  Store buffering: consumer writes slot 0 then reads slot 7, producer writes slot 7 then reads slot 0, and no
  store is followed by a StoreLoad barrier. In the graph the producer's read `T1:24` of `SpscArrayQueue#2[0]`
  takes its value from the initial `offer` (`rf: T0:12`) although the consumer's `Write Release … write=null`
  (`T0:112`) is later in coherence order, and the consumer's read `T0:209` of `SpscArrayQueue#2[7]` takes the
  initial `null` (`rf: T-1:0`) although the producer wrote the slot (`T1:11`).
  All accesses are `AtomicReferenceArray`/field-updater calls the checker models; no fences are involved.
- Contract: `Queues`: "Queue utilities and suppliers for 1-producer/1-consumer ready queues adapted for various
  given capacities"; `Queues.get`: "@return an unbounded or bounded Queue Supplier".
  The class adds no Javadoc to `offer`, so `java.util.Queue.offer` applies: "Inserts the specified element into
  this queue if it is possible to do so immediately without violating capacity restrictions … Returns true if the
  element was added to this queue, else false". Nothing documents a spurious `false`.
- Hardware: reproduced on this x86-64 machine (2 CPUs) with jcstress.
  `Queues.get(8)`: `true, true` (8th poll empty, 2nd offer full) in 2,212,801 of 175,978,662 samples (1.26%);
  capacity 2: 16,778,196 of 206,904,372 samples (8.11%).
- Upstream: not found in issues or pull requests; `SpscArrayQueue.java` on `main` is identical to 3.8.8.
- Confidence: high that the behaviour is real. Medium that the maintainers call it a bug: the contract is the
  inherited `Queue.offer` sentence, and — by reading the code, not tested — reactor's own uses do not turn it into
  an observable error (operators replenish demand through a volatile `requested` after polling, which orders the
  consumer's slot clears before the producer's next `offer`; a sink over such a queue can answer `FAIL_OVERFLOW`
  in this window, but its drain loop re-polls after a volatile `wip` update, so no contradiction is visible).
  It concerns code that uses the queue returned by `Queues.get(n)` directly.

### F2. `directBestEffort()` sink: a subscriber arriving while `tryEmitError` runs receives `onComplete` instead of `onError` — BUG-SC
- Test: `tests/FindingSinkBestEffortErrorReplayTest.kt`,
  logs: `out/logs/FindingSinkBestEffortErrorReplayTest.classic.log`, `.sc.log`, `.jmm.log`
  (found first by `SinkManyBestEffortTest`).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | tryEmitError(): OK | subscribe(): complete |

  (`subscribe()` returns the terminal signal the new subscriber has received when `Flux.subscribe` returns.)
- Explanation (`sources/reactor/core/publisher/SinkManyBestEffort.java`): `tryEmitError` first publishes the
  terminated state, `SUBSCRIBERS.getAndSet(this, TERMINATED)` (line 172, volatile), and only then stores the
  error, `this.error = error;` (line 178, plain field).
  `subscribe` → `add` reads `subscribers == TERMINATED` (lines 234–235), then `Throwable e = error;` (line 216)
  and calls `wrapped.onComplete()` when it is `null` (lines 217–222).
  The classic checker's interleaving: `subscribers.getAndSet(…)`, switch, `subscribe(): complete`
  (`error ➜ null`, `wrapped.onComplete()`), switch back, `error = RuntimeException#1`.
  Under the JMM the window is wider (the plain write is never ordered before the reader), but the outcome is
  already an SC one.
- Contract: `Sinks.Many.tryEmitError`: "Try to fail the sequence, generating an onError signal";
  `EmitResult.OK`: "Has successfully emitted the signal". The source comment on the field:
  "Stores the error that terminated this sink, for immediate replay to late subscribers".
- Hardware: not run (plain interleaving; the mature checker reproduces it over real memory).
- Upstream: known, not fixed in 3.8.8 — open pull request #4480 "Fix JMM visibility bug in
  SinkManyBestEffort#tryEmitError" (2026-11-12, unmerged) describes exactly this window; `main` is identical
  to 3.8.8. By inspection, not run: `directAllOrNothing()` is the same class, and the deprecated
  `DirectProcessor.tryEmitError` has the same order (lines 178/184).
- Confidence: high.

### F3. `unicast().onBackpressureError()` sink: `tryEmitNext` / `tryEmitComplete` / `tryEmitError` throw `NullPointerException` when the subscriber cancels or subscribes concurrently — BUG-SC
- Tests: `tests/FindingSinkUnicastCancelNpeTest.kt`, `tests/FindingSinkUnicastSubscribeNpeTest.kt`,
  logs: `out/logs/FindingSinkUnicastCancelNpeTest.classic.log`, `out/logs/FindingSinkUnicastSubscribeNpeTest.classic.log`
  (and `.sc.log`, `.jmm.log`); found first by `SinkManyUnicastNoBackpressureTest`
  (`tryEmitError(): NullPointerException | subscribe(): void`).
- Scenarios and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | subscribe(): void (unbounded demand) | |
  | tryEmitNext(1): NullPointerException | cancel(): void |

  | Thread 1 | Thread 2 |
  |---|---|
  | tryEmitComplete(): NullPointerException | subscribe(): void |
  | received(): "" (the subscriber is never terminated) | |

- Explanation (`sources/reactor/core/publisher/SinkManyUnicastNoBackpressure.java`; `state` and `actual` are
  both volatile, but are read and written as two separate steps):
  - cancel: `tryEmitNext` reads `switch (state)` = `SUBSCRIBED` (line 117), `requested` (line 121), then
    `this.actual` (line 125) and calls `actualSubscriber.onNext(t)` (line 127). `cancel()` in between does
    `STATE.getAndSet(this, State.CANCELLED) == State.SUBSCRIBED` → `actual = null;` (lines 102–103).
    Trace: `state ➜ SUBSCRIBED`, switch, `cancel()`, `actual ➜ null`, `CoreSubscriber.onNext(1): threw
    NullPointerException at …SinkManyUnicastNoBackpressure.java:127`.
  - subscribe: `subscribe` sets `STATE.compareAndSet(this, State.INITIAL, State.SUBSCRIBED)` (line 83) before
    `this.actual = wrapped;` (line 89). `tryEmitComplete` in between wins
    `STATE.compareAndSet(this, s, State.TERMINATED)` (line 174), reads `this.actual` = `null` (line 175) and
    throws at `actualSubscriber.onComplete()` (line 177); `tryEmitError` likewise (lines 148–151).
    The sink is now `TERMINATED` and the subscriber, which then gets `onSubscribe`, never receives a terminal signal.
  The code states the violated invariant itself:
  `assert actualSubscriber != null : "actual subscriber can not be null in SUBSCRIBED state";`.
- Contract: `EmitResult`: "it is possible to emit a signal and obtain an "OK" status even if an in-flight
  cancellation is happening. This is due to the async nature of these actions: producer emits while consumer can
  interrupt independently" — the documented outcomes of the race are `OK` or `FAIL_CANCELLED`.
  `tryEmitComplete`: "Try to terminate the sequence successfully, generating an onComplete signal. The result of
  the attempt is represented as an EmitResult". Reactive Streams 3.5: `Subscription.cancel` "MUST be thread-safe".
- Hardware: not run. `jcstress/hunt/ReactorUnicastCancelNpe.java` is written for the cancel race but was not run.
- Upstream: not found in issues or pull requests; `main` is identical to 3.8.8.
- Confidence: high for both races under plain interleavings (three checkers agree, the mature one with a
  line-exact trace). What would raise it further: the jcstress run above.

### F4. `SpscArrayQueue.size()` returns -1 and `isEmpty()` returns false for an empty queue — BUG-SC (low severity)
- Test: `tests/FindingSpscArrayQueueNegativeSizeTest.kt`,
  logs: `out/logs/FindingSpscArrayQueueNegativeSizeTest.classic.log`, `.sc.log`, `.jmm.log`.
- Scenario and results (`Queues.get(8)`, empty):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | poll(): 1 |
  | | size(): -1 |
  | | isEmpty(): false |

  (classic; `sc`/`jmm` report the same scenario with `size(): -1`, `isEmpty(): true`.)
- Explanation (`sources/reactor/util/concurrent/SpscArrayQueue.java`): `offer` makes the element visible in its
  slot (`lazySet(offset, e)`, line 57) before it advances the index (`PRODUCER_INDEX.lazySet(this, pi + 1)`,
  line 58). `poll` takes the element from the slot (line 67) and advances `consumerIndex` (line 70) in between.
  Then `size()` computes `(int)(pi - ci)` = 0 − 1 (lines 93–98) and `isEmpty()` evaluates
  `producerIndex == consumerIndex` = (0 == 1) (line 83). Plain interleaving; no relaxed memory needed.
  JCTools, which the class says it is based on, documents this state ("consumerIndex > producerIndex: due to
  consumer FastFlow like implementation discovering the element before the counter is updated") and guards it
  (`sanitizedSize`: `if (size < 0) return 0`; `isEmpty`: `lvConsumerIndex() >= lvProducerIndex()`); the port
  dropped both guards. `SpscLinkedArrayQueue.isEmpty()/size()` use the same arithmetic (lines 192 and 196–205;
  by inspection, not run).
- Contract: no Javadoc of its own; `java.util.Collection.size`: "Returns the number of elements in this
  collection", `isEmpty`: "Returns true if this collection contains no elements". I claim only the range
  violation (a negative count, and "non-empty" for a queue whose only element has been polled), not exactness.
- Hardware: not run (plain interleaving).
- Upstream: not found.
- Confidence: high that it happens; low to medium that it matters: by reading the code (not tested), reactor's
  drain loops poll first and re-check after a volatile `wip` update, so they tolerate the transient; visible
  effects are `Scannable.Attr.BUFFERED` values of -1 and direct users of the queue.

## Tool gaps and limitations met
- The event-structure checker prints `[WARN] Failed to get object field offset for field arg$1` / `arg$2`
  whenever the code under test allocates a capturing lambda; results did not seem affected.
- Under `Model.SC` the execution graph labels plain accesses `Volatile` (the plain `SinkManyBestEffort.error`
  write is `Write Volatile` in the sc log, `Write Plain` in the jmm log), and exception stack traces in sc/jmm
  reports have no line numbers (`Unknown Source`); the classic report has them.
- The scenario generator cannot restrict an operation to the post part, so "final state" checks of asynchronous
  protocols (queue-drain delivery) had to be litmus programs instead of random Lincheck scenarios.
- Machine contention: script calls waited between a few seconds and 12 minutes, two foreground calls exceeded
  the 10-minute limit of my shell and were continued by the harness; `sc`/`classic` of four passing classes and
  three whole classes were not run.

## Notes
- No test failed for a reason of its own. Design decisions that avoid wrong tests: subscribing and requesting are
  separate operations for the unicast sink (otherwise the legal "subscribed, no demand" answer `FAIL_OVERFLOW`
  looks non-linearizable); "what the subscriber received" is not an operation of the random tests, because
  `onNext` after `cancel` and delivery by whichever thread holds `wip` are by design.
- `SinkSupport.kt` runs every code path once before a checker is attached (`ReactorWarmUp`), so class loading and
  static initialisers of reactor (loggers, hooks, context-propagation detection) are not part of the explored
  executions.
- `jmm` PASS without an `sc` run (SpscLinkedArrayQueue, MpscLinkedQueue, the two litmus classes): the relaxed
  model explores a superset of the SC executions, so these are reported as NO-FINDING; `sc` and `classic` were
  not run for them.
- Candidates from reading the source, not tested, not verified: `NextProcessor.dispose()` writes `error` after
  `SUBSCRIBERS.getAndSet(this, TERMINATED)` (lines 408–410, the F2 pattern, internal class behind
  `Mono.share()`); `ListCompositeDisposable.size()` reads the plain `resources` field and the `LinkedList`
  without the lock while `dispose()` sets `disposed = true` before `resources = null` (the tests for it exist,
  `CompositeDisposableTest.kt`, and were not run); `Operators.MonoSubscriber.cancel()` reads the plain `value`
  before any volatile access, so a value stored by a racing `complete` may be neither delivered nor discarded.
  Missing for each: a test run and a contract check.
- `out/upstream/` holds the three `main`-branch files used for the "identical to 3.8.8" comparison.
