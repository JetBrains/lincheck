# aws/aws-sdk-java-v2 — software.amazon.awssdk:utils:2.60.1

## Scope
The `utils` module holds the SDK's own concurrency helpers. Its relaxed accesses are few: no `lazySet`, `VarHandle`
or `Unsafe`; plain fields that cross threads exist only in the reactive helpers (`SimplePublisher.subscriber`, the
`subscription` fields of the subscribers) and in `LruCache`'s list, which is guarded by a monitor. Four structures,
most valuable first:

- `software.amazon.awssdk.utils.async.SimplePublisher` — a lock-free "whoever wins the CAS drains the queue"
  publisher with a re-check after releasing the flag (`SimplePublisher.java:238-258`) and a plain `subscriber` field
  published by `subscribe()` (line 220) outside the flag. Contract (class Javadoc, lines 51-52 and 124): "Callers are
  expected to invoke a series of send(Object)s followed by a single complete() or error(Throwable)"; `send` "may be
  invoked concurrently when the order of messages is not important"; it implements `org.reactivestreams.Publisher`.
- `software.amazon.awssdk.utils.cache.lru.LruCache` — `@ThreadSafe` (line 43): "A thread-safe LRU (Least Recently
  Used) cache ... When the cache is full, a new value will push out the least recently used value" (lines 30, 34).
  A `ConcurrentHashMap` plus a doubly linked list under `listLock`.
- `software.amazon.awssdk.utils.cache.CachedSupplier` with the default `OneCallerBlocks` strategy and `STRICT`
  stale-value behaviour ("Never return a stale cached value", line 484), a manual clock, no prefetch time (so no
  jitter and no `Random` use). A volatile `cachedValue` and a `ReentrantLock` with a timed `tryLock`.
- `software.amazon.awssdk.utils.async.AddingTrailingDataSubscriber` — a volatile-flag-then-check protocol between
  `request` (downstream) and `onComplete` (upstream) with a synchronized sender of the trailing data.

Every test runs a sequential warm-up of the code paths before the checker starts (`tests/Support.kt`, `AwsWarmUp`),
so the SDK's static loggers (slf4j's no-op logger), enum switch maps and non-capturing library lambdas are created
outside the explored executions. The test subscribers are thread-safe on their own (a monitor and a volatile field).

Left out: `NonBlocking` (static scheduler and thread pools); `ByteBufferStoringSubscriber`, `InputStreamSubscriber`,
`OutputStreamPublisher`, `InputStreamConsumingPublisher` (blocking reads through `Phaser`/`CountDownLatch`, `ByteBuffer`
state; `transferTo` "MUST NOT be called before onSubscribe(Subscription) has returned", which covers its plain
`subscription` field); `StoringSubscriber` (a `ConcurrentLinkedQueue` of events with final fields, no stated
threading contract); `BaseSubscriberAdapter`/`FlatteningSubscriber`/`DelegatingBufferingSubscriber` (the same
AtomicBoolean-drain-and-re-check protocol over volatile and atomic state; budget); `Lazy` (textbook volatile
double-checked locking under `synchronized`); `BoundedCache` (unspecified batch eviction); `FifoCache` (a read-write
lock around a `LinkedHashMap`). None of the structures is a copy of a structure the first run tested.

