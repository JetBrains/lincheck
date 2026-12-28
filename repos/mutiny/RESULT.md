# smallrye/smallrye-mutiny — io.smallrye.reactive:mutiny:3.3.2

## Scope
JDK 17 (the default) for every run.
`hunt-fetch` also brought the two dependencies, `org.jctools:jctools-core:4.0.7` and
`io.smallrye.common:smallrye-common-annotation:2.21.1`.

The brief's starting points were checked against the fetched sources first.
They are out of date in one important way: Mutiny 3.3.2 no longer has its own queue copies.
`SpscArrayQueue`, `SpscLinkedArrayQueue` and `MpscLinkedQueue` were removed in 2023
(commit `05b98894`, "refactor!: replace old MPSC/SPSC queues with JCTools").
`io.smallrye.mutiny.helpers.queues.Queues` now returns JCTools' atomic unpadded queues (`Queues.java`, lines 6–10, 20–113).
A grep for relaxed accesses (`lazySet`, `setRelease`, `VarHandle`, …) finds only 13 call sites in Mutiny itself,
all `lazySet` on `Atomic*` objects; the rest of its concurrency is volatile fields, CAS loops, `wip` drain loops and monitors.
So most of what Mutiny can get wrong is plain interleaving, not relaxed memory.

Chosen, most valuable first (4 structures):

- `io.smallrye.mutiny.helpers.HalfSerializer` (exported, public), with its only client in the `mutiny` artifact,
  `io.smallrye.mutiny.helpers.StrictMultiSubscriber`. It is built on `Subscriptions.addFailure`, the one read-modify-write
  helper of `Subscriptions` that is not atomic (a `get` followed by a `set`).
  Contract: "a form of serialization where onNext is guaranteed to be called from a single thread but onError or
  onComplete may be called from any threads" (`HalfSerializer.java`, lines 8–9).
  `StrictMultiSubscriber` was tested only as the route by which F2 is reached; it is a thin wrapper around `HalfSerializer`.
- `io.smallrye.mutiny.subscription.SwitchableSubscriptionSubscriber`, the request arbiter of `switchOnEmpty`,
  `onFailure().recoverWithMulti`, `retry`, `retry().when`, `repeat` and `scan` with a seed (six subclasses). It keeps plain fields (`requested`,
  `unbounded`) behind a `wip` counter, a port of RxJava's `SubscriptionArbiter`. It was tested through
  `MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber`, the subclass with the smallest protocol. The tests are in the
  operator's package, because that class is package-private.
- `io.smallrye.mutiny.operators.multi.processors.UnicastProcessor` (brief), over Mutiny's default unbounded queue
  `Queues.createSpscUnboundedQueue` (JCTools `SpscUnboundedAtomicUnpaddedArrayQueue`). The consumer role of that
  SPSC queue moves between threads through the `wip` counter.
  Contract: "This processor must not be re-subscribed: it expects exactly 1 subscriber" (`UnicastProcessor.java`, line 28).
- `io.smallrye.mutiny.operators.multi.processors.BroadcastProcessor` (brief): a copy-on-write subscriber list in an
  `AtomicReference`, and a plain `Throwable failure` field (line 54). The field is written before the list is swapped
  for `TERMINATED` (lines 160–161) and read by late subscribers (line 127).

Threading roles in the tests follow Reactive Streams, which these classes implement:
upstream signals are serial (rule 1.3), so they share one non-parallel group;
`request`/`cancel` are serial (rule 2.7), so they share another group;
`HalfSerializer.onNext` is in a group of its own, and its `onError`/`onComplete` may run on any thread, as documented.

Left out:

- The JCTools queues behind `Queues`: dependency code. The first run tested JCTools' `Unsafe`-based originals;
  see Notes for whether its findings apply to the atomic twins Mutiny uses.
- `SingletonQueue` (`Queues.get(1)`): one `AtomicReference`, read with `get` and written with `lazySet`.
  All its accesses go to a single location, which is coherent, so it cannot behave differently under relaxed memory.
