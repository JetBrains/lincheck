# aws/aws-sdk-java-v2 (software.amazon.awssdk:utils:2.60.1) — verification

Verifier of the second run, 2026-12-08. JDK 17. Brief: `./selection/verify-run2.md`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `SimplePublisher` calls `onComplete` before `onSubscribe` (BUG-SC) | REAL-BUG (BUG-SC, critical) | Source lines 214–227, 238–258, 266–323, 328–356; `classic` re-run FAIL with the same trace; new `classic` test with the SDK's `InputStreamSubscriber`: `read()` hangs; RS 1.0.4 rule 1.9 and lines 105–106 quoted; SDK callers read; upstream master and issues |
| F2 `LruCache.get` evicts the entry it has just added (BUG-SC) | REAL-BUG (BUG-SC, high) | Source lines 69–82, 114–181, 199–201; `classic` re-run FAIL; new `classic` test with `AutoCloseable` values: `get` returns a value its own call closed; SDK users with closeable values read on master; upstream |
| F3 `SimplePublisher` under `jmm`: an element sent during `subscribe()` is never delivered (JMM-SPEC-ONLY) | LINCHECK-FALSE-POSITIVE (model, L10) | The jmm graph event by event; the agent's herd files; a corrected JAM21 test (both CASes of `subscribe()` lose): Never; the agent's `Sometimes` witness is not an execution of `SimplePublisher`; Arm re-runs Never; new x86-TSO test Never |
| T1–T5 (tool gaps) | matched to L10, L16, L15, L20, L26 | Logs in `out/logs/`, `first-version/`, `second-version/` read against `LINCHECK-OPEN-DEFECTS.md`; no runs |

## F1. `SimplePublisher` calls `onComplete` before `onSubscribe` when `complete()` races with `subscribe()`

**Source** (`sources/software/amazon/awssdk/utils/async/SimplePublisher.java`), confirmed.
`subscribe()` wins the `subscribed` CAS (214), stores the subscriber in the plain field `subscriber` (220, declared at 116),
and only then sets the volatile `onSubscribeInProgress = true` (221, declared at 108) before `s.onSubscribe(...)` (223).
`complete()` adds an `OnCompleteQueueEntry` (171) and calls `processEventQueue()` (172).
The thread that wins the `processingQueue` CAS (240) runs `doProcessQueue()` (246): the high-priority queue is empty (268),
the completion entry is the head of the standard queue (272), and `shouldProcessQueueEntry` returns `true`:
no failure set (334), `subscriber != null` (338), `onSubscribeInProgress == false` (343), entry not `ON_NEXT` (348–350).
It calls `subscriber.onComplete()` (297) and clears the field (298); the entry is removed (321).
Thread 1 then sets the flag (221) and calls `onSubscribe` (223).
One thread switch between lines 220 and 221; no relaxed memory involved.
The same window passes an `error()` entry (300–307); an `onNext` inside `onSubscribe` is possible as well when the
processing thread reads the flag before 221 and the demand (355) after the subscriber's `request` (read from the code, not run).

**Contract.**
Reactive Streams 1.0.4, README line 113, rule 1.9:
"`Publisher.subscribe` MUST call `onSubscribe` on the provided `Subscriber` prior to any other signals to that `Subscriber`";
line 101, rule 1.3: "`onSubscribe`, `onNext`, `onError` and `onComplete` signaled to a `Subscriber` MUST be signaled serially"
(copy in `verify-downloads/reactive-streams-1.0.4-README.md`).
`SimplePublisher implements Publisher<T>` (line 58), and its own field comment (105–106):
"True while the subscriber's `onSubscribe` is executing. Used to prevent `processEventQueue()` from delivering `onNext`
signals before `onSubscribe` has returned, as required by Reactive Streams rule 1.03."
The check at 343–345 says "Do not deliver signals until onSubscribe has returned (Reactive Streams rule 1.03)."
Nothing in the class Javadoc (37–56, 118–135, 150–164) restricts the thread or the time of `complete()`/`error()`
relative to `subscribe()`.

