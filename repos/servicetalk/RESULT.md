# apple/servicetalk — io.servicetalk:servicetalk-concurrent-api:0.42.68 (+ servicetalk-concurrent-internal:0.42.68)

JDK 17. Both artifacts were fetched with `hunt-fetch` (`coordinates.txt`); the closure brings jctools-core 4.0.7.

## Scope
ServiceTalk's concurrency code uses no relaxed access modes: there is no `lazySet`, `putOrdered*`, `setRelease`,
`getAcquire`/`getOpaque` or `VarHandle` in either module (grep over `sources/`). Everything goes through `volatile` fields
and `Atomic*FieldUpdater`s. Relaxed memory can only matter where a **plain field** is handed between threads. So I chose
the hand-off protocols that do this, and the freshest drain logic:

1. `io.servicetalk.concurrent.api.SequentialSubscription` (package-private; used by `OnErrorResumePublisher`,
   `RedoPublisher`, `RedoWhenPublisher`, `ConcatPublisher` and `PublisherSwitchMap`).
   It was rewritten in this very release (apple/servicetalk#3677, 2026-10-20, "preserve demand across overlapping
   subscription switches"). It is a `tryAcquireLock`/`releaseLock` drain lock, a
   `pendingSubscription` mailbox and a Dekker-style `cancelled`/`switchDrainer` hand-off. Two counters are plain:
   `sourceRequested` (line 63, drain owner only) and `sourceEmitted` (line 65). The subscriber thread writes
   `sourceEmitted` (`++sourceEmitted`, line 213) and the drain owner reads it on another thread
   (`sourceRequested = sourceEmitted`, line 161). The comment says "Publishing the next subscription also publishes
   this count to the drain".
2. `io.servicetalk.concurrent.internal.DelayedSubscription`. The real `Subscription` is stored in a plain field
   (`subscription`, line 40; written at line 63) between two CASes of `requested`, and read after `requested ==
   SUBSCRIPTION_SET`.
3. `io.servicetalk.concurrent.internal.ConcurrentSubscription`. It has a re-entrant lock keyed by `Thread.getId()`
   (`ConcurrentUtils.tryAcquireReentrantLock`) that parks the demand of losing callers in `pendingDemand`. All its
   accesses are volatile or CAS, so this is a §3a item 4 test of the plain-interleaving logic.
4. `io.servicetalk.concurrent.api.PublisherProcessor`, the class behind `Processors.newPublisherProcessor(4)`. Producers
   call `onNext`/`onComplete`, the subscriber calls `request`/`cancel`. This covers the processor's own `emitting`
   drain lock, the plain `fatalError` field ("visible via emitting", line 63) and the plain `terminated` field. It also
   covers the processor's `DelayedSubscription` and `ConcurrentSubscription`, and the JCTools
   `MpscChunkedUnpaddedArrayQueue` (ordered stores) that `PlatformDependent.newMpscQueue` returns. The processor is
   subscribed through `handleSubscribe` (same package), which skips the `AsyncContext` wrapping of `subscribe`.

Threading contracts used (quoted):
- `SequentialSubscription`: "Callers must only switch after the previous source has terminated, or after they
  cancelled it, and the previous source must no longer call itemReceived(). Subscriber signals must be serialized, but
  a previous request callback may still be unwinding on another thread." (line 125). `itemReceived`: "Only can be
  called in the Subscriber thread!" (line 210). So `request`/`cancel` form one non-parallel group (downstream, rule 2.7)
  and `switchTo`/`itemReceived` form another (upstream).
- `DelayedSubscription.delayedSubscription`: "This method can only be called a single time and subsequent calls will
  result in cancel() being call on delayedSubscription" (line 44). Its `request`/`cancel` are serial (rule 2.7).
- `ConcurrentSubscription`: "This class prevents concurrent invocation of Subscription methods and preserves the
  Reactive Streams, 2.7 rule when there is a possibility of concurrency" (line 28). Any thread may call any method.
- `Processors.newPublisherProcessor` (`Processors.java:74-80`): "provides all the expected API guarantees when used as
  a PublisherSource but does not expect the same guarantees when used as a PublisherSource.Subscriber. As an example,
  users … can call any of the PublisherSource.Subscriber methods concurrently and/or multiple times". So producer
  operations have no group, and `request`/`cancel` are the subscriber's group.

How the tests check. Demand legitimately reaches a source later than `request(n)` returns, because the drain can be
owned by the other thread. `SequentialSubscription.switchTo` even documents "If a later call replaces next before a
drain picks it up, next receives no calls" (line 130). So a linearizability check on snapshots would fail by design.
Instead, every operation returns `Unit`, and each custom scenario ends with a `check()` actor in the post part. That
actor asserts the documented invariants once the threads are quiescent, and returns `"ok"` or the violated invariants
with the observed state.
- No source sees overlapping calls (rule 2.7) or an invalid `request(n)`.
- `SequentialSubscription`: "any pending requested items, i.e. items requested via request(long) and not received via
  itemReceived(), will be requested from the next Subscription" (line 41). So the current source got exactly
  `requested − items emitted by earlier sources`. Also "If this Subscription is cancelled, then the current
  Subscription and any Subscription that becomes current later via switchTo(Subscription) will be cancelled"
  (line 45), and no source is cancelled without `cancel()`. A recording source emits an item (`itemReceived()`) only
  when it has received unmet demand.
- `DelayedSubscription`: the first target got all the demand, or was cancelled if `cancel()` was called. Every later
  target was cancelled and got no demand.
- `ConcurrentSubscription`: the wrapped subscription got exactly the requested demand, or was cancelled.
- `PublisherProcessor`: signals arrive serially, and each producer's items arrive once and in order. If not
  cancelled, `min(requested, pushed)` items arrive. `onComplete` arrives exactly when it was signalled and all items
  were requested.

Before the checker starts, every `@Test` method exercises the classes once (`warmUp()`). This way class
initialisation and lambda linkage do not happen inside the explored executions.

Left out:
- `ThreadInterruptingCancellable`: rewritten in this release (#3637). It needs `Thread.interrupt()`/`Thread.interrupted()`
  on the checker's own threads and a `Thread.yield()` busy-wait. Neither is modelled.
- `ClosableConcurrentStack` with `SingleProcessor`, `CompletableProcessor` and `CancellableStack`: `push`/`close` are a
  CAS Treiber stack, and `relaxedRemove`, the only plain-write path, is documented as "Best effort removal". Left out
  for budget.
- `ConcurrentTerminalSubscriber`: deprecated. Its plain `terminalNotification` is published by the state CAS, and
  the comments allow racing overwrites.
- `MulticastPublisher`/`MulticastLeafSubscriber`, `PublisherFlatMapMerge`/`Single` and the `TaskBasedAsync*`
  operators: they need full operator pipelines, executors and `AsyncContext`.
- `DelayedCancellable`, `SequentialCancellable` and `CompositeCancellable`: a single atomic field each.
- `FlowControlUtils`: pure functions.
- `AsyncCloseables`: needs executors.

## Results
All test classes use custom scenarios only (two threads, 1–3 operations each, one `check()` in the post part). The
budget is in invocations per scenario.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SequentialSubscriptionTest (3 scenarios × 300) | io.servicetalk.concurrent.api.SequentialSubscription | request, cancel / switchTo, emit (itemReceived) | PASS (run explicitly) | not run | PASS | NO-FINDING |
| SequentialSubscriptionSwitchesTest (2 scenarios × 300) | io.servicetalk.concurrent.api.SequentialSubscription | same, cancel vs two switches; item between switches | PASS (run explicitly) | not run | PASS | NO-FINDING |
| DelayedSubscriptionTest (2 × 400) | io.servicetalk.concurrent.internal.DelayedSubscription | delayedSubscription / request, cancel | not run | not run | PASS | NO-FINDING |
| ConcurrentSubscriptionTest (2 × 500; sc with 2 × 1000) | io.servicetalk.concurrent.internal.ConcurrentSubscription | request, cancel (any thread) | not run | PASS (1000/scenario) | PASS | NO-FINDING |
| PublisherProcessorTest (2 × 100; classic and sc with 2 × 300) | io.servicetalk.concurrent.api.PublisherProcessor (+ DelayedSubscription, ConcurrentSubscription, JCTools MpscChunkedUnpaddedArrayQueue) | onNext, onComplete / request, cancel | PASS (300/scenario) | TIMEOUT (300/scenario) | PASS | NO-FINDING |

Logs (`out/logs/`):
- current runs: `io.servicetalk.concurrent.api.<Class>.<method>.log`;
- `attempt1-large-scenarios/`: first `SequentialSubscriptionTest` with 3000 invocations and 5–6 parallel actors per
  scenario, where all three checkers were TIMEOUT at 120 s;
- `attempt2-1000-invocations/`: `ConcurrentSubscriptionTest` at 1000 invocations, sc PASS and jmm TIMEOUT. The sc log
  is also kept at top level, because it is the only sc run;
- `attempt3-300-invocations/`: `PublisherProcessorTest` at 300 invocations, classic PASS and sc/jmm TIMEOUT at 170 s.
  The classic log is also kept at top level.

## Findings
None. No checker reported a failure in any run.

Reading the code supports the passes. Every plain field is handed over through a volatile or CAS access on both sides:
- `sourceEmitted` (`SequentialSubscription.java:213`) is written before the subscriber thread's volatile write of
  `pendingSubscription` (line 134). The drain reads it at line 161 only after it took that subscription with the
  `getAndSet` of line 159.
- `DelayedSubscription.subscription` is written at line 63, before the CAS to `SUBSCRIPTION_SET` at line 64.
- `PublisherProcessor.fatalError` is written before the CAS of `emitting` (`ConcurrentUtils.tryAcquireLock`). If the
  lock is busy, the losing thread's CAS to `PENDING` is read by the owner's `getAndSet` in `releaseLock`.
- The `cancelled`/`switchDrainer` store-buffering hand-off of `SequentialSubscription` (lines 104/112 against
  153/188) uses volatile accesses on both sides.

## Tool gaps and limitations met
- No new tool gap: no crash, no replay error, no false failure.
- Speed ([L26](../../LINCHECK-OPEN-DEFECTS.md#l26)). The event-structure checker needed about 50 ms per execution on
  `ConcurrentSubscription`, and over 0.5 s per execution on `PublisherProcessor`, whose operations run through JCTools,
  two drain locks and a `DelayedSubscription`. The first scenario sizes (3000 invocations, 5–6 actors) were TIMEOUT
  under all three checkers. The invocation budgets in the table are what fitted into 100–170 s. Lincheck prints no
  exploration statistics on a pass (L27), so I do not know whether any scenario's execution space was exhausted.
  The passes cover the explored executions, not necessarily all of them.
- `PublisherProcessorTest` `sc` was TIMEOUT (300 invocations per scenario). It was not run again after the
  100-invocation `jmm` pass, because a `jmm` pass needs no `sc` run.

## Notes
- JCTools (`GUIDE-RUN2.md` §4): ServiceTalk carries no JCTools copy. It depends on jctools-core 4.0.7, the version
  the first run tested, and creates its queues through `io.servicetalk.utils.internal.PlatformDependent`. I read that
  file from the upstream tag, because it is in servicetalk-utils-internal, which `hunt-fetch` fetched as a jar without
  sources; the copy is in `scratch-upstream/PlatformDependent.java`. ServiceTalk does not use the first run's
  `jctools-mpsc-offer` structure (`MpscArrayQueue`). Its only bounded MPSC queue is `MpscChunkedUnpaddedArrayQueue`, in
  `PublisherProcessorSignalHolders`. There, every item offer is preceded by a CAS on the holder's `buffered` counter.
  That CAS reads from the consumer's `decrementAndGet`, which comes after its `poll`, so a stale consumer index cannot
  make an item offer look "full". The F1 shape is therefore not exposed for items. I did not check terminal offers
  separately. Every other queue ServiceTalk uses is unbounded.
- Not a concurrency issue, not tested, recorded only as a reading note. Signals offered after the processor has
  terminated are never consumed: `pending` is `Long.MIN_VALUE`, and `tryConsumeTerminal` only peeks. The Javadoc allows
  calling the `Subscriber` methods "multiple times", but enough redundant `onComplete`/`onError` calls (on the order of
  the queue's capacity: `maxBuffer + 1`, rounded up by JCTools) would make `offerSignal` throw `QueueFullException`
  (`AbstractPublisherProcessorSignalsHolder.java:90-93`).
- Hunt-script budget: 17 of 18 calls used: 2 fetches, 5 compiles, 8 runs of `hunt-run-class`/`hunt-run` (including
  the timed-out attempts above), and 2 explicit `classic` runs of the two `SequentialSubscription` classes.
