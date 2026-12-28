# ReactiveX/RxJava — io.reactivex.rxjava3:rxjava:3.1.12

## Scope
JDK 17 (the default) for every run, jcstress included.

Chosen, most valuable first:

- The three `lazySet`-based queues: `io.reactivex.rxjava3.operators.SpscArrayQueue` and `SpscLinkedArrayQueue`
  (public since 3.1.1, "for writing advanced operators within and outside RxJava") and
  `io.reactivex.rxjava3.internal.queue.MpscLinkedQueue`.
  Threading contracts from the class Javadoc ("A Single-Producer-Single-Consumer queue…",
  "A multi-producer single consumer unbounded queue"): producer-only and consumer-only operations are bound to
  non-parallel groups. `isEmpty()`/`size()` were tested separately, called by the consumer thread only.
- `io.reactivex.rxjava3.subjects.UnicastSubject`: the only place found where a `lazySet` is followed by a check of
  another thread's flag and the result is visible through a documented thread-safe method (`hasObservers()`).
- `io.reactivex.rxjava3.subjects.ReplaySubject` (unbounded buffer) and
  `io.reactivex.rxjava3.internal.util.VolatileSizeArrayList` (behind `TestObserver.values()`):
  a non-thread-safe `ArrayList` read by other threads below a volatile size.
- `CompositeDisposable` and `BehaviorSubject` tests were written but **not run** (see Notes).

Left out:

- The several hundred operators: not tested and not audited.
  I only went through the `lazySet` call sites that a grep lists (229 lines in 96 files) to pick targets.
- Schedulers (real thread pools, wall-clock time), the time-bound `ReplaySubject` (clock), the processors
  (twins of the subjects).
- `SerialDisposable`, `SequentialDisposable`, `DisposableHelper`, `AtomicThrowable`, `HalfSerializer`,
  `BackpressureHelper`, `QueueDrainHelper` from the brief: dropped for budget, not read in detail.
- `AppendOnlyLinkedArrayList`, `OpenHashSet`: plain containers without a thread-safety promise.

## Results
Random runs: 30 scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 3000 executions each.
"not run" under `classic` means `hunt-run-class` did not need it (`sc` passed).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SpscArrayQueueTest | io.reactivex.rxjava3.operators.SpscArrayQueue (capacity 2) | offer, poll | not run | PASS | FAIL | BUG-JMM-SB (F1) |
| SpscLinkedArrayQueueTest | io.reactivex.rxjava3.operators.SpscLinkedArrayQueue | offer, poll, peek; custom scenario over the island link | not run | PASS | PASS | NO-FINDING |
| MpscLinkedQueueTest | io.reactivex.rxjava3.internal.queue.MpscLinkedQueue | offer, poll, isEmpty | not run | PASS | PASS | NO-FINDING |
| SpscArrayQueueIsEmptyTest | io.reactivex.rxjava3.operators.SpscArrayQueue (capacity 8) | offer, poll, isEmpty | FAIL | PASS | PASS | BY-DESIGN (see F3; `sc`/`jmm` miss it, limitation L3) |
| SpscLinkedArrayQueueSizeTest | io.reactivex.rxjava3.operators.SpscLinkedArrayQueue | offer, poll, isEmpty, size | FAIL | FAIL | FAIL | BUG-SC for size (F3), BY-DESIGN for isEmpty |
| UnicastSubjectDisposeLitmusTest | io.reactivex.rxjava3.subjects.UnicastSubject | litmus: subscribe ∥ dispose, then hasObservers | n/a (litmus) | PASS | FAIL | BUG-JMM-SB (F2) |
| ReplaySubjectUnboundedTest | io.reactivex.rxjava3.subjects.ReplaySubject (`create(1)`) | onNext, getValue, hasValue, getValues | not run | PASS | PASS | NO-FINDING by the checker; candidate C1 not verified (TOOL-GAP L1) |
| VolatileSizeArrayListTest | io.reactivex.rxjava3.internal.util.VolatileSizeArrayList | add, size, first, last | not run | FAIL | not run | TOOL-GAP (L2: checker crash) |
| CompositeDisposableTest | io.reactivex.rxjava3.disposables.CompositeDisposable | add, remove, delete, size, clear, dispose, isDisposed | not run | not run | not run | not run |
| BehaviorSubjectLitmusTest | io.reactivex.rxjava3.subjects.BehaviorSubject | litmus: onNext ×2 ∥ subscribe | n/a (litmus) | not run | not run | not run |
| FindingSpscArrayQueueOfferFullTest | io.reactivex.rxjava3.operators.SpscArrayQueue | custom scenario | PASS | PASS | FAIL | BUG-JMM-SB (F1) |
| FindingUnicastSubjectStaleObserverTest | io.reactivex.rxjava3.subjects.UnicastSubject | custom scenario | PASS | PASS | FAIL | BUG-JMM-SB (F2) |
| FindingSpscLinkedArrayQueueNegativeSizeTest | io.reactivex.rxjava3.operators.SpscLinkedArrayQueue | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingSpscArrayQueueIsEmptyTest | io.reactivex.rxjava3.operators.SpscArrayQueue | custom scenario | FAIL | FAIL | FAIL | BY-DESIGN (see F3) |
| SpscArrayQueueIsEmptyLogProbeTest | io.reactivex.rxjava3.operators.SpscArrayQueue | SpscArrayQueueIsEmptyTest with scenario logging | FAIL | PASS | not run | diagnostic for L3 |
| ToolGapArraysCopyOfTest | checker probe, not RxJava | litmus | n/a (litmus) | PASS | `jmmExplicitCopy` PASS, `jmmArraysCopyOf` FAIL, `jmmArrayListGrow` FAIL | TOOL-GAP (L1) |