**Evidence.** `classic` FAIL, re-run: `out/verify-logs/FindingSimplePublisherCompleteBeforeSubscribeTest.classic.log`
(3.7 s): `received(): complete,subscribe`; the interleaving switches after `subscriber = Recorder#1` (220) and thread 2
reads `subscriber ➜ Recorder#1` (338), `onSubscribeInProgress ➜ false` (343) and calls `subscriber.onComplete()` (297)
before `onSubscribeInProgress = true` (221). Same as the agent's log.

**What a subscriber does with it.** Many third-party subscribers complete and then ignore or cancel the late
subscription; one that relies on rule 1.9 can fail. The SDK's own `InputStreamSubscriber` (same module) hangs:
its `onComplete` (92–97) runs the terminal entry and sets `STREAMING_DONE` (95, 186); the late `onSubscribe` fails the
`UNINITIALIZED → READABLE` CAS (69) and returns through `close()` (70), which returns at once for `STREAMING_DONE` (153–154);
so `ByteBufferStoringSubscriber.onSubscribe` (181–187) never runs, its `subscriptionLatch` (56) is never counted down (186),
and `read()` → `blockingTransferTo` waits on it (137) forever.
Shown by the new test `tests/VerifySimplePublisherInputStreamSubscriberTest.kt` (`subscribe() ∥ complete()`, then `read()`;
every sequential order gives `-1`): `classic` FAIL, `read(): <hung>`
(`out/verify-logs/VerifySimplePublisherInputStreamSubscriberTest.classic.log`). The trace shows the steps above and the reader
parked in `CountDownLatch.await` (`ByteBufferStoringSubscriber.java:137`) with the latch state 1 and no other live thread.
The report's wording ("livelock due to non-terminating loops", the AQS loop cut at 51 iterations) is the loop bound of
L32, but here the loop really cannot end: nothing is left that could count the latch down.

**Real callers.** In `sources/`: `OutputStreamPublisher` calls `delegate.error(...)` from `cancel()` (92) and
`delegate.complete()` from `close()` (103) on the writer's thread, while the consumer calls `subscribe` (113);
`InputStreamConsumingPublisher` calls `complete()` (76) / `error()` (82, 85) from `doBlockingWrite` and `error()` from
`cancel()` (127), with `subscribe` at 132. `IterablePublisher` sends or completes before it subscribes, on the same
thread (38–40), and later only from delivery callbacks: no race there.
On master (GET, `verify-downloads/`): `S3CrtResponseHandlerAdapter`, for a response without content, calls
`responseHandler.onStream(responsePublisher)` (374) and then `responsePublisher.complete()` (256) on the CRT callback thread;
`PublisherAsyncResponseTransformer.onStream` (`AsyncResponseTransformer.toPublisher()`) only completes a future with the
publisher (62), and the application subscribes from its own thread. `CrtResponseAdapter` does the same with
`onStream` (89) and `complete()`/`error()` (124, 137). The race needs the terminal entry at the head of the queue
(an empty body, or all earlier elements delivered), because an undelivered `ON_NEXT` head blocks it (276, 355).
These paths were read, not run.

**Upstream.** `SimplePublisher.java` on master is identical to 2.60.1 (fetched 2026-12-08); latest release 2.60.2
(2026-12-08). Issue/PR search (`SimplePublisher onSubscribe|onComplete|race`, `onSubscribeInProgress`): nothing reports it.
The flag came with PR #7191 "Compliance with Reactive Streams specs"; PR #6858 fixed re-subscription after cancellation.
Not found.

**Severity: critical.** With the SDK's own `InputStreamSubscriber` the out-of-order `onComplete` leaves `read()` blocked
forever (a permanent hang, shown by `classic`). The minimized test alone shows a rule 1.9 violation (a terminal signal
before `onSubscribe`), which would be high.

**Explanation and story.** `explanations/F1.md` checked line by line; added the `InputStreamSubscriber` consequence and the
real callers. `stories/F1.json` checked (values match the log), `--check-story`: 0 problems.

## F2. `LruCache.get` evicts, and closes, the entry it has just added

