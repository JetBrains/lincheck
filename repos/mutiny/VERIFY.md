# Verification — smallrye/smallrye-mutiny (io.smallrye.reactive:mutiny:3.3.2)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `HalfSerializer`: `onNext` racing with `onComplete` delivers `onComplete` twice (BUG-SC) | REAL-BUG (BUG-SC, high) | Source of `HalfSerializer`/`Subscriptions` re-read; contract in the class Javadoc and in the maintainers' own race test; reach (only `StrictMultiSubscriber`, which needs an upstream breaking RS 1.3 for this race); `classic` re-run FAIL; upstream `main` identical, commit `8a6a069e` checked |
| F2. `StrictMultiSubscriber`/`HalfSerializer`: failure racing with completion delivers the internal completion placeholder (BUG-SC) | REAL-BUG (BUG-SC, high) | Source re-read; `classic` re-run FAIL (composite); new verifier test isolates the bare-placeholder outcome through `StrictMultiSubscriber`, `classic` FAIL; reach through the published `mutiny-reactive-streams-operators` 3.3.2 (`WrappedSubscriber`, `WrappedProcessor`) checked on `main` |
| F3. `SwitchableSubscriptionSubscriber.request` racing with `onSubscribe` requests the same demand twice (BUG-SC) | REAL-BUG (BUG-SC, high) | Source re-read; `classic` re-run FAIL (`A=2`); new verifier test with Mutiny's own items source shows the downstream receiving `next(1),next(2),complete` after `request(1)`, `classic` FAIL; RxJava original and the 2021 regression commit `d4923a7c` (PR #691) checked |

Not candidates, agreed: `UnicastProcessorTest` and `BroadcastProcessorTest` (NO-FINDING).
The first `UnicastProcessorTest` (`onError() ∥ request(1); cancel()`, empty log) is a wrong test as the agent says:
a `request` does not promise delivery before a later `cancel`, so the drain loop may stop on the cancellation.

## Common ground

- Threading roles of the tests follow Reactive Streams. RS 1.3 makes the *signals to a subscriber*
  (`onSubscribe`, `onNext`, `onError`, `onComplete`) serial; RS 2.7 makes the *calls on a subscription*
  (`request`, `cancel`) serial among themselves. A `request` concurrent with an upstream signal is legal.
  F2 and F3 race a subscription call against an upstream signal; only F1 races two upstream-side signals, and it does
  so under `HalfSerializer`'s own documented relaxation of RS 1.3.
- Mutiny's API: `module-info.java` exports `io.smallrye.mutiny.helpers`, but the package is **not** in the list of
  packages Mutiny's API-compatibility check covers (`implementation/revapi.json` on `main` lists `io.smallrye.mutiny`,
  `groups`, `helpers.spies`, `helpers.test`, `infrastructure`, `operators`, `operators.multi.processors`,
  `subscription`, `tuples`, `unchecked`). So `HalfSerializer` and `StrictMultiSubscriber` count through their users:
  in the `mutiny` artifact only `StrictMultiSubscriber` uses `HalfSerializer`, and only the published
  `mutiny-reactive-streams-operators` module (Maven Central, 3.3.2, released with `mutiny` 3.3.2) uses
  `StrictMultiSubscriber`: `WrappedSubscriber.java:28` (used by `SubscriberStageFactory.java:41`, i.e. `.to(subscriber)`)
  and `WrappedProcessor.java:32` (used by `Engine.java:84`). `SwitchableSubscriptionSubscriber` is in
  `io.smallrye.mutiny.subscription` (covered API) and is reached by public operators.
- All three are plain interleavings of `Atomic*` operations and plain fields guarded by a `wip` counter.
  No relaxed-memory reasoning is involved; herd and jcstress are not needed. None of the addendum §B1/§B3 artefacts
  applies: the failures reproduce under `classic` (real memory, real JDK classes); the only static objects
  (`COMPLETION_PLACEHOLDER`, `Subscriptions.TERMINATED`, `Infrastructure.MULTI_INTERCEPTORS`) are immutable and only
  compared by identity or iterated.