## Results
Final versions. JDK 17. All scenarios are custom scenarios (`randomScenarios = 0`).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SimplePublisherTest | software.amazon.awssdk.utils.async.SimplePublisher | subscribe, request, cancel, send, complete, received (3 scenarios) | not run | not run | PASS | NO-FINDING |
| FindingSimplePublisherCompleteBeforeSubscribeTest | software.amazon.awssdk.utils.async.SimplePublisher | subscribe ‖ complete; received | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSimplePublisherLostDeliveryTest | software.amazon.awssdk.utils.async.SimplePublisher | subscribe ‖ send(2); received | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| LruCacheTest | software.amazon.awssdk.utils.cache.lru.LruCache | get, evictAll (2 scenarios) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingLruCacheSelfEvictionTest | software.amazon.awssdk.utils.cache.lru.LruCache | get(2) ‖ get(3), get(3); get(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| CachedSupplierTest | software.amazon.awssdk.utils.cache.CachedSupplier | get, advance (2 scenarios) | not run | not run | PASS | NO-FINDING |
| AddingTrailingDataSubscriberTest | software.amazon.awssdk.utils.async.AddingTrailingDataSubscriber | upstreamNext, upstreamComplete, request, received (2 scenarios) | not run | not run | PASS | NO-FINDING |

Earlier versions (logs in `out/logs/first-version/` and `out/logs/second-version/`):

| Version | classic | sc | jmm | What happened |
|---|---|---|---|---|
| SimplePublisherTest v1 (also subscribe ‖ send(2)) | not run | PASS | FAIL | the jmm failure is in subscribe ‖ send(2); moved to FindingSimplePublisherLostDeliveryTest |
| LruCacheTest v1 (8 random scenarios × 1000) | TIMEOUT | TIMEOUT | TIMEOUT | 120 s each; classic had found a failure in random scenario 4 and was minimizing it; v2 runs that scenario as a custom one |
| CachedSupplierTest v1 (supplier = lambda capturing an AtomicInteger; 3 scenarios) | PASS | CRASH | CRASH | NullPointerException in `getAtomicAccessMemoryLocation` (tool gap T2) |
| CachedSupplierTest v2 (named supplier, `Instant.ofEpochSecond` in the scenario) | PASS | CRASH | CRASH | replay failure on an Instant allocated in java.time (tool gap T3) |
| AddingTrailingDataSubscriberTest v1, v2 (trailing data from Kotlin `listOf`) | PASS | CRASH | CRASH | replay failure at an allocation in `Arrays$ArrayList.iterator()`, then a hang (tool gap T4) |

## Findings

### F1. `SimplePublisher` calls `onComplete` before `onSubscribe` when `complete()` races with `subscribe()` — BUG-SC
- Test: `tests/FindingSimplePublisherCompleteBeforeSubscribeTest.kt`, logs:
  `out/logs/FindingSimplePublisherCompleteBeforeSubscribeTest.{classic,sc,jmm}.log`. Explanation: `explanations/F1.md`,
  story: `stories/F1.json`.
- Scenario and results (the subscriber logs `subscribe` when its `onSubscribe` returns, after requesting 1):

  | Thread 1 | Thread 2 |
  |---|---|
  | subscribe(): void | complete(): void |
  | received(): complete,subscribe | |

  Every sequential order gives `subscribe,complete`: a completion before the subscription waits in the queue until
  `subscribe()` processes it after `onSubscribe` (lines 223-227).
- Explanation: `subscribe()` stores the subscriber in the plain field (`this.subscriber = s`, line 220) and only then
  sets the volatile `onSubscribeInProgress = true` (line 221). `complete()` adds its entry (line 171) and wins the
  `processingQueue` CAS (line 240); `shouldProcessQueueEntry` finds `subscriber != null` (line 338),
  `onSubscribeInProgress == false` (line 343) and a non-`ON_NEXT` entry that needs no demand (lines 348-350), so
  `doProcessQueue` calls `subscriber.onComplete()` and clears the field (lines 297-298). Thread 1 then calls
  `onSubscribe` (line 223). A plain interleaving: a thread switch between lines 220 and 221. The classic checker's
  trace is exactly this (`out/logs/FindingSimplePublisherCompleteBeforeSubscribeTest.classic.log`). The same window
  admits `error()`, and — read from the code, not run — an `onNext` during `onSubscribe` when the other thread reads
  the flag before it is set and the demand after the subscriber has requested from `onSubscribe`.
- Contract: Reactive Streams 1.0.4 (README, lines 101 and 113), rule 1.3: "`onSubscribe`, `onNext`, `onError` and
  `onComplete` signaled to a `Subscriber` MUST be signaled serially"; rule 1.9: "`Publisher.subscribe` MUST call
  `onSubscribe` on the provided `Subscriber` prior to any other signals to that `Subscriber`". The field's own
  Javadoc (`SimplePublisher.java:105-106`): "Used to prevent processEventQueue() from delivering onNext signals before
  onSubscribe has returned, as required by Reactive Streams rule 1.03."
- Hardware: not needed (interleaving bug).
- Upstream: not found. `SimplePublisher.java` on `master` is identical to 2.60.1 (fetched 2026-12-08). The flag was
  added by PR #7191 ("Compliance with Reactive Streams specs", merged 2026-07-27) for `request` called from within
  `onSubscribe` on the same thread; the cross-thread window between storing the subscriber and raising the flag
  remained. Before #7191, `subscribe()` stored the subscriber right before calling `onSubscribe` (lines 205-206 at
  `85f6c0f853`, lines 203-204 at `64ec0f070f`), so the window is older than the flag. A fix: raise the flag before
  storing the subscriber, and make `subscriber` volatile so that a thread that sees the subscriber also sees the flag
  (and F3 disappears under the JMM too); not tested.
- Confidence: high (all three checkers, explained line by line, contract quoted).

