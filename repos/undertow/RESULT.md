# undertow-io/undertow — io.undertow:undertow-core:2.4.4.Final

## Scope
Two structures of `undertow-core`, tested on JDK 17 (the class files are version 61, Java 17):

1. `io.undertow.util.FastConcurrentDirectDeque`: a copy of the JSR166 `ConcurrentLinkedDeque` plus Undertow's
   direct-removal API (`offerFirstAndReturnToken`, `offerLastAndReturnToken`, `removeToken`).
   The class comment says "Based on revision 1.88 of ConcurrentLinkedDeque. This is the version used in JDK 9 b156."
   (`FastConcurrentDirectDeque.java:85-86`). It uses the same access modes as today's JDK class: plain `VarHandle.set`
   before the publishing CAS (lines 303, 325, 357) and `setRelease` self-links (478-479, 504-505, 539-540).
   `ConcurrentDirectDeque.newInstance()` returns this class whenever it can be constructed, which is always the case on
   Java 17. Contract: "Concurrent insertion, removal, and access operations execute safely across multiple threads"
   (line 49), and the implementation comment "We believe (without full proof) that all single-element deque operations
   (e.g., addFirst, peekLast, pollLast) are linearizable" (lines 233-235).
   Two test classes: the Deque API, with the operations and options of the first run's `repos/jdk/tests/LinkedDequeTest.kt`
   (which passes for the JDK 17 class), and the token API used the way Undertow uses it (FIFO queue plus `removeToken`).
2. `io.undertow.server.handlers.cache.LRUCache`: "A non-blocking cache where entries are indexed by a key"
   (`LRUCache.java:31`): a `ConcurrentHashMap` plus an access queue (a `ConcurrentDirectDeque`) with CAS-managed tokens.
   Used from request threads by `PathHandler`, `LearningPushHandler` and `ModClusterContainer`.
   All its shared state is volatile or CAS-updated, so it can only have interleaving bugs; I tested the two
   suspicions that reading `add` (lines 83-109) raised, with one custom scenario each. No clock is read
   (`MAX_AGE_NO_EXPIRY`); keys start at 2.

Left out:
- `PortableConcurrentDirectDeque`: the fallback of the factory, unreachable on Java 17; all accesses volatile; its
  `peekFirst`/`peekLast`/`pollFirst`/`pollLast` are the same pre-fix loops (`PortableConcurrentDirectDeque.java:905-957`),
  so F1 applies to it by inspection (not run).
- `DirectBufferCache`, `LimitedBufferSlicePool`, `DefaultByteBufferPool`: direct (off-heap) buffers, thread-local caches
  keyed by `WeakHashMap`.
- `RequestLimit`, `GracefulShutdownHandler`, `InMemorySessionManager`, the framed channels: need `HttpServerExchange`s,
  connections or sessions.
- `ReferenceCountedPooled` (plain `mainFreed`/`slice`): no thread-safety contract, owned by one I/O thread.
- `SubstringMap`, `PathMatcher`, `CopyOnWriteMap`: copy-on-write with a volatile table and `synchronized` writers;
  a multi-step `match` is not promised to be atomic with path changes. `SimpleObjectPool`: a thin wrapper over
  `LinkedBlockingDeque`. Statistics classes (`ConnectorStatisticsImpl`, `MetricsHandler`): approximate by nature.

