# line/armeria — com.linecorp.armeria:armeria:1.43.1

JDK 17. 10 of the 18 `hunt-*` calls used (1 fetch, 3 compiles, 6 runs); no herd, no jcstress (no relaxed-memory
candidate).

## Scope
The sources contain no relaxed access modes at all (no `lazySet`, `setRelease`, `getAcquire`, `putOrdered*` …; the
grep of `GUIDE.md` §3a finds only `Atomic*FieldUpdater`s; there is no `VarHandle` and no `Unsafe`). So the budget went to plain fields
shared between threads (§3a item 2) and check-then-act protocols (item 3), and to one CAS-only structure from the
brief:

- `internal.common.util.HttpTimestampSupplier` — the `Date` header cache of every server response: two plain fields,
  with a comment that argues the race is benign. Tested through its `@VisibleForTesting` constructor with a constant
  clock (package `com.linecorp.armeria.internal.common.util`).
- `common.stream.DefaultStreamMessage` (`StreamMessage.streaming()`, base of `HttpResponse.streaming()` /
  `HttpRequest.streaming()`) — writers on any thread (multi-producer JCTools queue, CAS'd `state`), subscriber state in
  plain fields confined to the subscriber's event loop. Tested with a test-driven `EventExecutor`
  (`tests/StreamSupport.kt`: `inEventLoop()` is true only inside `runLoop`) and a subscriber that requests everything.
- `client.circuitbreaker.NonBlockingCircuitBreaker` over `common.util.SlidingWindowCounter` (the brief's suggestion),
  with the package-private `CircuitBreakerBuilder.ticker` replaced by a manual ticker. Contract quoted for the
  custom scenarios: `CircuitState.HALF_OPEN` "Only one trial request is sent at a time" (`CircuitState.java`, line 32).

Left out, with the reason checked in `sources/`:
`ReentrantShortLock` (an unchanged `ReentrantLock` subclass), `AsyncCloseableSupport` (one CAS on a volatile int),
`WeightedRoundRobinStrategy` / `RoundRobinStrategy` (enums delegating to load balancers whose `pick()` is one
`AtomicInteger.getAndIncrement()` over immutable lists) — trivial wrappers;
`DefaultConcurrentAttributes` (per-bucket locks; keys are Netty `AttributeKey`s from a static pool);
`AbstractAsyncSelector`, `StartStopSupport`, `WeightedRandomLoadBalancer`, `DefaultEndpointSelector` (lock-based);
`GracefulShutdownSupport` (plain `lastResTimeNanos` published through a `LongAdder`, which the checker mis-models,
addendum B1.4); `DefaultRequestLog`, `DefaultConcurrencyLimit`, `DefaultAsyncLoader`, `DefaultUnloggedExceptionsReporter`
(need a `RequestContext`, an event loop or `CommonPools` thread pools); `RateLimitingSampler` (`System.nanoTime()`);
racy single-check caches (`MediaType`, `ServerPort.hashCode`/`toString`) — each reads the field once into a local, which
is safe for immutable values.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingHttpTimestampEmptyTest | com.linecorp.armeria.internal.common.util.HttpTimestampSupplier | custom: currentTimestamp() ‖ currentTimestamp(), constant clock | FAIL | FAIL | FAIL | BUG-SC (F1) |
| DefaultStreamMessageTest | com.linecorp.armeria.common.stream.DefaultStreamMessage | 3 custom scenarios of tryWrite / tryClose(cause) / subscribe / runLoop, 500 invocations each | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| FindingStreamWriteAfterCloseTest | com.linecorp.armeria.common.stream.DefaultStreamMessage | custom: tryWrite(1) ‖ tryClose(cause); subscribe, runLoop | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingStreamWriteAfterCompleteTest | com.linecorp.armeria.common.stream.DefaultStreamMessage | custom: tryWrite(1) ‖ tryClose(); subscribe, runLoop | FAIL | not run | not run | BUG-SC (F2) |
| NonBlockingCircuitBreakerTest | com.linecorp.armeria.client.circuitbreaker.NonBlockingCircuitBreaker (+ SlidingWindowCounter) | onSuccess / onFailure / tryRequest / circuitState / tick; 2 custom + 8 random scenarios | FAIL | FAIL | FAIL | BY-DESIGN (F3) |

`HttpTimestampSupplier` has one operation, so its finding test is also its structure test. `DefaultStreamMessageTest`
first ran with 5000 invocations per scenario: TIMEOUT (120 s) under all three checkers, classic having passed
scenarios 1 and 2 (logs kept as `out/logs/DefaultStreamMessageTest.*.inv5000-timeout.log`). The circuit-breaker test
passes both custom scenarios (two `tryRequest()` after the open window: exactly one `true`; two rotating failures
after a success) and the first random scenario under all three checkers, then fails on the second random one (scenario 4 of 10, F3).

## Findings

### F1. `HttpTimestampSupplier.currentTime()` returns an empty `Date` value to a caller that races with the first update — BUG-SC
- Test: `tests/FindingHttpTimestampEmptyTest.kt`, logs:
  `out/logs/com.linecorp.armeria.internal.common.util.FindingHttpTimestampEmptyTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (classic; clock constant at nanoTime 1,000,000,000 and 2023-11-14T22:13:20.5Z; sc and jmm
  report the same results with the threads swapped):

  | Thread 1 | Thread 2 |
  |---|---|
  | currentTimestamp(): *(empty string)* | currentTimestamp(): Tue, 14 Nov 2023 22:13:20 GMT |

- Explanation: the cache is two plain fields, `timestamp = ""` and `nextUpdateNanos` (`HttpTimestampSupplier.java`,
  lines 57–58). The constructor sets `nextUpdateNanos` to the current nanoTime (line 68), so the first call updates.
  The updating thread stores the new `nextUpdateNanos` first (line 85), then formats the date and stores it
  (lines 87–88). A caller that runs in between finds `nextUpdateNanos - now > 0` (line 75) and returns the old
  `timestamp` (line 76): `""` before the first update, the previous second's date at later updates. The classic trace
  switches threads right after `RFC_1123_DATE_TIME.format(...)` and before the store of line 87. No reordering is
  needed. Because both fields are plain, the relaxed model also allows the pair to be seen out of order without a
  thread switch, so swapping the two stores alone would not fix it; one immutable holder in one field would.
- Contract: `currentTime()`: "Returns the HTTP formatted timestamp for the current time." (line 39). The class Javadoc
  allows only that "Nanosecond level precision around the border of a second has minor approximations" (lines 32–34),
  which covers the previous-second case but not `""`; the field comment claims that stale reads "will not affect the
  accuracy" (lines 52–53). The value is added as the `Date` header of server responses (`HttpHeadersUtil.java`,
  lines 74–75), enabled by default (`ServerBuilder.java`, line 238). Internal class: its own Javadoc is the contract.
- Hardware: not needed (plain interleaving).
- Upstream: not found. `HttpTimestampSupplier.java` is identical on `main` (2026-12-08). The issue search finds only
  #2196 (introduced the class; its review does not discuss the race) and #2530 (negative clock values).
- Confidence: high for the interleaving. Impact small: an empty `Date` only for responses that race with the first
  update after the class is loaded (the shared `INSTANCE` is static), i.e. concurrent first responses after startup.

### F2. `DefaultStreamMessage.tryWrite` returns `true` for an element that a concurrent `close()` drops — BUG-SC
- Tests: `tests/FindingStreamWriteAfterCloseTest.kt` (`tryClose(cause)`, all three checkers),
  `tests/FindingStreamWriteAfterCompleteTest.kt` (`tryClose()`, classic only); logs:
  `out/logs/FindingStreamWriteAfterCloseTest.{classic,sc,jmm}.log`, `out/logs/FindingStreamWriteAfterCompleteTest.classic.log`.
  Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (classic; sc and jmm identical):

  | Thread 1 | Thread 2 |
  |---|---|
  | write(1): true | close(): true |
  | subscribe(): void | |
  | runLoop(): closed | |

  `write` is `tryWrite`, `close` is `tryClose(cause)`, `runLoop` returns the subscriber's signals. With `tryClose()`
  the last line is `runLoop(): complete`. Sequentially the answer is `1,closed` (write first) or `write(1): false`.
- Explanation: `tryWrite` reads the volatile `state` (`isOpen()`, `AbstractStreamWriter.java`, line 59;
  `DefaultStreamMessage.java`, line 117) and only then adds the element (`AbstractStreamWriter.java`, line 64 →
  `DefaultStreamMessage.java`, lines 251 and 324). `tryClose(cause)` / `tryClose()` / `close()` CAS the state
  `OPEN → CLOSED` and add a close event to the same multi-producer queue (lines 487–488, 470–471, 451–453). In the
  classic trace the writer passes the check, enters the queue's `offer`, and the closer runs completely: the close
  event takes the first slot, the element the second. The subscriber stops at the close event (lines 383–390),
  signals `onError(cause)` (`CancellableStreamMessage.java`, line 274) or `onComplete()` (line 262), and
  `cleanupObjects` releases the element (`DefaultStreamMessage.java`, lines 318, 499–526). Nothing is leaked; the
  element is lost after `tryWrite` reported it as accepted. The same code serves `HttpResponse.streaming()`
  (`DefaultHttpResponse` extends `DefaultStreamMessage` without overriding `tryWrite`).
- Contract: `StreamWriter.tryWrite`: "The written object will be transferred to the Subscriber." and "@return true if
  the specified object has been scheduled for publication. false if the stream has been closed already."
  (`StreamWriter.java`, lines 90–94); `close()`: "Subscriber#onComplete() will be invoked to signal that the
  Subscriber has consumed the stream completely." (lines 127–128). No sentence says that write and close may come
  from different threads; the multi-producer queue (`DefaultStreamMessage.java`, line 112) and the CAS-guarded state
  imply it. The first run's `vertx-outbound-queue-close` (F48) is the same check-then-add shape.
- Hardware: not needed (plain interleaving).
- Upstream: not found in the issue search; `DefaultStreamMessage.java` and `AbstractStreamWriter.tryWrite` are
  identical on `main` (2026-12-08).
- Confidence: high for the interleaving; medium on the contract (concurrent write/close is implied, not documented).

### F3. `SlidingWindowCounter` counts a failure that loses the bucket-rotation CAS one update early — BY-DESIGN
- Test: `tests/NonBlockingCircuitBreakerTest.kt`, logs:
  `out/logs/com.linecorp.armeria.client.circuitbreaker.NonBlockingCircuitBreakerTest.{classic,sc,jmm}.log`.
- Minimized scenario (all three checkers; threshold "more than 50% failures", minimum 1 request, 10 ns windows):

  | Thread 1 | Thread 2 |
  |---|---|
  | tick(): void | |
  | failure(): void | failure(): void |
  | state(): OPEN | |

  Sequentially the first failure rotates the empty initial bucket (count 0/0) and the second only increments the new
  bucket, so the state stays `CLOSED`.
- Explanation: both failures find the bucket expired (`SlidingWindowCounter.java`, line 98) and build a new bucket
  holding their failure (lines 106–107). The CAS winner offers the old bucket and sums the reservoir (lines 110–115);
  the loser offers its own bucket "as an instant bucket to the reservoir not to lose event" (lines 118–120), and the
  winner's iteration includes it. The sum (0 successes, 1 failure) exceeds the threshold and the breaker opens
  (`NonBlockingCircuitBreaker.java`, lines 104–111).
- Contract: none violated. `counterUpdateInterval` "Sets the interval that a circuit breaker can see the latest
  accumulated count of events" (`CircuitBreakerBuilder.java`, line 174): the counts are periodic statistics, and the
  instant bucket is there on purpose. The event is counted, only one update earlier than in a sequential run.
- Confidence: high that this is the intended approximation.

## Tool gaps and limitations met
- `DefaultStreamMessageTest`, first custom scenario (a writer that writes and closes while the subscriber subscribes
  and runs its event loop): the event-structure checker does not finish it, under `sc` or `jmm`, within 120 s at 5000
  invocations or 150 s at 500 invocations, while `classic` runs all three scenarios at 500 invocations in 53 s. Not
  reduced further (budget); either slow exploration of the JCTools queue plus the synchronized task queue, or a hang.
  Recorded as TIMEOUT.
- `FindingStreamWriteAfterCompleteTest` was run with `classic` only: `tryClose()` adds the static `SUCCESSFUL_CLOSE`
  event, an object created outside the scenario (addendum B3). The other stream tests use `tryClose(cause)` with a
  fresh cause for that reason.
- The stream logs contain `[WARN] Failed to get object field offset for field arg$1` (fields of lambdas captured by
  `executor.execute(...)`); the runs complete normally.

## Notes
- Copies of first-run structures: Armeria shades JCTools 4.0.7 (`dependencies.toml` of tag `armeria-1.43.1`, line 67)
  — the version of the first run — as `com.linecorp.armeria.internal.shaded.jctools`. The shaded jar contains
  `MpscArrayQueue`, so the first run's `jctools-mpsc-offer` (F01) is present in the copy by version (not re-tested),
  but no Armeria source uses `MpscArrayQueue`: Armeria uses `MpscChunkedArrayQueue` (`DefaultStreamMessage`),
  `NonBlockingHashMap` (`ExceptionSampler`) and `NonBlockingHashSet` (`Server`). Caffeine is shaded at 2.9.3
  (line 20); the first run's `caffeine-put-get` (F05) was found in 3.3.1 and was not checked in 2.9.3.
- Test helpers: `tests/StreamSupport.kt` (`ManualEventLoop`, `RecordingSubscriber`, `CloseCause`) are created inside
  every invocation; no Netty singleton (`ImmediateEventExecutor.INSTANCE`) is touched by the tests.
- Not run: a `NonBlockingCircuitBreaker` state-machine test without counting. Reading the code, a success reported
  for a HALF_OPEN trial while another thread starts the next trial loses its CAS (`NonBlockingCircuitBreaker.java`,
  line 87) and the breaker stays HALF_OPEN; `CircuitState.HALF_OPEN` says a trial that "doesn't complete within a
  certain time" is replaced, so this looks by design. Unverified.