### F2. `LruCache.get` evicts the entry it has just added — BUG-SC
- Tests: `tests/FindingLruCacheSelfEvictionTest.kt` and `tests/LruCacheTest.kt`, logs:
  `out/logs/FindingLruCacheSelfEvictionTest.{classic,sc,jmm}.log`, `out/logs/LruCacheTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (cache of size 1; the value of key k is `k#n`, the n-th call of the value function for k):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(2): 2#1 | get(3): 3#1 |
  | | get(3): 3#2 |
  | get(2): 2#1 | |

  The second `get(3)` misses, so `get(2)` would have to run between the two `get(3)`; but then it evicted 3, the
  second `get(3)` evicted 2, and the last `get(2)` would miss (`2#2`). `LruCacheTest` fails the mirror image:
  `evictAll() ‖ ...`: get(2): 2#1, get(2): 2#2 ‖ evictAll(): (empty), get(3): 3#1; then evictAll(): 3#1.
- Explanation: `get` inserts the entry into the `ConcurrentHashMap` with `computeIfAbsent` (line 71) and links it
  into the LRU list later, under `listLock` (lines 73-77). `addToQueue` links the new entry as most recently used
  (lines 152-159), then evicts while `size() > maxCacheSize` (line 161), where `size()` is the map's size (line 200)
  and includes entries other threads have inserted but not linked yet. `evict()` takes `leastRecentlyUsed` (line 175),
  which is the new entry itself when the list holds nothing else, marks it evicted and removes it from the map
  (lines 177-179). `get` then closes the evicted value if it is `AutoCloseable` (line 79) and returns that same value
  (line 80). An interleaving: a thread switch between lines 71 and 73.