- Upstream: latest release on Maven Central is 3.3.2; `HalfSerializer.java`, `StrictMultiSubscriber.java`,
  `Subscriptions.java`, `SwitchableSubscriptionSubscriber.java` and `MultiSwitchOnEmptyOp.java` on `main` are
  byte-identical to the 3.3.2 sources. Issue search ("HalfSerializer", "placeholder", "StrictMultiSubscriber",
  "SwitchableSubscriptionSubscriber", "switchOnEmpty request", "recoverWithMulti request", "more items than requested")
  found only unrelated items (#1141, #1144, #1436, #2140, #2195, #2211, #2218); none of the 15 open issues/PRs is
  related. Two more searches hit the unauthenticated rate limit.

## F1. `HalfSerializer`: an `onNext` that races with `onComplete` delivers `onComplete` twice

**Source** (`sources/io/smallrye/mutiny/helpers/HalfSerializer.java`, `Subscriptions.java`).
`onComplete` stores `COMPLETION_PLACEHOLDER` with `addFailure` (`HalfSerializer.java:78` → `Subscriptions.java:152`
get, `:164` set), takes `wip` (`:79`, `getAndIncrement` returns 0), and only then swaps the container for
`TERMINATED` (`:80` → `Subscriptions.java:276`) and completes (`:81`, `:84`).
`onNext` in that window fails its CAS (`:31`), reads the placeholder (`:41`) and delivers the item and `onComplete`
itself (`:42`–`:43`), with no ownership of `wip`. Two `onComplete` calls follow, one per thread.
The agent's explanation is correct; the classic trace switches inside `terminate`, before its `getAndSet`.

**Contract.** `HalfSerializer.java:8`–`9`: "a form of serialization where `onNext` is guaranteed to be called from a
single thread but `onError` or `onComplete` may be called from any threads" — exactly the concurrency of the test
(one `onNext` thread, one completing thread). JDK `Flow.Subscriber.onComplete` (`Flow.java:253`–`256`, jdk17u):
"... after which no other Subscriber methods are invoked by the Subscription"; `Flow.java:212`–`214`: subscriber methods
"are invoked in strict sequential order for each Subscription". The maintainers mean this race to be handled:
commit `8a6a069e` (PR #1516, 2024-02) is titled "fix: race condition between onItem and onCompletion signals in
HalfSerializer" and added the branch at `:41`–`:43`; their `HalfSerializerTest.testOnNextOnCompleteRace` runs
`onNext` and `onComplete` on two threads but checks `assertCompleted()`, and `AssertSubscriber.onCompletion` only
sets `state = COMPLETED` (`AssertSubscriber.java:827`–`828`), so a second completion is invisible to it.

**Reach (the caveat).** Inside Mutiny the only caller is `StrictMultiSubscriber.onItem`/`onCompletion`
(`StrictMultiSubscriber.java:84`, `:96`), both driven by the one upstream. With an RS-compliant upstream they are
serial (RS 1.3), so this race needs an upstream that breaks RS 1.3 — the situation `StrictMultiSubscriber`
("Ensures that the events between the upstream and downstream follow the Reactive Streams specification",
`:16`–`17`) and `HalfSerializer`'s concurrent-`onNext` detection (`:45`–`47`) exist for. Direct users of the helper
get the race with the documented threading. I keep REAL-BUG because the helper breaks its own Javadoc and the
behaviour its fix commit targets; the lead may weigh the narrow reach.

**Evidence.** `FindingHalfSerializerDoubleCompletionTest`: agent's `classic`, `sc`, `jmm` all FAIL with
`events(): next(1),complete,complete`; my `classic` re-run FAIL with the same result (`out/verify-logs/`).

**Severity: high** — the terminal notification is delivered twice, from two threads without ordering; the
serialization the helper provides is broken. No data is lost.

**Upstream.** Not found. Introduced by `8a6a069e` (PR #1516); `main` identical to 3.3.2.

## F2. `StrictMultiSubscriber`/`HalfSerializer`: an invalid request racing with the upstream's completion delivers the internal completion placeholder

**Source.** `StrictMultiSubscriber.request(n <= 0)` cancels and fails on the caller's thread
(`StrictMultiSubscriber.java:54`–`56` → `MultiSubscriber.onError` → `onFailure`, `:89`–`90`); `onCompletion` comes
from the upstream (`:95`–`96`). Both terminal methods of `HalfSerializer` first write the shared container with the
non-atomic `Subscriptions.addFailure` (get at `Subscriptions.java:152`, set at `:164` or `:166`) and only then
compete for `wip` (`HalfSerializer.java:62`–`64`, `:78`–`82`). Two interleavings, both seen under `classic`:

1. *Composite* (agent's test): failure stored (`:164`), then the completion's `addFailure` reads it and stores
   `CompositeException(IAE, placeholder)` (`:166`); the completing thread wins `wip` (`:79`), takes the composite
   (`:80`), compares by identity only (`:81`) and calls `onError(composite)` (`:82`); the request thread's
   `getAndIncrement` returns 1 (`:63`).
2. *Bare placeholder* (verifier's test): the completion's `addFailure` reads `null` (`:152`); the request thread stores
   the IAE (`:164`) and wins `wip` (`HalfSerializer.java:63`); the completion's `set` (`:164`) overwrites the IAE with
   the placeholder; the request thread takes the placeholder out (`:64` → `:276`) and calls `onError(placeholder)`
   without any identity check. The downstream's only signal is `onError(Exception("This is a completion
   placeholder"))`: both the completion and the `IllegalArgumentException` are lost.

**Contract.** `StrictMultiSubscriber.java:21`: "3.9: negative requests should emit an
onError(IllegalArgumentException)"; JDK `Flow.Subscription.request` (`Flow.java:273`–`276`, jdk17u): "If n is less
than or equal to zero, the Subscriber will receive an onError signal with an IllegalArgumentException argument";
`HalfSerializer.java:8`–`9` allows `onError`/`onComplete` from any thread. The threading is RS-legal: `request` is a
subscription call (RS 2.7 only serialises `request`/`cancel` among themselves) and `onCompletion` is the upstream's
only signal. Sequentially the downstream gets `complete` or `error(IAE)`.

**Reach.** `mutiny-reactive-streams-operators` 3.3.2 wraps the user's subscriber in `StrictMultiSubscriber`
(`WrappedSubscriber.java:28`, `WrappedProcessor.java:32` on `main`). The trigger is a user subscriber that sends
`request(n <= 0)` on its own thread while the stream completes. Before PR #1516, `AbstractMulti.subscribe` wrapped
every foreign `Flow.Subscriber` in `StrictMultiSubscriber`; 3.3.2 uses `MultiSubscriberAdapter` there.

**Evidence.** `FindingStrictMultiSubscriberPlaceholderTest`: agent's three checkers FAIL with `error(composite)`; my
`classic` re-run FAIL, same result. `VerifyStrictMultiSubscriberBarePlaceholderTest` (new; post operation returns
`"error(placeholder)"` only for the bare outcome, `"other"` for everything else): `classic` FAIL with
`outcome(): error(placeholder)`. The agent's `HalfSerializerOutcomesLitmusTest.sc.log` (exhausted, 12 executions)
counts `error(test)` 4, `error(composite)` 4, `error(placeholder)` 1, `complete` 3 for the bare helper.

**Severity: high** — the stream's terminal notification is wrong: the completion (or the IAE) is lost and replaced by
an internal marker exception, bare or wrapped.

**Upstream.** Not found. The race came with `8a6a069e` (PR #1516, 2024-02): before it, `onComplete` did not write the
container. `HalfSerializerTest.testOnErrorOnCompleteRace` only asserts `assertTerminated()`. `main` identical to 3.3.2.

## F3. `SwitchableSubscriptionSubscriber`: a request racing with a new upstream's `onSubscribe` is passed on twice

**Source** (`sources/io/smallrye/mutiny/subscription/SwitchableSubscriptionSubscriber.java`). `request` takes `wip`
(`:156`), adds `n` to the plain field `requested` (`:157`–`161`), releases `wip` and runs `drainLoop` if another thread
came by (`:167`–`168`), and only then reads `currentUpstream` and requests `n` from it (`:171`–`173`).
An `onSubscribe` that finds `wip` taken parks its subscription (`:209`, `:213` → `:225`); the drain loop installs it
(`:238`, `:273`) and requests the whole `requested`, which already contains `n` (`:253`–`265`, `:274`–`276`,
`:284`–`287`); then `:171` sees the new upstream and requests `n` again. The fast-path variant also exists by reading:
an `onSubscribe` that runs `:192`–`206` between `:167` and `:171` requests `requested` (`:199`, `:206`), and `:173`
adds `n` again. RxJava's `SubscriptionArbiter.request` reads `actual` before releasing the counter
(`SubscriptionArbiter.java:126` on `3.x`, verified); Mutiny moved the read below the drain loop in `d4923a7c`
("Protect UniToMultiPublisher from re-subscriptions when concurrent requests happen", PR #691, 2021-09, fixes #689).
The agent's explanation is correct.

**Contract.** JDK `Flow.Subscription.request` (`Flow.java:276`–`278`, jdk17u): "Otherwise, the Subscriber will receive
up to n additional onNext invocations (or fewer if terminated)"; RS 1.1 (total `onNext` ≤ total requested); class
Javadoc `SwitchableSubscriptionSubscriber.java:14`: "allows switching the upstream, dealing with the requests
accordingly". The concurrency is RS-legal and designed for: `request` is a subscription call that may run on the
downstream's thread while the upstream side subscribes (the `pendingSubscription`/`missedRequested` paths exist only
for this). `MultiSwitchOnEmptyOp.subscribe` hands the arbiter to the downstream (`:26`) before subscribing the
upstream (`:27`), and the switch to the alternative runs on the completing upstream's thread (`:50`–`53`).

**Reach.** Public operators built on the class: `onCompletion().ifEmpty().switchTo(...)` (`MultiIfEmpty.java:108`,
`:122`), `onFailure().retry()` (`MultiRetry.java:85`, `:83`), `onFailure().recoverWithMulti`
(`MultiOnFailureResumeOp`), `Uni.repeat()` (`UniRepeat.java:90`), `onItem().scan(seed, …)` (`MultiOnItem.java:397`).
A typical trigger: a retry or switch resubscribes on the upstream's thread while a downstream such as `emitOn`
replenishes demand from its executor (`MultiEmitOnOp.java:209`).

**Evidence.** `FindingSwitchIfEmptyDoubleRequestTest` (first subscription): agent's three checkers FAIL `log(): A=2`;
my `classic` re-run FAIL, same result. `SwitchIfEmptySubscriberTest` (switch): agent's `classic` FAIL `A=0 B=2`.
`VerifySwitchOnEmptyOverDeliveryTest` (new; `A` subscribed, then `A` completes empty and the switch subscribes
`CollectionBasedMulti(1, 2)` — the source behind `Multi.createFrom().items(1, 2)` — while the downstream calls
`request(1)`): `classic` FAIL with `events(): next(1),next(2),complete` (sequentially always `next(1)`). The trace
needs one thread switch, right after `request`'s CAS at `:156`.

**Severity: high** — backpressure is broken: the downstream receives more items than it requested (RS 1.1); a bounded
consumer such as `emitOn` fails on queue overflow (`MultiEmitOnOp.java:105`, not tested).

**Upstream.** Not found; regression since `d4923a7c` (Mutiny 1.x, 2021). `main` identical to 3.3.2; its last change to
the file touched only the invalid-request branch (per the agent; not re-checked).

## Runs made by the verifier

All from `.`, logs in `repos/mutiny/out/verify-logs/` (6 of 10 `hunt-*` calls; no jcstress, no herd):

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/mutiny` (adds the two `Verify*` tests) | compiled 11 files |
| 2 | `hunt-run … FindingHalfSerializerDoubleCompletionTest classic 120` | FAIL `next(1),complete,complete` |
| 3 | `hunt-run … FindingStrictMultiSubscriberPlaceholderTest classic 120` | FAIL `error(composite)` |
| 4 | `hunt-run … VerifyStrictMultiSubscriberBarePlaceholderTest classic 120` | FAIL `error(placeholder)` |
| 5 | `hunt-run … io.smallrye.mutiny.operators.multi.FindingSwitchIfEmptyDoubleRequestTest classic 120` | FAIL `A=2` |
| 6 | `hunt-run … io.smallrye.mutiny.operators.multi.VerifySwitchOnEmptyOverDeliveryTest classic 120` | FAIL `next(1),next(2),complete` |

Explanations and stories: `explanations/F1.md`–`F3.md` corrected in place (F1: reach sentence, "at the same time"
removed; F2: bare-placeholder interleaving through `StrictMultiSubscriber` added, reach module named; F3: the
downstream over-delivery shown by the new test replaces the untested claim). `stories/F1.json`–`F3.json` match the
`classic` logs and pass `--check-story` (0 problems each). Upstream files fetched for reading are under
`out/verify-scratch/`.