## Findings

### F1. `SpscArrayQueue.offer` reports "full" although a completed `poll` made room, while that consumer's next `poll` reports "empty" — BUG-JMM-SB
- Test: `tests/FindingSpscArrayQueueOfferFullTest.kt`, log: `out/logs/FindingSpscArrayQueueOfferFullTest.jmm.log`
  (also found by the random run, `out/logs/SpscArrayQueueTest.jmm.log`);
  hardware: `jcstress/RxSpscArrayQueueOfferFull.java`, `out/logs/jcstress.RxSpscArrayQueueOfferFull.log`.
- Scenario and results (capacity 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | poll(): 0 | offer(1): true |
  | poll(): null | offer(2): false |

  `poll(): null` means the queue was empty after the first poll, so `offer(1)` came later,
  so `offer(2)` found one element in a queue of two — yet it returned `false`. No sequential order explains it.
- Explanation: the consumer clears its slot with a release write
  (`soElement(offset, null)`, `SpscArrayQueue.java:103` → `lazySet`, `:135`)
  and in its next `poll` reads the following slot (`lvElement(offset)`, `:98` → `get`, `:139`).
  The producer fills that following slot with a release write (`soElement(offset, e)`, `:81` → `:135`)
  and in its next `offer` reads the first slot (`lvElement`, `:75` and `:77`) and returns `false` (`:78`).
  This is store buffering: neither `lazySet` is followed by a StoreLoad barrier,
  so each thread can read the other's slot before the other's store is visible.
  In the graph the consumer's read of slot 1 takes its value from `Init`
  and the producer's reads of slot 0 from the initial `offer`, although both newer writes were issued earlier.
- Contract: class Javadoc — "…and adjusted to comply with Queue.offer semantics with regards to capacity";
  `SimpleQueue.offer` — "@return true if successful, false if the value was not enqueued likely due to reaching the
  queue capacity"; `SimpleQueue.poll` — "Tries to dequeue a value (non-null) or returns null if the queue is empty."
  One of the two answers is wrong. The word "likely" leaves the maintainers room to call it a documentation matter.
- Hardware: reproduced on this x86-64 machine with jcstress:
  `true, true` (poll saw empty, offer saw full) in 21,637,379 of 204,368,821 samples (10.59%).
- Upstream: not found in the issue tracker (searched "SpscArrayQueue offer", "SpscArrayQueue lazySet", "SpscArrayQueue");
  the code is unchanged on the `3.x` and `4.x` branches.
- Confidence: high that the behaviour is real. Unknown whether it matters inside RxJava:
  operators turn `offer() == false` into a `MissingBackpressureException`
  (`FlowableObserveOn.java:113`, `FlowableOnBackpressureBuffer.java:100`),
  but I did not check whether any operator can reach the window; no operator was tested.
  It certainly concerns direct users of the public queue class.

### F2. `UnicastSubject.hasObservers()` stays `true`, and the observer stays referenced, after the only observer was disposed — BUG-JMM-SB
- Test: `tests/FindingUnicastSubjectStaleObserverTest.kt`, log: `out/logs/FindingUnicastSubjectStaleObserverTest.jmm.log`;
  litmus: `tests/UnicastSubjectDisposeLitmusTest.kt`
  (`sc`: 10 executions, exhausted, none stale; `jmm`: 11 executions, exhausted, 1 stale);
  hardware: `jcstress/RxUnicastSubjectStaleObserver.java`, `jcstress/RxUnicastSubjectStaleObserverAligned.java`,
  `out/logs/jcstress.RxUnicastSubjectStaleObserver.log`.
- Scenario and results (`dispose()` disposes the `Disposable` the observer received in `onSubscribe`,
  `true` = it had received it; `hasObservers()` runs after both threads finished):

  | Thread 1 | Thread 2 |
  |---|---|
  | subscribe(): void | dispose(): true |
  | hasObservers(): true | |

- Explanation: `subscribeActual` publishes the observer with a release write and only then looks at the flag:
  `downstream.lazySet(observer); // full barrier in drain` (`UnicastSubject.java:287`), `if (disposed)` (`:288`, volatile
  read, sees `false`), then `drain()` whose `wip.getAndIncrement()` (`:453`) returns 1, so it leaves.
  `dispose()` does `disposed = true` (`:540`, volatile), `downstream.lazySet(null)` (`:544`),
  `wip.getAndIncrement() == 0` (`:545`), `downstream.lazySet(null)` (`:546`).
  The graph orders the writes to `downstream` as null (`:544`) → null (`:546`) → observer (`:287`):
  the subscriber's store is still in its store buffer when it reads `disposed == false`
  and reaches memory after both of the disposer's stores.
  This is the "R" shape (store then load in one thread, store then store in the other); it needs only a store buffer.
  The "full barrier in drain" the comment relies on comes after the `disposed` check.
  The Flowable twin uses a volatile write at the same place: `downstream.set(s)` (`UnicastProcessor.java:482`).
  Nothing is delivered afterwards (`disposed` and the never-released `wip` prevent it);
  the damage is the wrong `hasObservers()` (`:483`) and the retained observer that the `lazySet(null)` calls exist to drop.
- Contract: `Subject` — "All methods except the onSubscribe, onNext, onError and onComplete are thread-safe";
  `hasObservers()` — "Returns true if the subject has any Observers. The method is thread-safe.";
  `UnicastSubject` — "…relaying events live to this single Observer until this UnicastSubject terminates or the
  Observer disposes."
- Hardware: reproduced on this x86-64 machine with jcstress, public API only.
  Natural variant (the disposer spins for the `Disposable`, then disposes):
  `true, true` in 18,957 of 141,764,209 samples (0.013%).
  Aligned variant (the observer waits in `onSubscribe` for the disposer's go):
  158,744 of 44,210,708 samples (0.36%).
- Upstream: not found (searched issues and pull requests for "UnicastSubject hasObservers", "UnicastSubject lazySet",
  "UnicastSubject dispose race", "UnicastSubject leak"); the code is unchanged on the `3.x` and `4.x` branches.
- Confidence: high. `sc` explored the litmus exhaustively (10 executions) without the outcome and `classic` did not
  find it; `jmm` and real hardware show it.

### F3. `SpscLinkedArrayQueue.size()` returns -1 for an empty queue — BUG-SC (minor)
- Test: `tests/FindingSpscLinkedArrayQueueNegativeSizeTest.kt`,
  logs: `out/logs/FindingSpscLinkedArrayQueueNegativeSizeTest.classic.log` and `.sc.log`, `.jmm.log` (all three fail).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | poll(): 1 |
  | | size(): -1 |

- Explanation: a plain interleaving. `offer` stores the element before the producer index
  (`soElement`, `SpscLinkedArrayQueue.java:100`, then `soProducerIndex`, `:101`).
  A `poll` in between takes the element (`:143`) and advances the consumer index (`:147`) past the producer index;
  `size()` returns `(int)(currentProducerIndex - after)` (`:217`) = 0 − 1.
- Contract: `size()` — "Returns the number of elements in the queue."; the comment inside the method says
  "protection is required to ensure size is within valid range" and "the size is OVER estimated" — neither holds.
- Same cause, classified BY-DESIGN: in that window `isEmpty()` (`:224`; `SpscArrayQueue.java:109`) returns `false`
  for an empty queue (`FindingSpscArrayQueueIsEmptyTest`, `SpscLinkedArrayQueueSizeTest`: all three checkers).
  `SimpleQueue.isEmpty()` already tells callers that "it is possible this method returns false but then poll()
  returns null", although it names fused functions as the reason. A judgement call.
- Hardware: not a relaxed-memory effect; shown by the classic checker on real memory, no jcstress run.
- Upstream: not found; unchanged on `4.x`. The two internal call sites a grep finds are
  `FlowableTakeLastTimed.java:125` and `ObservableTakeLastTimed.java:97`; the first runs on the emitting thread,
  which is also the offering thread (`onNext`/`onError`/`onComplete` → `trim`), the second I did not read.
- Confidence: high that it happens, low severity.

### C1. Candidate, not verified: readers of the `ArrayList`-backed buffers can see `null` while the list grows
Not a finding: the checker could not confirm it and x86 cannot show it.

- Code: `ReplaySubject.UnboundedReplayBuffer` keeps the items in `new ArrayList<>(capacityHint)` (`ReplaySubject.java:658`);
  the emitter does `buffer.add(value); size++;` (`:663`–`:664`, `size` is volatile);
  `getValue()` does `int s = size; … b.get(s - 1)` (`:683`, `:686`), `getValues()` and `replay()` likewise (`:770`, `:785`).
  `VolatileSizeArrayList.add` does `list.add(e); lazySet(list.size());` (`:73`–`:74`), readers `size()` then `get(index)`.
  The same shape (an `ArrayList` plus `volatile int size`) is in `ReplayProcessor.java:655`–`:669`,
  `ObservableReplay.java:500`–`:504` and `FlowableReplay.java:591`–`:595`; those were not tested.
- Suspected execution: a reader that has read size `s` calls `get(i)`, `i < s`, while the emitter's next `add` grows the
  list (`elementData = Arrays.copyOf(…)`, JDK 17 `ArrayList.java:237`). The reader's plain read of `elementData` races with that write and may return
  the new array; nothing orders the copy of element `i` before the reader's read of it, so the JMM lets it see `null`:
  `getValue()` returns `null` for a non-empty subject, an observer receives `onNext(null)`.
- Contract it would violate: `ReplaySubject` — "means to read the retained/cached items in a non-blocking and
  thread-safe manner via hasValue(), getValue(), getValues() or getValues(Object[])";
  `BaseTestConsumer.values()` — "The List.size() method will return the number of items already received … in a
  thread-safe manner that can be read via List.get(int) method (index range of 0 to List.size() - 1)."
- What is missing: a model-checker run that shows it.
  `ReplaySubjectUnboundedTest` passes `jmm` because the checker does not see inside `Arrays.copyOf` (L1);
  `VolatileSizeArrayListTest` crashes the checker (L2).
  Needs store-store reordering, so no jcstress run was attempted; whether any real JVM and CPU can show it is not established.
- Upstream: issue #7543 (2023, closed) asked about exactly this unsynchronized read; the maintainer's answer
  ("updating size will ensure all previous writes to the list cells become visible") covers the writes before the size
  update, not the racing reallocation. Issue #7055 states the intended `TestObserver` contract
  ("how many items are safe to be read from any thread").

## Tool gaps and limitations met
- L1 (false negative): `Arrays.copyOf` is invisible to the checker (`java.util.Arrays` is not instrumented), so a growing
  `ArrayList` never shows a racy reader the unfilled array; `tests/ToolGapArraysCopyOfTest.kt` ({1, null} vs {1}).
- L2: checker crash ("Wow! You've caught a bug in Lincheck", `wrong number of arguments` at `MemoryLocation.kt:362`) on
  an `AtomicInteger` subclass that declares `get(int)`, single-threaded, under `sc`; `out/logs/VolatileSizeArrayListTest.sc.log`.
- L3: `sc`/`jmm` order operations of different threads by causality (`EventStructureStrategy.kt:348`), not real time:
  iteration 6 of `out/logs/SpscArrayQueueIsEmptyLogProbeTest.{classic,sc}.log` fails `classic` and passes `sc`.
- L4: a PASS log carries no exploration statistics, so it cannot be told whether the scenarios were exhausted.
- L5: machine contention — script calls waited up to about ten minutes for a slot, which is why the runs marked
  "not run" are missing.

## Notes
- `ReplaySubjectUnboundedTest`: the recorded `sc`/`jmm` PASS is from the random scenarios only;
  the two custom scenarios in the file were added afterwards and compiled but not run.
- `VolatileSizeArrayListTest`: `classic` and `jmm` were not run. `CompositeDisposableTest` and `BehaviorSubjectLitmusTest`
  were written and compiled but never run; treat them as unreviewed drafts.
- Background runs: three of my tool calls outlasted the agent harness's ten-minute foreground limit while queued
  and were moved to the background by the harness, not by me. Two finished; the third was stopped with the harness's
  task-stop, on the lead agent's instruction, after its first run (`VolatileSizeArrayListTest` `sc`) and while the
  next one was still waiting for a slot.
- WRONG-TEST avoided before running: a `ReplaySubject` operation "subscribe, dispose, return what was received" is not
  linearizable by design (delivery may continue on the emitter's thread), so it was dropped.
- The aligned jcstress variant of F2 uses only public API; the observer's wait in `onSubscribe` and the disposer's short
  pseudo-random delay only line the two threads up.
- From reading, not tested: `SpscArrayQueue.offer(E, E)` is `offer(v1) && offer(v2)` under a `// FIXME`
  (`SpscArrayQueue.java:87`–`:90`), although `SimpleQueue` documents it as "Atomically enqueue two values";
  `ObservableGroupBy.java:276` and `FlowableGroupBy.java:420` have the lazySet-then-check shape of F2
  (`actual.lazySet(…); if (cancelled.get())`); I did not look for a way to observe it.