- Contract: class Javadoc (`LruCache.java:30-36`): "A thread-safe LRU (Least Recently Used) cache ... When the cache
  is full, a new value will push out the least recently used value. When the cache is queried for an already stored
  value (cache hit), this value is moved to the back of the queue before it's returned so that the order of most
  recently used to least recently used can be maintained"; `@ThreadSafe` (line 43). Here the newest value pushes out
  itself, and the cache keeps a less recently used key. The returned-closed-value consequence is not documented
  either way; it is read from the code, not tested (the test's values are strings).
- Practical reach: a `get` evicts itself only when at least `maxSize` other `get`s of new keys are between lines 71
  and 73 while the list is otherwise empty (a fresh or emptied cache). SDK users on `master`:
  `RateLimiterTokenBucketStore` (`MAX_ENTRIES = 128`, values `RateLimiterTokenBucket implements SdkAutoCloseable`)
  and `S3ExpressIdentityCache` (25 entries, `CachedS3ExpressCredentials implements SdkAutoCloseable`).
- Hardware: not needed (interleaving bug).
- Upstream: not found. Issue #7515 / PR #7517 (2026-11) changed `LruCache` eviction to close values after releasing
  `listLock` (the 2.60.1 code above); it does not address the map/list size mismatch. `LruCache.java` on `master` is
  identical to 2.60.1.
- Confidence: medium-high — the behaviour is certain (all three checkers); whether the maintainers treat a
  momentarily over-eager eviction in a cache as a bug is their call, the closed-value return makes it more than a
  policy imprecision for closeable values.

### F3. `SimplePublisher` under jmm: an element sent during `subscribe()` is never delivered — JMM-SPEC-ONLY
- Test: `tests/FindingSimplePublisherLostDeliveryTest.kt`, logs: `out/logs/FindingSimplePublisherLostDeliveryTest.jmm.log`
  (FAIL), `.sc.log` (PASS); the first version of `SimplePublisherTest` failed the same way
  (`out/logs/first-version/SimplePublisherTest.jmm.log`). Litmus tests: `herd/SimplePublisherSubscriber*.litmus`,
  results in `herd/results.txt`.
- Scenario and results (the subscriber requests 1 from `onSubscribe`; expected `subscribe,2`):

  | Thread 1 | Thread 2 |
  |---|---|
  | subscribe(): void | send(2): void |
  | received(): subscribe | |

- Explanation (execution graph): thread 2 wins the `processingQueue` CAS (T1:36, line 240); in `shouldProcessQueueEntry`
  it reads the plain `subscriber` as the new subscriber (T1:72, rf T0:14 = line 220), the volatile
  `onSubscribeInProgress` as `false` (T1:74, rf init: the window of F1) and the demand as 0 (T1:82), so 2 waits. It
  releases the flag (T1:85, volatile, line 251), peeks the queue (T1:89, T1:91, volatile reads, line 256) and reads
  `subscriber` again (T1:97, line 338) — as `null`, from the initial state. Both CASes of thread 1 (from `request`
  inside `onSubscribe` and after `onSubscribeInProgress = false`, T0:58 and T0:65) read thread 2's `true` (T1:36) and
  give up. Nobody delivers 2. In the reported execution one thread reads the same field first new, then old, across
  its own volatile accesses: JAM21 Never (`SimplePublisherSubscriberReadBack.java.litmus`), Arm Never (CASAL and
  LDAXR/STLXR variants) — a checker false positive of the L10 kind. The same outcome also has a store-buffering
  execution without that incoherence: thread 2 never sees the subscriber, and thread 1's last CAS reads thread 2's
  `true` before thread 2's `set(false)`. Thread 2 reads nothing thread 1 wrote, so JLS gives no happens-before for
  the plain store of `subscriber`: JAM21 Sometimes (`SimplePublisherSubscriberLost.java.litmus`). For HotSpot's code
  it is forbidden: Arm Never (`-casal`, `-llsc`: thread 1's `STR` is ordered before its CAS read by the `STLR` of the
  flag, thread 2's `STLR` before its `LDAR` of the queue head and that before the `LDR`); on x86 the CAS is a locked
  instruction and a volatile store is followed by one, so both sides are fenced (no x86 litmus run).
- Contract: `send` Javadoc (lines 121-122): "Messages sent using this publisher will eventually be sent to a
  downstream subscriber".
- Hardware: not reproducible on x86 or Arm (above); no jcstress run.
- Upstream: not reported (not a practical bug). A volatile `subscriber` field would close it under the JMM as well.
- Confidence: high that this is not a hardware-observable bug; the fuller JAM21 test with all volatile accesses of
  both threads (`SimplePublisherSubscriberLostFull.java.litmus`) did not finish, so the JAM21 `Sometimes` rests on the
  reduced test.

## Tool gaps and limitations met
- T1 (model, L10): the jmm checker let `send()` read the plain `subscriber` back from a newer to an older value across
  its own volatile write and volatile reads (F3's reported execution); JAM21 and Arm forbid it.
- T2 (tool, L16 family): CachedSupplierTest v1 — sc/jmm crashed with `NullPointerException` in
  `MemoryLocationKt.getAtomicAccessMemoryLocation` on `incrementAndGet` of an `AtomicInteger` captured by a test
  lambda (`[WARN] Failed to get object field offset for field arg$2`). Classic passed. Fixed in the test with a named
  supplier class holding the counter in a field.
- T3 (tool, L15): CachedSupplierTest v2 — `Expected to replay event with label [0, 69] Write(Builder@20::staleTime, 24)
  but got Write(Builder@20::staleTime, 32)`: an `Instant` created by `Instant.ofEpochSecond` inside the scenario got a
  new identity on replay. Fixed in the test by creating the instants once, outside the checker (`ManualClock.TIMES`),
  and by leaving out the scenario in which `CachedSupplier` itself allocates an `Instant` (the STRICT fallback
  `now.plusSeconds(1)`, line 242, reached when the clock moves during a refresh; classic passed it in v1 and v2).
- T4 (tool, L15?): AddingTrailingDataSubscriberTest v1 and v2 — `IllegalStateException: Check failed` in
  `EventStructure.addObjectAllocationEvent` at the allocation of `Arrays$ArrayItr` in `Arrays$ArrayList.iterator()`
  (the list made by Kotlin's `listOf(7, 8)`), followed by replay errors, an `IllegalMonitorStateException` at the end
  of the synchronized `sendTrailingDataAndCompleteIfNeeded` and a hang. Classic passed. Gone with a
  `java.util.ArrayList` built in test code; the root cause (presumably an allocation in uninstrumented Kotlin stdlib
  code) was not analysed.
- T5 (limitation): random scenarios over `LruCache` (`ConcurrentHashMap.computeIfAbsent` and a monitor) did not finish
  in 120 s under any checker; custom scenarios run in 20-60 s.

## Notes
- 18 `hunt-*` calls: 1 fetch, 4 compiles, 13 class runs (`hunt-run-class`, 120 s per checker).
- Logs of earlier versions were copied to `out/logs/first-version/` and `out/logs/second-version/`; the top-level
  copies that a later run did not overwrite (sc/classic logs of a class whose final version passed jmm) were removed
  after checking with `cmp` that they are identical to the saved ones.
- Two `hunt-herd` calls with larger litmus tests ran longer than the shell's 10-minute limit and were moved to the
  background by the shell; the first completed (results above), the second (`...LostFull.java.litmus`) has no result.
  No process was killed.
- `[WARN] Failed to get object field offset for field arg$N` appears for captured fields of lambdas (the SDK's own,
  e.g. `jitteredPrefetchValueSupplier`); the final versions pass with it.
- The sc checker of the event-structure strategy checks causal, not real-time order (addendum B2); F1 and F2 were
  also failed by the classic checker, so they do not depend on that.