- The rest of `Subscriptions` (`add`, `produced`, `setIfEmpty`, `terminate`, `requestIfNotNullOrAccumulate`,
  `DeferredSubscription`): CAS loops or single atomic operations, read but not tested.
  `requestIfNotNullOrAccumulate` matches RxJava's `deferredRequest`.
- `SerializedProcessor`: every access to its plain fields is under the monitor, and it queues Java `record`s, which the
  checker cannot handle (addendum B3).
- `UniMemoizeOp`: lock-based, and it uses a `record` and a `switch` over an enum (addendum B3).
- `MultiEmitOnOp`, `MultiOnOverflowBufferOp` and `BufferItemMultiEmitter` (the users of the MPSC array queue) were read
  to see whether the first run's F01 reaches Mutiny (Notes). They were not tested.
- The other operators were not audited beyond the grep above. `helpers.spies` and `helpers.test` are
  test helpers.

## Results
All Lincheck tests use custom scenarios: the subscriber's or the upstream's log is read in the post part only (see
"Tool gaps and limitations met" for why random scenarios were not used). "not run" under `sc`/`classic`
means `hunt-run-class` did not need it, because `jmm` passed.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| HalfSerializerTest | io.smallrye.mutiny.helpers.HalfSerializer | 3 scenarios over onNext (one thread), onError, onComplete; the first, onError ∥ onComplete, failed, so the other two were not reached | FAIL | FAIL | FAIL | BUG-SC (F2) |
| HalfSerializerOutcomesLitmusTest | io.smallrye.mutiny.helpers.HalfSerializer | litmus: onError ∥ onComplete, all interleavings | n/a (litmus) | FAIL (exhausted, 12 executions) | not run | BUG-SC (F2) |
| FindingHalfSerializerDoubleCompletionTest | io.smallrye.mutiny.helpers.HalfSerializer | onNext(1) ∥ onComplete | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingStrictMultiSubscriberPlaceholderTest | io.smallrye.mutiny.helpers.StrictMultiSubscriber (over HalfSerializer) | onCompletion ∥ request(-1) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| io.smallrye.mutiny.operators.multi.SwitchIfEmptySubscriberTest | io.smallrye.mutiny.subscription.SwitchableSubscriptionSubscriber (via MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber) | 2 scenarios: switch A → B ∥ request; the first failed | FAIL | FAIL | FAIL | BUG-SC (F3) |
| io.smallrye.mutiny.operators.multi.FindingSwitchIfEmptyDoubleRequestTest | io.smallrye.mutiny.subscription.SwitchableSubscriptionSubscriber (via SwitchIfEmptySubscriber) | request(1) ∥ first onSubscribe | FAIL | FAIL | FAIL | BUG-SC (F3) |
| UnicastProcessorTest | io.smallrye.mutiny.operators.multi.processors.UnicastProcessor | 3 scenarios over onNext, onComplete, onError ∥ subscribe, request | not run | not run | PASS | NO-FINDING (first version: WRONG-TEST, see Notes) |
| BroadcastProcessorTest | io.smallrye.mutiny.operators.multi.processors.BroadcastProcessor | 3 scenarios over onNext, onComplete, onError ∥ subscribe, request, cancel | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `HalfSerializer`: an `onNext` that races with `onComplete` delivers `onComplete` twice — BUG-SC
- Test: `tests/FindingHalfSerializerDoubleCompletionTest.kt`; logs: `out/logs/FindingHalfSerializerDoubleCompletionTest.{classic,sc,jmm}.log`.
- Scenario and results (identical under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | onNext(1): void | onComplete(): void |
  | events(): next(1),complete,complete | |

- Explanation: `onComplete` stores the private `COMPLETION_PLACEHOLDER` in the container
  (`HalfSerializer.java:78` → `Subscriptions.java:152`, `:164`), wins `wip` (`:79`), and only then swaps the container
  for `TERMINATED` (`:80` → `Subscriptions.java:276`) and completes (`:81`, `:84`).
  An `onNext` in the window between `:79` and `:80` fails its CAS (`:31`), finds the placeholder (`:41`), and itself
  delivers the item and `onComplete` (`:42`–`:43`). The two `onComplete` calls run on two threads with nothing in
  between. All accesses are `Atomic*` operations; this is an ordinary interleaving.
- Contract: `HalfSerializer.java:8`–`9` ("onNext is guaranteed to be called from a single thread but onError or
  onComplete may be called from any threads"); JDK `Flow.Subscriber.onComplete`: "… after which no other Subscriber
  methods are invoked by the Subscription" (`java/util/concurrent/Flow.java`, lines 253–256 in jdk17u).
  The branch at `:41`–`:43` came with commit `8a6a069e` (PR #1516, 2024), "fix: race condition between onItem and
  onCompletion signals in HalfSerializer", so the maintainers mean this race to be handled.
  Their test `testOnNextOnCompleteRace` checks `AssertSubscriber.assertCompleted()`, and `AssertSubscriber`
  only stores the state `COMPLETED` (`AssertSubscriber.java:827`–`828`), so it cannot see a second completion.
- Hardware: not needed (plain interleaving).
- Upstream: not found (searched the issue tracker for "HalfSerializer", "completion placeholder", "onComplete called
  twice"; #1141 and PR #1144 are about dropped concurrent items). `main` is identical to 3.3.2.
- Reach: `HalfSerializer` is exported, but no class of the `mutiny` artifact uses it except `StrictMultiSubscriber`.
  Inside that class the race needs an upstream that signals `onItem` and `onCompletion` concurrently.
- Confidence: high for the behaviour; the impact depends on external users of the helper.

### F2. `StrictMultiSubscriber`/`HalfSerializer`: a failure racing with a completion delivers `HalfSerializer`'s internal completion placeholder — BUG-SC
- Tests: `tests/FindingStrictMultiSubscriberPlaceholderTest.kt`, `tests/HalfSerializerTest.kt` (first scenario),
  `tests/HalfSerializerOutcomesLitmusTest.kt`; logs under `out/logs/` with the same names.
- Scenario and results of the minimized test (identical under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | onCompletion(): void | request(-1): void |
  | events(): error(composite) | |

  `error(composite)` is `onError(CompositeException)`: its cause is the `IllegalArgumentException`, its suppressed
  exception the placeholder `new Exception("This is a completion placeholder")`.
  `HalfSerializerTest` shows the same for the bare helper (`onError() ∥ onComplete()` → `error(composite)`).
  The litmus run explores every interleaving of `HalfSerializer.onError` against `onComplete` (exhausted, 12
  executions): `error(test)` 4, `complete` 3, `error(composite)` 4, and `error(placeholder)` 1. In the last one the
  real failure is lost and the subscriber's error *is* the placeholder.
- Explanation: both terminal methods first put a value into the shared container with `Subscriptions.addFailure`
  and only then compete for `wip` (`HalfSerializer.java:62`–`64`, `:78`–`82`). `addFailure` is a `get` (`:152`) followed
  by a `set` (`:164` or `:166`), and it merges a second value into a `CompositeException` (`:166`).
  If the completion's `addFailure` (`:78`) runs after the failure's `set` and before the failure's thread takes the
  container out (`:64` → `Subscriptions.java:276`), the placeholder is merged into the pending failure. Whichever thread
  wins `wip` then delivers the composite as a failure. The completing thread compares it with the placeholder only by
  identity (`:81`–`82`); this is the minimized test's trace. The failing thread does not compare at all (`:64`); this is
  `HalfSerializerTest`'s trace.
  If both `get`s read `null`, the second `set` overwrites the first. When the placeholder's `set` comes last and the
  failing thread wins `wip`, it delivers the bare placeholder (`:64`).
  In `StrictMultiSubscriber`, `request(n <= 0)` cancels and fails on the caller's thread (`:54`–`56`, `:89`–`90`),
  while `onCompletion` comes from the upstream's thread (`:95`–`96`).
- Contract: `StrictMultiSubscriber.java:21` ("3.9: negative requests should emit an onError(IllegalArgumentException)");
  JDK `Flow.Subscription.request`: "If n is less than or equal to zero, the Subscriber will receive an onError signal
  with an IllegalArgumentException argument" (`Flow.java`, lines 273–276 in jdk17u); `HalfSerializer.java:8`–`9`
  (terminal signals from any thread). A sequential run gives `complete` or `error(IAE)` (`error(test)` for the bare helper).
- Hardware: not needed (plain interleaving).
- Upstream: not found. The placeholder came with commit `8a6a069e` (2024). The upstream test `testOnErrorOnCompleteRace`
  only asserts `assertTerminated()`. `main` is identical to 3.3.2.
- Reach: not used by the operators of the `mutiny` artifact. Mutiny's MicroProfile Reactive Streams Operators
  module wraps user subscribers in `StrictMultiSubscriber` (`reactive-streams-operators/.../WrappedSubscriber.java:28`,
  `WrappedProcessor.java:32` on `main`). There, a subscriber that sends an invalid request while the stream
  completes gets the composite.
- Confidence: high.

### F3. `SwitchableSubscriptionSubscriber.request` racing with `onSubscribe` asks the new upstream for the same demand twice — BUG-SC
- Tests: `tests/FindingSwitchIfEmptyDoubleRequestTest.kt` (first subscription), `tests/SwitchIfEmptySubscriberTest.kt`
  (switch to the alternative); logs under `out/logs/io.smallrye.mutiny.operators.multi.*`.
- Scenarios and results (identical under all three checkers; `A=2` = upstream A was asked for 2 items in total):

  | Thread 1 | Thread 2 |
  |---|---|
  | request(1): void | onSubscribe(): void |
  | log(): A=2 | |

  | Thread 1 | Thread 2 |
  |---|---|
  | onSubscribe(): void (A) | |
  | request(1): void | onSubscribe(): void (B) |
  | log(): A=0 B=2 | |

  Sequentially the first gives `A=1`, the second `A=1 B=1` or `A=0 B=1`.
- Explanation: `request` takes `wip` (`SwitchableSubscriptionSubscriber.java:156`), adds `n` to `requested`
  (`:157`–`161`), releases `wip` and runs the drain loop if needed (`:167`–`169`). Only then does it read
  `currentUpstream` and request `n` from it (`:171`–`174`). An `onSubscribe` that found `wip` taken parks its
  subscription (`:209`). The drain loop installs it and requests the whole `requested`, which already contains `n`
  (`:238`, `:253`–`276`, `:284`–`287`). Line `:171` then sees the new upstream and asks it for `n` a second time.
  The same happens if the other thread's fast path (`:192`–`206`) runs between `:167` and `:171` (by reading; the checkers
  reported the drain-loop variant). RxJava's `SubscriptionArbiter` reads the upstream before releasing the counter
  (`SubscriptionArbiter.java:126` on `3.x`). Mutiny moved the read below the drain loop in commit `d4923a7c`
  (PR #691, 2021, a fix for #689).
- Contract: JDK `Flow.Subscription.request`: "the Subscriber will receive up to n additional onNext invocations"
  (`Flow.java`, lines 276–278 in jdk17u). The class Javadoc says it "allows switching the upstream, dealing with the
  requests accordingly" (`SwitchableSubscriptionSubscriber.java:14`). `SwitchIfEmptySubscriber.onItem` forwards every item
  without a check (`MultiSwitchOnEmptyOp.java:42`–`47`), so the upstream may deliver one item more than the downstream
  asked for. The tests show the doubled demand at the upstream, not the delivery of the extra item.
- Hardware: not needed (plain interleaving).
- Upstream: not found (searched "SwitchableSubscriptionSubscriber", "switchOnEmpty request", "recoverWithMulti request",
  "more items than requested"; the hits #2140, #2211 and PRs #2195, #2218 are other operators). `main` is identical to
  3.3.2. Its last change, `f7ba59fb` (2026-11-10), touched only the invalid-request branch.
- Reach: every `switchOnEmpty`, `onFailure().recoverWithMulti`, `retry`, `retry().when`, `repeat` and `scan` (with a seed) whose
  downstream requests on another thread than the one that (re)subscribes the upstream. `MultiSwitchOnEmptyOp.subscribe`
  hands the arbiter to the downstream before it subscribes the upstream (`:26`–`27`).
- Confidence: high for the doubled demand; medium for how often the extra item reaches a consumer that fails on it.

## Tool gaps and limitations met
- No new tool gap: every failure above reproduces under `classic`, so none depends on the experimental checker.
- Random scenarios were not used. The observable of these classes is the log of signals at the far end, and a
  terminal signal or request that arrives while another thread runs the drain loop is delivered by that thread later.
  A log read during the parallel part may therefore miss a signal of an operation that has already returned. That is
  by design, but a linearizability check would report it. All logs are read in the post part.
- `HalfSerializerOutcomesLitmusTest.sc.log` contains `[WARN] Failed to get object field offset for field arg$1..3`:
  the fields the `thread { }` lambdas capture (L16 in `LINCHECK-OPEN-DEFECTS.md`). The exploration completed (exhausted),
  and the four outcomes match the hand analysis of the code.
- A PASS log carries no exploration statistics, so it is not known whether the custom scenarios of
  `UnicastProcessorTest` and `BroadcastProcessorTest` were exhausted within their 3000 invocations (first run's L4).
- `BroadcastProcessor` copies its list with `CopyOnWriteArrayList`, whose `Arrays.copyOf` the checker does not see
  (first run's L1, a possible false negative for readers of the list).

## Notes
- WRONG-TEST, fixed: the first `UnicastProcessorTest` had a third scenario `onError() ∥ request(1); cancel()`, which
  failed under all three checkers with an empty log. The request was absorbed by the failure's drain loop, and that
  loop then saw the cancellation. Reactive Streams lets a cancelled subscription stop signalling, so this is allowed.
  The scenario now has no `cancel`, and the class passes `jmm`. The old logs are kept as
  `out/logs/UnicastProcessorTest.{classic,sc,jmm}.wrong-test-v1.log`.
- First-run comparison (GUIDE-RUN2 §4). Mutiny depends on the same JCTools 4.0.7 as the first run, but uses the
  `atomic.unpadded` twins. These were not tested here.
  - F01 of the first run (`jctools-mpsc-offer`, confirmed: `MpscArrayQueue.offer` reports "full", store buffering):
    present by reading, not tested. `MpscAtomicUnpaddedArrayQueue`, the queue of `Queues.createMpscArrayQueue`, has the
    same index protocol (line numbers in `repos/jctools/sources/org/jctools/queues/atomic/unpadded/`):
    the consumer index is written with `lazySet` (`:126`), `poll` reads the producer index (`:309`) and writes the
    consumer index (`:318`), and `offer` reads the consumer index (`:226`) and returns `false` (`:230`).
    By reading, Mutiny's three users do not reach the window: `MultiOnOverflowBufferOp` (`:74`, `:185`) and
    `BufferItemMultiEmitter` (`:36`, `:121`) bound the content with an `AtomicInteger` counter, and `MultiEmitOnOp`
    with the request protocol. That counter or request is a volatile read-modify-write after the consumer's `poll`, so the
    producer's next `offer` sees the consumer's index.
  - `jctools-mpmc-peek` (`MpmcArrayQueue.peek`, UNVERIFIED in the first run): Mutiny uses no MPMC queue.
  - The first run's RxJava `SpscArrayQueue.offer` "full" candidate (judged BY-DESIGN): absent.
    Mutiny's RxJava-derived queue copies were removed in 2023, and `Queues.createSpscArrayQueue` now returns JCTools' `SpscAtomicUnpaddedArrayQueue`.
    The first run's JCTools `SpscArrayQueue` (Unsafe version) passed `jmm`.
- 12 of the 18 `hunt-*` calls were used: 1 fetch, 2 compiles, 9 runs. No herd or jcstress test, because there is no
  relaxed-memory candidate.