## Results
`hunt-*` calls: 8 of 18 (1 fetch, 1 compile, 6 `hunt-run-class` with a 120 s checker timeout). No herd or jcstress run:
every candidate fails under plain interleavings (`classic`), none is `jmm`-only.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| DirectDequeTest | io.undertow.util.FastConcurrentDirectDeque | addFirst, addLast, pollFirst, pollLast (8 random scenarios × 1000, 2×2 +1 +1) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| DirectDequeTokenTest | io.undertow.util.FastConcurrentDirectDeque (token API) | offer, poll, peek, removeToken of 3 initial nodes (1 custom + 8 random × 1000) | not run | not run | PASS | NO-FINDING |
| FindingDirectDequePollFirstTest | io.undertow.util.FastConcurrentDirectDeque | custom: pollFirst ‖ addFirst(0), addLast(42); then pollFirst | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingDirectDequeRemovesSecondTest | io.undertow.util.FastConcurrentDirectDeque | custom: the first run's F65 scenario | FAIL | FAIL | FAIL | BUG-SC (first run's F65, present in the copy; see F1) |
| FindingLruCacheNpeTest | io.undertow.server.handlers.cache.LRUCache | custom: add(5); add(2) ‖ remove(5), remove(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingLruCacheNoEvictionTest | io.undertow.server.handlers.cache.LRUCache | custom: add(2) ‖ add(3); then add(4), add(5), size() | FAIL | FAIL | FAIL | BUG-SC (F3) |

The `sc` and `jmm` reports of every failing class show the same scenario and the same results as `classic`.

## Findings

### F1. `FastConcurrentDirectDeque.pollFirst()` returns an element that is not the first one: the copy predates the JDK's fix for JDK-8188900 — BUG-SC
- Test: `tests/FindingDirectDequePollFirstTest.kt`; logs: `out/logs/FindingDirectDequePollFirstTest.{classic,sc,jmm}.log`
  (all FAIL). Further evidence: `tests/DirectDequeTest.kt` (logs `DirectDequeTest.*.log`) and
  `tests/FindingDirectDequeRemovesSecondTest.kt` (logs `FindingDirectDequeRemovesSecondTest.*.log`).
- Scenario and results (empty deque; the scenario of the JDK's regression test `testBug8188900`):

  | Thread 1 | Thread 2 |
  |---|---|
  | pollFirst(): 42 | addFirst(0): void |
  | | addLast(42): void |
  | *after:* pollFirst(): 0 | |

  42 is never the first element: when it is added, 0 is already in front of it. `pollFirst` may return `null` or 0.
- Explanation: `pollFirst` (`FastConcurrentDirectDeque.java:914-924`) takes `first()` once (the empty start node S,
  lines 704-719) and follows `next` links (`succ`, 681-686) to the first node with an item, which it CASes to `null`.
  Meanwhile `addFirst(0)` links N0 in front of S (`PREV.compareAndSet`, line 326) and `addLast(42)` links N42 behind S
  (`NEXT.compareAndSet`, line 358). Thread 1, already on S, reads `S.item → null`, `S.next → N42` and takes 42
  (classic trace: two thread switches). All accesses are volatile or CAS: no memory-model effect.
  The JDK fixed this in commit `10dded5f` ("8188900: ConcurrentLinkedDeque linearizability", 2017-10-13; the diff is
  saved in `upstream/jdk-commit-10dded5f-8188900.json`) by rechecking `first.prev != null` (resp. `last.next != null`)
  before returning an item in `peekFirst`, `peekLast`, `pollFirst` and `pollLast`. Undertow's four methods
  (lines 882-936) are exactly the removed lines of that diff.
  Two more symptoms of the same old code: `DirectDequeTest` (the random test that passes for the JDK 17 class) fails with
  `addLast(0); addLast(0) ‖ pollLast() = null; pollFirst() = 0` — `pollLast` returns `null` on a deque that always holds
  an element (its CAS on the old last node fails after a concurrent `addLast` + `pollFirst`, and it walks backwards to the
  front without finding an item, never looking at the new last node). And the first run's F65 (JDK-8256833, `pollFirst` removes an element after an `addFirst` put another one in
  front) is present too: `FindingDirectDequeRemovesSecondTest` fails with `addLast(1); pollFirst() = 1 ‖ addFirst(2),
  peekLast() = 1` under all three checkers. In the JDK that window is the few instructions between the recheck and the
  CAS; in Undertow's copy, which has no recheck, it spans the whole traversal.
- Contract: "We believe (without full proof) that all single-element deque operations (e.g., addFirst, peekLast,
  pollLast) are linearizable" (`FastConcurrentDirectDeque.java:233-235`, copied from the JDK); `Deque.pollFirst`:
  "Retrieves and removes the first element of this deque"; the class Javadoc: "Concurrent insertion, removal, and access
  operations execute safely across multiple threads" (line 49). The JDK treated the identical behaviour as a bug.