**Source** (`sources/software/amazon/awssdk/utils/cache/lru/LruCache.java`), confirmed with one correction.
`get` inserts with `cache.computeIfAbsent(key, this::newEntry)` (71) and links the entry into the list only under
`listLock` (73–78). `addToQueue` makes the entry the most recently used (152–157), the least recently used too if the
list was empty (158–159), and then evicts **once** — `if (size() > maxCacheSize) return evict();` (161–162; the agent's
RESULT.md says "while") — where `size()` is the map's size (199–201), including other threads' entries that are
between 71 and 73. `evict()` takes `leastRecentlyUsed` (175), which is the new entry when nothing else is linked, marks it
evicted (177), removes it from the map (178) and the list (179). Back in `get`, `closeEvictedResourcesIfPossible(evictedEntry)`
(79, 189–197) closes the value if it is `AutoCloseable`, and line 80 returns `cachedEntry.value()` — the same object.
The self-eviction needs the list to hold only the new entry while the map holds more than `maxSize`, i.e. at least `maxSize`
other first-time gets in their 71–73 window (a fresh or emptied cache).

**Contract.** `LruCache.java:30`: "A thread-safe LRU (Least Recently Used) cache implementation";
line 34: "When the cache is full, a new value will push out the least recently used value."; `@ThreadSafe` (43).
Here the newest value pushes out itself while a less recently used key stays, and the caller receives a value the cache
has already closed.

**Evidence.** `classic` FAIL, re-run: `out/verify-logs/FindingLruCacheSelfEvictionTest.classic.log` (3.6 s):
`get(2): 2#1 | get(3): 3#1, get(3): 3#2 | get(2): 2#1`, which no sequential order gives (the test's header comment lists the
three possible results; checked). In this trace thread 1's `computeIfAbsent(2)` runs while thread 2 holds `listLock` in
`addToQueue`; thread 2 then reads `size(): 2` (161) and `evict(): CacheEntry#1` (its own entry).
Closed value: new test `tests/VerifyLruCacheClosedValueTest.kt` (values record the thread that closed them; a `get` is flagged
only if its own thread closed the value before it returned, which no sequential order does): `classic` FAIL,
`get(2): 2#1 | get(3): 3#1 closed by this get` (`out/verify-logs/VerifyLruCacheClosedValueTest.classic.log`; the trace shows
`closeEvictedResourcesIfPossible(CacheEntry#1)` then `cachedEntry.value(): ClosingValue#1`, `closedBy` = the calling thread).

**SDK users with closeable values** (master, GET; not in `sources/`): `RateLimiterTokenBucketStore` (`MAX_ENTRIES = 128`,
`ADAPTIVE_V2` retries) returns the bucket from `scopeToTokenBucket.get(scope)` when the store is open, and
`RateLimiterTokenBucket.acquireAsync` on a closed bucket returns a failed future
`IllegalStateException("Rate limiter bucket is closed")`; `S3ExpressIdentityCache` (`DEFAULT_LRU_CACHE_SIZE = 25`) caches
`CachedS3ExpressCredentials implements SdkAutoCloseable`, whose `close()` closes its `CachedSupplier`, and calls
`cachedCredentials.get()` on the returned value. Read, not run.

**Upstream.** `LruCache.java` on master identical to 2.60.1. Issue #7515 / PR #7517 (ADAPTIVE_V2 `close()` spinning in
`LruCache.get`) changed when evicted values are closed; nothing reports the map/list size mismatch. Not found.

**Severity: high.** A core operation returns a wrong result: `get` hands out a value it has just closed (shown by `classic`),
and evicts the newest entry instead of the least recently used one.

**Explanation and story.** `explanations/F2.md` checked; replaced "read from the code; the test uses plain strings" by the
closed-value run and the SDK consequences. `stories/F2.json`: the self-evicting step now names lines 79–80;
`--check-story`: 0 problems.

## F3. `SimplePublisher` under `jmm`: an element sent while `subscribe()` runs is never delivered

