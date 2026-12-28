# Verification — line/armeria (com.linecorp.armeria:armeria:1.43.1, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `HttpTimestampSupplier` returns `""` while racing its first update (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source lines 52–89 (fields, initial value, write order, fast path); callers (`HttpHeadersUtil`, `CorsPolicy`); empty header values are accepted; Javadoc and field comment; classic re-run FAIL; upstream `main` identical |
| F2 `DefaultStreamMessage.tryWrite` returns `true` for an element a racing `close()` drops (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Check-then-add in `AbstractStreamWriter.tryWrite`, close CAS + enqueue, subscriber drain and `cleanupObjects`; `StreamWriter`/`StreamMessage` Javadoc, docs site, issue tracker for the threading contract; classic re-runs of both variants FAIL; upstream `main` identical |
| F3 circuit-breaker failure counted one update early (BY-DESIGN) | **BY-DESIGN** | `SlidingWindowCounter` rotation and the instant bucket; builder Javadoc and the docs site's rule for `OPEN` |
| (note) shaded JCTools 4.0.7 `MpscArrayQueue` | not a finding of this repository | Relocation to `com.linecorp.armeria.internal.shaded.jctools`; the public API check of the build; the reference scan of the jar |

Runs made: 3 `hunt-run` calls (all `classic`, logs in `out/verify-logs/`). No herd and no jcstress: both
confirmed candidates are plain interleavings.

## F1. `HttpTimestampSupplier` returns an empty `Date` value to a caller that races with the first update

**Source** (`sources/com/linecorp/armeria/internal/common/util/HttpTimestampSupplier.java`):
- lines 57–58: `private String timestamp = "";` and `private long nextUpdateNanos;`. Both are plain: no `volatile`,
  no atomics, no lock. The comment at lines 52–56 says so on purpose ("stale reads of nextUpdateNanos will cause
  extra computation of timestamp but will not affect the accuracy").
- line 45: one shared `INSTANCE`, created at class initialisation; line 68 sets `nextUpdateNanos` to the current
  `nanoTime`, so the first `currentTimestamp()` after initialisation always updates (line 75: `T0 - T1 > 0` is false).
- the update writes `nextUpdateNanos` first (line 85), then formats the date and writes `timestamp` (lines 87–88).
- the fast path (lines 75–76) returns `timestamp` as soon as `nextUpdateNanos` lies in the future.
So a caller that runs between the store of line 85 and the store of line 87 returns `""` before the first update,
and the previous second's date at every later update. No relaxed memory is needed.

**Callers.** `HttpHeadersUtil.mergeResponseHeaders` adds `HttpTimestampSupplier.currentTime()` as the `date` header when
the response has none (`HttpHeadersUtil.java`, lines 74–75), called from `HttpResponseSubscriber.java:79`,
`AbstractHttpResponseHandler.java:182` and `WebSocketHttp1ResponseSubscriber.java:44`; the header is on by default
(`ServerBuilder.java`, line 238: `enableDateHeader = true`). `CorsPolicy.java:134` uses it for preflight responses.
The header builder accepts an empty value: `StringMultimap.add` only checks for `null` (line 635) and
`HttpHeadersBase.validateValue` only rejects prohibited characters (lines 171–187). So the client receives a `date`
header with an empty value, which is not an HTTP-date.

**Contract.** `currentTime()`: "Returns the HTTP formatted timestamp for the current time." (line 39). The class
Javadoc allows only "Nanosecond level precision around the border of a second has minor approximations"
(lines 32–34): this covers the previous-second value at later updates, not `""`. Nothing allows an empty value.

**Evidence.** Classic (real interleaving) FAIL, re-run: `out/verify-logs/com.linecorp.armeria.internal.common.util.
FindingHttpTimestampEmptyTest.classic.log` — Thread 1 `currentTimestamp(): ""`, Thread 2 `currentTimestamp(): Tue, 14 Nov
2023 22:13:20 GMT`; the trace switches after `RFC_1123_DATE_TIME.format(...)` (line 87) and before the store of line
87; the reader reads `nextUpdateNanos ➜ 1500000000` (line 75) and `timestamp ➜ ""` (line 76). The agent's sc and jmm
logs show the same outcome (`jmm` graph: both fields `Plain`). The test uses the `@VisibleForTesting` constructor with a
constant clock; the window does not depend on the clock. No checker artefact: no JDK-internal racing reads, no static
state touched (the test creates its own supplier), the outcome is reached by an interleaving.

**Upstream.** Not found: the issue/PR search for `HttpTimestampSupplier` finds only #2196 (introduced the class) and
#2530 (negative clock values). `HttpTimestampSupplier.java` on `main` is byte-identical to 1.43.1 (fetched 2026-12-08).

**Severity: medium.** The only operation of the class returns a wrong value, but only for a few microseconds after
class initialisation (the first update); the effect is one response with an empty, invalid `Date` header. No request,
body or state is affected. Later updates give the previous second, which the Javadoc allows.

**Explanation and story.** `explanations/F1.md` corrected: the header builder's acceptance of `""` with its lines; the
section title; a note that the classic report has the thread roles swapped (the story follows the sc/jmm reports,
Thread 1 updating). `stories/F1.json` checked, 0 problems.

## F2. `DefaultStreamMessage.tryWrite` returns `true` for an element that a concurrent `close()` drops

**Source** (`sources/com/linecorp/armeria/common/stream/`):
- `AbstractStreamWriter.tryWrite` (lines 56–66): `if (!isOpen())` (line 59; `isOpen()` is the volatile read
  `state == State.OPEN`, `DefaultStreamMessage.java:117`), then `addObject(obj)` (line 64) and `return true`
  (line 65). `addObject` sets `wroteAny` and calls `addObjectOrEvent` (`DefaultStreamMessage.java:250–253`), which is
  `queue.add(obj); notifySubscriber();` (lines 323–326) on an `MpscChunkedArrayQueue` (line 112).
- `tryClose(cause)` (lines 483–492), `tryClose()` (469–475) and `close()` (451–453): CAS `OPEN → CLOSED`
  (`setState`, line 496), then `addObjectOrEvent(close event)` into the same queue (lines 488 / 471).
  Nothing ties the writer's check to its add: a close between the two puts the close event ahead of the element.
- The subscriber's drain loop (`notifySubscriber0`, lines 377–402) stops at the first `CloseEvent` (lines 383–390):
  `handleCloseEvent` CASes `CLOSED → CLEANUP` (line 445) and signals `onComplete()` / `onError(cause)`
  (`CancellableStreamMessage.java`, lines 262 / 274). Then `cleanupObjects` (line 318, lines 499–526) polls the
  element and passes it to `onRemoval` and `StreamMessageUtil.closeOrAbort` (lines 521–523), which closes, aborts or
  releases it (`StreamMessageUtil.java`, lines 37–73). If the element is added only after the cleanup, the next
  `notifySubscriber0` finds `state == CLEANUP` and cleans it up the same way (lines 378–381).
  So the element is never delivered after the close event; it is discarded, and reference-counted objects are
  released (no leak).
- `HttpResponse.streaming()` returns `new DefaultHttpResponse()` (`HttpResponse.java:83–85`), which extends
  `DefaultStreamMessage<HttpObject>` and overrides only `toString` and `aggregate`
  (`internal/common/DefaultHttpResponse.java:33–44`); `StreamMessage.streaming()` returns `new DefaultStreamMessage<>()`
  (`StreamMessage.java:483–485`).

**Contract.** What `true` promises — `StreamWriter.tryWrite` (`StreamWriter.java`, lines 90–94): "Writes the specified
object to the StreamMessage. The written object will be transferred to the Subscriber." and "@return true if the
specified object has been scheduled for publication. false if the stream has been closed already."
`close()` (lines 127–128): "Subscriber#onComplete() will be invoked to signal that the Subscriber has consumed the
stream completely." The life cycle of reference-counted objects (lines 45–50) lists releases when "The method returns
false or raises an exception", "The Subscriber of the stream consumes it", "The stream is cancelled, aborted or
failed" — a successful close is not among them, yet in the `tryClose()` variant the accepted element is released
unconsumed and `onComplete()` claims complete consumption.
Threading: no Javadoc of `StreamWriter`, `StreamMessage`, `DefaultStreamMessage`, `HttpResponseWriter` or the docs
site (`advanced/streaming-backpressure.mdx`, `advanced/threading-model.mdx`, fetched from `main`) restricts writes and
closes to one thread, and none states that a racing close may drop an accepted element. The API expects several
parties: `tryClose` returns "false if the stream has been closed already by another party"
(`DefaultStreamMessage.java`, lines 466 and 481), the queue is multi-producer and the state CAS-guarded; issue #3587
(by ikhoon, the repository's second-largest committer) says "A `DefaultStreamMessage` is a thread-safe
`StreamMessageAndWriter` for multiple producder"; PR #854 (2017) is titled "Fix to handle writing from multiple
threads to DefaultStreamMessage". The `StreamMessage` class Javadoc ("will discard the publication request of a pooled
HttpData silently and release it automatically when the publication is attempted after the stream is closed",
`StreamMessage.java:100–101`) covers writes after the close, for which `tryWrite` returns `false`; it does not make a
`true` for a dropped element correct. So the threading contract is implied by the API, not written; the delivery
promise of `true` is written. By the brief's rule this is a real bug, with the contract caveat noted.

**Evidence.** Classic FAIL, re-run for both variants:
`out/verify-logs/FindingStreamWriteAfterCloseTest.classic.log` — `write(1): true`, `close(): true`, then
`runLoop(): closed` (the subscriber received only `onError(cause)`); the trace switches inside the writer's
`MpscChunkedArrayQueue.offer` after `wroteAny = true` (line 251), the closer CASes the state (line 496) and takes slot 0
(producer index 0 → 2), the writer takes slot 1 (2 → 4); the subscriber reads `CloseEvent#1` at line 383, calls
`onError(CloseCause#1)` at `CancellableStreamMessage.java:274`, and `cleanupObjects` polls `1` (line 501) and calls
`closeOrAbort(1, CloseCause#1)` (line 523).
`out/verify-logs/FindingStreamWriteAfterCompleteTest.classic.log` — the same with `tryClose()`: `runLoop(): complete`
(`subscriber.onComplete()` at `CancellableStreamMessage.java:262`). The agent's sc and jmm runs of the first variant
fail the same way. Checker artefacts: none on the classic path (`SUCCESSFUL_CLOSE` is static, which matters only to the
event-structure checkers, and the agent ran that variant under classic only); subscription and event loop are used only
in the sequential post part, so the test-driven `ManualEventLoop` does not take part in the race.

**Upstream.** Not found: issue/PR searches for `tryWrite close`, `DefaultStreamMessage race`, `StreamWriter thread`,
`write close concurrently stream` return nothing on this race (#290 and #853/#854 are older, different races).
`DefaultStreamMessage.java`, `AbstractStreamWriter.java`, `StreamWriter.java` and `CancellableStreamMessage.java` on
`main` are byte-identical to 1.43.1 (fetched 2026-12-08). There is no test of a racing write and close in the upstream
`DefaultStreamMessageTest.java`.

**Severity: high.** A core operation returns a wrong result: `tryWrite` (and `write`, which throws only when
`tryWrite` returns `false`) reports an element as accepted that is never delivered, and the subscriber gets
`onComplete()` as if it had consumed everything — for an `HttpResponse.streaming()` response, a body that ends cleanly
without the element. Not critical: the element races with a close, so the writer could not expect it after the close
anyway; the defect is the false `true`, and nothing leaks. The first run rated the same check-then-add shape in Vert.x
(`vertx-outbound-queue-close`) high.

**Explanation and story.** `explanations/F2.md` corrected: the brief now quotes the delivery promise and the meaning of
`false`; the release path (`StreamMessageUtil.closeOrAbort`) and the threading hint of `tryClose` (line 466) are added;
step 4's line numbers include line 325. `stories/F2.json` checked, 0 problems.

## F3. A failure that loses the bucket-rotation CAS is counted one update early

**Source** (`sources/com/linecorp/armeria/common/util/SlidingWindowCounter.java`): both failures find the current
bucket old (line 98) and build a new bucket holding their failure (lines 106–107); the CAS winner offers the old bucket
and sums the reservoir (lines 110–116); the loser offers its own bucket to the reservoir "as an instant bucket ... not
to lose event" (lines 118–121), so the winner's `trimAndSum` (lines 128–145) can include it. The circuit breaker then
opens (`NonBlockingCircuitBreaker.java`, lines 104–111). Classic log of the agent
(`out/logs/com.linecorp.armeria.client.circuitbreaker.NonBlockingCircuitBreakerTest.classic.log`): `tick()`;
`failure() ‖ failure()`; `state(): OPEN`, where the sequential answer is `CLOSED`.

**Contract.** None violated. The docs site (`site/src/content/docs/client/circuit-breaker.mdx` on `main`, lines 21–22):
"The state machine enters the `OPEN` state once the number of failures divided by the total number of requests exceeds
a certain threshold." — two failures out of two requests exceed 0.5 with a minimum of one request, so `OPEN` is the
documented outcome; the sequential `CLOSED` comes only from the bucket granularity: "`counterUpdateInterval`: The
duration that a CircuitBreaker stores events in a bucket" (line 258) and "Sets the interval that a circuit breaker can
see the latest accumulated count of events" (`CircuitBreakerBuilder.java`, line 174). The counts are periodic
snapshots with no promise of when an event becomes visible; the instant bucket exists on purpose. **BY-DESIGN.**

## Note. Shaded JCTools 4.0.7 and the first run's `MpscArrayQueue` finding

Armeria relocates JCTools 4.0.7 (`dependencies.toml` at tag `armeria-1.43.1`, line 67 `jctools = "4.0.7"` and lines
677–680 `relocations = { from = "org.jctools", to = "com.linecorp.armeria.internal.shaded.jctools" }`). The package is
internal: the build's `checkJavadoc` task "Ensures the public API does not expose the shaded classes", with
`com.linecorp.armeria.internal.` as a disallowed prefix (`javadoc/build.gradle` on `main`, lines 38–56). A scan of the
constant pools of `lib/armeria-1.43.1.jar` finds only three shaded JCTools classes referenced from Armeria code:
`MpscChunkedArrayQueue` (`DefaultStreamMessage`), `NonBlockingHashMap` (`ExceptionSampler`) and `NonBlockingHashSet`
(`Server`); the 39 shaded classes reachable from them do not include `MpscArrayQueue` (only the unused
`MpscCompoundQueue` refers to it). So the first run's `jctools-mpsc-offer` (F01) is present in the copy by version but
unreachable through Armeria: not a finding of this repository.