- Impact: Undertow itself uses the deque only as a FIFO queue (`offerLastAndReturnToken`, `poll`, `removeToken`,
  `add`/`remove(Object)`/iteration in `ActiveRequestTrackerHandler`); in that mode the old loops are linearizable and
  `DirectDequeTokenTest` passes. The failures need operations at both ends, so they hit users of the public class.
- Hardware: not needed (interleaving bug, `classic` FAIL).
- Upstream: not reported to Undertow (JIRA searches for `FastConcurrentDirectDeque`, `ConcurrentDirectDeque`, `8188900`;
  GitHub PR search). `FastConcurrentDirectDeque.java` on `main` is byte-identical to 2.4.4 (`upstream/*.main`).
  In the JDK: JDK-8188900 fixed in 2017; JDK-8256833 known since 2020, unfixed.
- Confidence: high (the same code was accepted as a bug and fixed in the JDK; the classic trace is two plain switches).

### F2. `LRUCache.add()` throws `NullPointerException` when concurrent removals empty the access queue — BUG-SC
- Test: `tests/FindingLruCacheNpeTest.kt`; logs: `out/logs/FindingLruCacheNpeTest.{classic,sc,jmm}.log` (all FAIL).
- Scenario and results (capacity 1, no expiry):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(5): void | |
  | add(2): NullPointerException | remove(5): 50 |
  | | remove(2): 20 |

  Stack trace: `NullPointerException: Cannot invoke "...LRUCache$CacheEntry.key()" because "<local100>" is null at
  io.undertow.server.handlers.cache.LRUCache.add(LRUCache.java:105)`.
- Explanation: `add` puts the new entry into the map and the queue (lines 94-100), checks `cache.size() > maxEntries`
  (line 101) and then evicts `accessQueue.poll()` (103-105) with no null check: `oldest != value` is true for `null` and
  `oldest.key()` throws. `remove(key)` takes the entry out of the map and empties its queue node with `removeToken`
  (157-163; `FastConcurrentDirectDeque.java:863-865`). In the classic trace thread 1 sees size 2, starts `poll` and reads
  the item of the first node; thread 2 removes 5 and 2; thread 1's item CAS fails, the next node is empty, `poll`
  returns `null`. All accesses volatile/CAS.
- Contract: no documented exception; `add` of a non-null key and value is expected to return normally
  ("A non-blocking cache", line 31). Undertow's own `InMemorySessionManager` polls the same kind of eviction queue and
  guards against exactly this: `if(key == null) { break; }` (`InMemorySessionManager.java:154-157`).
- Reach: needs a `remove`, `clear` or an expired-entry removal in `get` (line 119) on the same cache while an `add` evicts,
  e.g. `ModClusterContainer.failoverDomains` (add/remove/get with a 5-minute max age, lines 65, 204, 295, 459).
  `CachingResourceManager` serialises its adds and removes with a write lock; `PathHandler` never removes.
- Hardware: not needed (interleaving bug).
- Upstream: not found (Undertow JIRA: `LRUCache`, `accessQueue`, `CachingResourceManager` + `NullPointerException` —
  UNDERTOW-1906 is a different NPE in `CachingResourceManager`; GitHub PRs: `LRUCache`). Code on `main` unchanged.
- Confidence: high.