**The reported execution** (`out/logs/FindingSimplePublisherLostDeliveryTest.jmm.log`; `.sc.log` PASS), confirmed event by event:
thread 2 (`send(2)`) wins `processingQueue` (T1:36, line 240); reads `subscriber` = the subscriber (T1:72, Plain, rf T0:14 =
line 220), `onSubscribeInProgress` = false (T1:74, Volatile, rf init), the demand 0 (T1:82, Volatile, rf init); releases the
flag (T1:85, Volatile, line 251); peeks the queue (T1:89, T1:91, Volatile, line 256); reads `subscriber` again as `null`
(T1:97, Plain, rf init, line 338). Both CASes of thread 1 (T0:58 from `request(1)` inside `onSubscribe`, line 410;
T0:65 after line 225, line 227) read `true` from T1:36; coherence of the flag is init → T1:36 → T1:85.

**Litmus results.** The read-back (`herd/SimplePublisherSubscriberReadBack.java.litmus`): JAM21 Never (agent; not re-run).
In JAM21, T1:72 →`po;[rel]` T1:85 →`volint` T1:89 →`[acq];po` T1:97, so T0:14 →rf T1:72 makes T0:14 visible to T1:97
(`cowr` with `coinit` gives a cycle). Arm: `-casal` Never (0/310), `-llsc` Never (0/111), re-run.
The agent's "store-buffering shape, JAM21 Sometimes" (`SimplePublisherSubscriberLost.java.litmus`, re-run: Sometimes 1/67)
is an artefact of its `exists` clause, which leaves out `0:a`. The only witness has `a = 0`
(`herd/VerifySimplePublisherSubscriberLostFirstCasWins.java.litmus`: Sometimes 1/67): thread 1's first CAS wins by reading
thread 2's release. In `SimplePublisher` that thread would then release the flag itself (251), and its second CAS would win
and deliver; the litmus test has no such write, so its second CAS reads its own `1`. With both CASes losing, as in the report
(`herd/VerifySimplePublisherSubscriberLostBothCasFail.java.litmus`, `0:a=1` added, `e` left free so it covers the read-back
and the store-buffering executions): **JAM21 Never (0/68)**. The pushes of the two threads (`O.setVolatile(0)` before the
second CAS; the release of the flag before the volatile peek) are totally ordered; either order closes a cycle.
Arm for the store-buffering shape: `-casal` Never (0/20), `-llsc` Never (0/13), re-run. x86-TSO (HotSpot: locked
`cmpxchg`, volatile store + fence): `herd/VerifySimplePublisherSubscriberLostBothCasFail.x86-litmus` Never (0/16);
control with the delivering outcome (`…Control.x86-litmus`) Sometimes (2/14).
`SimplePublisherSubscriberLostFull.java.litmus` not run (instructions).

**Verdict: LINCHECK-FALSE-POSITIVE (model).** Every execution of this shape that loses the element is forbidden by JAM21,
by the Arm model and by x86-TSO; there is no `SPEC-ONLY` execution left. The reported one is defect **L10**: the plain
read T1:72 of T0:14 does not make T0:14 visible to T1:97 behind the release/acquire pair ("two plain reads separated by an
acquire fence go backwards"). The store-buffering variant, had the checker reported it, would be L11 (volatile accesses do
not order the plain accesses around them; JAM21's `pushto`).

## Tool gaps T1–T5 matched to `LINCHECK-OPEN-DEFECTS.md`

| Agent | Symptom (log) | Defect |
|---|---|---|
| T1 | F3's backward plain read across the thread's own volatile write and reads | **L10** (a read does not make its source write visible to later events; "two plain reads separated by an acquire fence go backwards") |
| T2 | `NullPointerException` at `MemoryLocationKt.getAtomicAccessMemoryLocation(MemoryLocation.kt:88)` on `incrementAndGet` of an `AtomicInteger` captured by a test lambda, after `[WARN] Failed to get object field offset for field arg$N` (`out/logs/first-version/CachedSupplierTest.sc.log`) | **L16** (the remaining `get(..)!!` for `Atomic*` objects, `MemoryLocation.kt:88`; objects captured by a lambda created before the execution) |
| T3 | `Expected to replay event with label [0, 69] Write(Builder@20::staleTime, 24) but got Write(Builder@20::staleTime, 32)`: an `Instant` from `Instant.ofEpochSecond` inside the scenario (`out/logs/second-version/CachedSupplierTest.sc.log`) | **L15** (objects allocated in uninstrumented JDK code change identity on replay; same as `Duration.ofSeconds`) |
| T4 | `Check failed` at `EventStructure.addObjectAllocationEvent(EventStructure.kt:1355)` at the `Arrays$ArrayItr` allocation in `Arrays$ArrayList.iterator()` (Kotlin `listOf`), then replay errors, `IllegalMonitorStateException` at line 157 of `AddingTrailingDataSubscriber`, and a hang (`out/logs/second-version/AddingTrailingDataSubscriberTest.sc.log`) | **L20**, its lazy-instrumentation case (guava `FuturesLitmusTest`, prometheus: `Check failed` in `addObjectAllocationEvent` for an `Arrays$ArrayList` allocation); L15 lists `Arrays.asList` as its regression test. The hang follows from the broken replay (both workers parked); no `retransformClasses` in the dump, so not L33 |
| T5 | random scenarios over `LruCache` time out after 120 s (`out/logs/first-version/LruCacheTest.*.log`: `sc`/`jmm` on scenario 2 of 8) | **L26** for `sc`/`jmm` (lock-based code and `ConcurrentHashMap` are slow). The `classic` timeout is not a defect: it had found F2 ("Invalid interleaving found, trying to minimize the scenario") and was minimizing |

## Runs made by the verifier

`hunt-*` calls (6 of 10), all with `HUNT_LOG_DIR=repos/aws-sdk/out/verify-logs`:

1. `hunt-compile` (adds `tests/VerifyLruCacheClosedValueTest.kt`): 9 files compiled.
2. `hunt-run FindingSimplePublisherCompleteBeforeSubscribeTest classic 120`: FAIL, 3694 ms.
3. `hunt-run FindingLruCacheSelfEvictionTest classic 120`: FAIL, 3618 ms.
4. `hunt-run VerifyLruCacheClosedValueTest classic 120`: FAIL, 3641 ms.
5. `hunt-compile` (adds `tests/VerifySimplePublisherInputStreamSubscriberTest.kt`): 10 files compiled.
6. `hunt-run VerifySimplePublisherInputStreamSubscriberTest classic 120`: FAIL (hung), 5664 ms.

No jcstress run (no store-buffering candidate left). The two new tests are meant for `classic` only.

`hunt-herd` (JAM21 / Arm): `VerifySimplePublisherSubscriberLostBothCasFail.java.litmus` Never 0/68 (5 s);
`VerifySimplePublisherSubscriberLostFirstCasWins.java.litmus` Sometimes 1/67 and `SimplePublisherSubscriberLost.java.litmus`
Sometimes 1/67 (11 s together); `SimplePublisherSubscriberLost-casal.litmus` Never 0/20 and `-llsc` Never 0/13 (1.3 s);
`SimplePublisherSubscriberReadBack-casal.litmus` Never 0/310 and `-llsc` Never 0/111.
**That last call took 12 min 33 s, longer than the 600 s tool timeout: the shell moved it to the background, where it
finished on its own (exit 0, output read afterwards). Nothing was killed. The agent had reported the same slowness; the
call should not have been made with both Arm read-back files.**
x86-TSO, `herd7 -model x86tso-mixed.cat` as in addendum §B1: `VerifySimplePublisherSubscriberLostBothCasFail.x86-litmus`
Never 0/16, `…Control.x86-litmus` Sometimes 2/14.

GET downloads in `verify-downloads/`: master copies of `SimplePublisher.java`, `LruCache.java`, `CrtResponseAdapter.java`,
`S3CrtResponseHandlerAdapter.java`, `PublisherAsyncResponseTransformer.java`, `S3ExpressIdentityCache.java`,
`CachedS3ExpressCredentials.java`, `RateLimiterTokenBucketStore.java`, `RateLimiterTokenBucket.java`, and the Reactive
Streams 1.0.4 README. GitHub search through `gh api -X GET` (from `.`; the wrapper refuses to run from `/work`).