### F3. Two concurrent `LRUCache.add()`s can each "evict" their own entry; afterwards the cache never evicts again — BUG-SC
- Test: `tests/FindingLruCacheNoEvictionTest.kt`; logs: `out/logs/FindingLruCacheNoEvictionTest.{classic,sc,jmm}.log`
  (all FAIL).
- Scenario and results (empty cache, capacity 1, no expiry):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(2): void | add(3): void |
  | *after:* add(4): void | |
  | *after:* add(5): void | |
  | *after:* size(): 4 | |

  In every sequential order each add evicts its predecessor, so `size()` (`keySet().size()`) must be 1.
- Explanation: `add` puts its entry into the map (line 95) before `bumpAccess` links it into the access queue (100, 146).
  In the classic trace (one thread switch) thread 2 is paused inside `linkLast` with e3 in the map but not in the queue;
  thread 1's whole `add(2)` runs: size 2 > 1, `poll` returns its own e2 (the only queued entry), and `if (oldest != value)`
  (104) skips the eviction. Thread 2 then links e3, sees size 2, polls its own e3 and skips too. Both entries keep tokens
  for emptied nodes, and nothing re-queues them (only `get`, when the hit counter reaches a multiple of five, and only in
  LRU mode, lines 124-127; never in FIFO mode). With the queue empty, each later `add` polls its own fresh entry back and
  keeps it, so the cache grows by one entry per new key. All accesses volatile/CAS.
- Contract: "Eviction follows an LRU approach (oldest sampled entries are removed first) when the cache is out of
  capacity." (`LRUCache.java:34-35`); `maxEntries`: "Max active entries that are present in the cache." (54-57).
  In the code the sampling the comment mentions (hits modulo 5) only decides when `get` re-queues an entry
  (lines 124-127); every `add` of a new key into a full cache evicts (lines 101-106).
  The bound matters: CVE-2024-3653 (UNDERTOW-2382, PR #1639) fixed a memory DoS in `LearningPushHandler` by switching its
  per-page push maps to `LRUCache`; those caches are filled with unsynchronised `pushes.add(...)` from request threads
  (`LearningPushHandler.java:192`), and `PathHandler(cacheSize)` uses a FIFO `LRUCache` filled from request threads
  (`PathHandler.java:62, 83-94`). `CachingResourceManager` adds under a write lock and is not affected.
- Hardware: not needed (interleaving bug).
- Upstream: not found (searches as for F2). Code on `main` unchanged.
- Confidence: high that the behaviour is real, medium that it will be treated as a bug (a capacity overshoot of a
  non-blocking cache may be called acceptable; the permanent loss of eviction is the strong part).
  Tested for capacity 1 only. For larger capacities the race needs the queue to hold no entry older than the adder's
  own at its poll (an under-filled cache, or entries already outside the queue); every such self-poll leaves an entry
  that no eviction reaches. That generalisation is reasoned from the code, not tested.

## Tool gaps and limitations met
None. `LRUCache` builds its queue through reflection (`ConcurrentDirectDeque.newInstance()`, a static `Constructor`);
all three checkers handled it.

## Notes
- First run's structures: the copy carries the first run's F65 (JDK `ConcurrentLinkedDeque.pollFirst`, JDK-8256833):
  present (`FindingDirectDequeRemovesSecondTest`, all three FAIL). The JDK fix JDK-8188900, which the first run's JDK
  deque already had, is absent (F1).
- `DirectDequeTest` uses the same four operations as the first run's `LinkedDequeTest`, so its SC failure hides any
  relaxed-memory-only failure of those operations; the relaxed accesses of the copy are those of the JDK class, whose
  test passed `jmm` in the first run, and the token test (`offer/poll/peek/removeToken`) passes `jmm` here.
- `DirectDequeTokenTest` takes the tokens of the three initial nodes in the constructor, so `removeToken(i)` names the same
  node in the concurrent run and in the sequential specification.
- `upstream/` holds the files fetched with GET requests: the JDK fix commit and the `main` versions of the two Undertow
  sources.
