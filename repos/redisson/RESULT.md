# redisson/redisson — org.redisson:redisson:4.8.0

## Scope
Scout pass: 8 `hunt-*` calls (cap 10), 3 structures, JDK 17, no jcstress.
Every candidate below is provisional and fails under plain interleavings already;
nothing in this repository was found that fails only under the relaxed model.

The artifact contains no relaxed access at all:
`grep -rlE "lazySet|putOrdered|setRelease|setOpaque|getAcquire|getOpaque|getPlain|weakCompareAndSet|sun.misc.Unsafe|VarHandle|FieldUpdater" sources`
returns nothing, and `synchronized` is used only in a JMX helper.
The in-JVM parts are built from `Atomic*`, `volatile`, `ConcurrentHashMap`, `ConcurrentLinkedQueue`,
`Semaphore` and `CompletableFuture`, so `jmm` can differ from `sc` only through plain fields
(or through the JDK classes' own acquire/release accesses).
The plain fields I found are guarded on both sides, set once before use, or matter only for time-based expiry:
`SpinLock.nestedLevel` (between a CAS and a volatile `set`), `LFUCachedValue.accessCount/mapKey` (`ReentrantLock`),
`RedissonCountDownLatchEntry.counter` (callers hold an `AsyncSemaphore`),
`AbstractCacheMap.removalListener` and `RandomXoshiro256PlusPlus.stateRef` (set once),
`StdCachedValue.lastAccess/creationTime` (written by readers without synchronization, read only for expiry).

Chosen (most of Redisson needs a Redis server; these three do not):

- `org.redisson.misc.AsyncSemaphore` — the asynchronous permit hand-off used for pub/sub locks and connection pools
  (an `AtomicInteger` and a `FastRemovalQueue` of `CompletableFuture`s). No class documentation;
  the checked property is that at rest no permit is lost and no waiter is stranded.
- `org.redisson.cache.LRUCacheMap` (`AbstractCacheMap` over a `ConcurrentHashMap` plus a `FastRemovalQueue`),
  size limit 1, no TTL — the eviction bookkeeping is a second structure updated next to the map.
  `Cache<K, V> extends ConcurrentMap<K, V>`; class Javadoc: "LRU (least recently used) cache."
- `org.redisson.RedissonLockEntry` together with `SemaphorePubSub.onMessage` / `LockPubSub.onMessage` —
  the "queue my listener, then look at the latch" / "run a listener, then release the latch" hand-off between
  an asynchronous waiter of `RSemaphore` / `RLock` and the pub/sub thread (GUIDE §3a item 3). No class documentation.

Left out: `FastRemovalQueue` on its own (exercised through the two classes above; third-structure cap),
`LFUCacheMap` (same `AbstractCacheMap` code paths as F2/F3; cap), `ReferenceCacheMap` (soft/weak references),
`NoneCacheMap` (plain delegation to `ConcurrentHashMap`), `SpinLock`, `AsyncCountDownLatch`, `WrappedLock`,
`RandomXoshiro256PlusPlus` (its CAS loop goes through `AtomicStampedReference.get(int[])` and `Arrays.copyOf`,
which write to and allocate arrays inside JDK code the checker does not analyze — expected tool gaps, not run),
load balancers, connection pools, `PublishSubscribeService` and everything else that needs Netty channels or a
server.

## Results
Custom scenarios only (no random scenarios were run); 2 threads; the default sequential specification
(the test class run sequentially) except in `FindingLruPutIfAbsentNoEvictionTest`.
The five `Finding…` classes were run inside `RedissonFindingsSuite` (one JVM per checker, see Notes),
`AsyncSemaphoreTest` and the control class alone.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AsyncSemaphoreTest | org.redisson.misc.AsyncSemaphore | acquire, release, cancel of a queued future; 4 scenarios | not run | not run | PASS | NO-FINDING |
| org.redisson.pubsub.FindingLockEntryLostWakeupTest | org.redisson.RedissonLockEntry + org.redisson.pubsub.SemaphorePubSub.onMessage | waiter step ‖ message delivery | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| org.redisson.pubsub.LockEntryReleaseFirstControlTest | org.redisson.RedissonLockEntry, notifier statements swapped in the test | waiter step ‖ message delivery (latch first) | not run | not run | PASS | control for F1 |
| FindingLruOrphanedEntryTest | org.redisson.cache.LRUCacheMap | put ‖ put, then put, put, get | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| FindingLruStaleQueueNodeTest | org.redisson.cache.LRUCacheMap | putIfAbsent ‖ remove, then put, put, get | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| FindingLruOvershootTest | org.redisson.cache.LRUCacheMap | put ‖ put, then size, put, size | FAIL | FAIL | FAIL | BUG-SC candidate (F2, weakest symptom) |
| FindingLruPutIfAbsentNoEvictionTest | org.redisson.cache.LRUCacheMap | putIfAbsent, putIfAbsent, size in one thread; explicit specification | FAIL | FAIL | FAIL | BUG-SC candidate, sequential (F3) |
| RedissonFindingsSuite | runner of the five classes above | — | FAIL | FAIL | FAIL | not a test of its own |

`AsyncSemaphoreTest.jmm` (52.7 s): scenario 1 (acquire ‖ release) ended after 135 executions and scenario 2
(cancel of a queued future ‖ release) after 303, both below the cap of 1000 — the checker had no further
execution to explore; scenarios 3 (acquire, release ‖ acquire, release) and 4 (acquire, acquire ‖ release,
acquire) stopped at the cap and are not exhaustive.

## Findings

### F1. A release / unlock message can miss an asynchronous waiter that is just queueing its listener — BUG-SC candidate
- Test: `tests/LockEntryHandoffTests.kt` (`org.redisson.pubsub.FindingLockEntryLostWakeupTest`, first scenario);
  logs: `out/logs/RedissonFindingsSuite.{jmm,sc,classic}.log`,
  extracts `out/logs/by-class/org.redisson.pubsub.FindingLockEntryLostWakeupTest.{jmm,sc,classic}.log`.
- Scenario and results (identical under `classic`, `sc` and `jmm`; found after 7, 3 and 3 executions):

  | Thread 1 | Thread 2 |
  |---|---|
  | waitForMessage(): void | permitReleased(): void |
  | retryCount(): 0 | |
  | latchPermits(): 1 | |
  | listenerStillQueued(): true | |

  `permitReleased()` is `SemaphorePubSub.onMessage(entry, 1)`.
  `waitForMessage()` is the step `RedissonSemaphore.acquireAsync` takes after a failed attempt
  (`RedissonSemaphore.java:225-231`; `RedissonLock.lockAsync` has the same step at `RedissonLock.java:425-437`):
  `if (entry.getLatch().tryAcquire()) retry(); else entry.addListener(retry)`.
  In both sequential orders the waiter retries exactly once (`retryCount(): 1`);
  here it never does, although the latch holds a permit and the listener is queued.
- Explanation (`classic` trace and the `sc` / `jmm` graphs agree):
  the pub/sub thread runs `value.tryRunListener()` (`SemaphorePubSub.java:40`), whose `listeners.poll()`
  (`RedissonLockEntry.java:69`) finds the queue empty — volatile reads of `ConcurrentLinkedQueue.head`,
  `Node.item`, `Node.next`;
  the waiter then runs `latch.tryAcquire()` → false (volatile read of `AbstractQueuedSynchronizer.state` = 0),
  `listeners.add(listener)` (`RedissonLockEntry.java:61`, a CAS on `Node.next`) and the re-check
  `latch.tryAcquire()` → false (`RedissonLockEntry.java:63`, `state` still 0);
  only then the pub/sub thread runs `value.getLatch().release(…)` (`SemaphorePubSub.java:42`, CAS of `state` 0 → 1).
  Every access is volatile or a CAS, so this is a plain interleaving; relaxed memory is not involved.
  The notifier looks at the listener queue *before* it sets the latch, the waiter sets (queues) before it looks:
  the window between the two statements of `onMessage` is unprotected.
  `LockPubSub.onMessage` has the same two statements for `UNLOCK_MESSAGE` (`LockPubSub.java:44-46`).
- Consequence, from reading (no server in the test):
  the listener stays queued until the next message or until another waiter calls `addListener`.
  `RedissonSemaphore.acquireAsync(int, RedissonLockEntry, CompletableFuture)` has no timer on this path
  (`RedissonSemaphore.java:203-233`), so the future of `RSemaphore.acquireAsync()` stays incomplete although
  a permit is available; `RedissonPermitExpirableSemaphore.acquireAsync` likewise when no permit has a timeout
  (`RedissonPermitExpirableSemaphore.java:275-298`).
  `RedissonLock.lockAsync` falls back to a timer of `ttl` ms when `ttl >= 0` (`RedissonLock.java:439-446`),
  i.e. it is late by up to the remaining lease time.
- Contract: `RSemaphoreAsync.acquireAsync()`: "Acquires a permit. Waits if necessary until a permit became
  available." (`api/RSemaphoreAsync.java:50-51`); `RLockAsync.lockAsync()`: "Acquires the lock. Waits if necessary
  until lock became available."
  The maintainer's own issue #5762 (2024-04-08) is titled "RSemaphore, RPermitExpirableSemaphore miss release
  messages and wait a defined timeout before a next attempt or hang"; its fix (commit 2b6f2fda79) added the
  re-check `if (latch.tryAcquire()) tryRunListener();` to `addListener`.
  That closes the case "message fully processed before the listener is queued", not the case found here.
  `RedissonLockEntry` itself has no documentation.
- Hardware: not run (scout mode; not a relaxed-memory pattern). The window is two adjacent statements.
- Upstream: this interleaving not found
  (searched issues and pull requests for RedissonLockEntry, tryRunListener, LockPubSub, SemaphorePubSub,
  "missed unlock message", acquireAsync).
  Related: #5762 (above); #3891, closed 2026-06-18 with the maintainer describing a missed unlock notification
  ("falls back to its TTL-bounded poll, so it wakes only when the watchdog lease (~30s) expires") as fixed;
  #5070 (open) reports `tryLock` timing out on a free lock.
  `RedissonLockEntry`, `LockPubSub` and `SemaphorePubSub` are unchanged on `master` (64d5fbf7c7, 2026-11-18).
- Control: `LockEntryReleaseFirstControlTest` runs the same waiter step against a notifier written in the test
  that performs the two statements in the opposite order
  (`entry.getLatch().release(Math.min(entry.acquired(), 1)); entry.tryRunListener();`).
  `jmm` PASS after 16 executions, the checker having no further execution to explore
  (`out/logs/org.redisson.pubsub.LockEntryReleaseFirstControlTest.jmm.log`); `sc` and `classic` not run.
  So in this scenario the order of the two statements is what loses the wakeup.
- Verified: FAIL under all three checkers with the same results; explained from the library lines;
  control passes under `jmm`.
  Not verified: the second scenario of the class (`LockPubSub.onMessage`) was not reached because the first one
  fails; the end-to-end effect on `acquireAsync()` rests on reading, not on a run against a server.
- Confidence: high that the interleaving exists; medium-high for the stranded `acquireAsync()`.

### F2. LRUCacheMap: the eviction queue and the map are updated separately, so the size limit is lost for good — BUG-SC candidate
- Tests: `tests/LruCacheMapTests.kt` (`FindingLruOrphanedEntryTest`, `FindingLruStaleQueueNodeTest`,
  `FindingLruOvershootTest`); logs: `out/logs/RedissonFindingsSuite.{jmm,sc,classic}.log`,
  extracts in `out/logs/by-class/`.
  All three use `LRUCacheMap<Int, Int>(1, 0, 0)` (size 1, no TTL) and fail with the same results under
  `classic`, `sc` and `jmm`.
- (a) Orphaned entry — found after 10 (`classic`), 741 (`sc`), 767 (`jmm`) executions:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | get(1): 1 | |
  | put(1, 9): 1 | put(3, 3): null |
  | put(5, 5): null | |
  | put(6, 6): null | |
  | get(1): 9 | |

  Sequentially a cache of size 1 holds only the last key, so the final `get(1)` is `null`.
  `put` queues its new entry (`onValueCreate(entry)`, `AbstractCacheMap.java:198` → `queue.add`,
  `LRUCacheMap.java:38`) before it stores it (`map.put(key, entry)`, `AbstractCacheMap.java:199`).
  In between, thread 2's `put(3, 3)` finds the map full and evicts (`LRUCacheMap.java:54-56`):
  `queue.poll()` gives the old entry of key 1 a second chance because it was read
  (`FastRemovalQueue.java:163-166`) and claims the fresh entry instead (`node.claim()`,
  `FastRemovalQueue.java:168/239`, a `getAndSet(null)`);
  `map.remove(removedValue.getKey(), removedValue)` (`LRUCacheMap.java:56`) then reads the *old* entry in the
  map (`jmm` graph: `T1:215 … Node.val read=StdCachedValue#4`, `ConcurrentHashMap.replaceNode`) and removes nothing.
  Thread 1 stores the fresh entry afterwards (`T0:410 Write Volatile … Node.val write=StdCachedValue#25`).
  The entry is now in the map and in no queue: no later `put` can evict it, a `get` cannot re-queue it
  (`moveToTail` finds no index entry), and the cache holds one entry more than its limit from then on.
  The racing accesses are volatile reads/writes and CASes (`ConcurrentHashMap` table slots are read with
  acquire and written by CAS or release); no weak read is needed.
  The class also contains a second scenario without reads (put(2, 2) ‖ put(3, 3), put(4, 4)); it was not
  reached because the first one fails.
- (b) Stale queue node — found after 7 / 13 / 13 executions:

  | Thread 1 | Thread 2 |
  |---|---|
  | putIfAbsent(1, 1): null | remove(1): 1 |
  | put(2, 2): null | |
  | put(3, 3): null | |
  | get(2): 2 | |

  `putIfAbsent` stores first (`AbstractCacheMap.java:490`) and queues last (`:500`).
  `remove(1)` in between takes the entry out of the map (`:270`) and finds nothing to remove from the queue
  (`queue.remove(value)` → `false`, `LRUCacheMap.java:43`, `FastRemovalQueue.java:76-78`);
  thread 1 then queues an entry that is no longer mapped.
  The eviction of `put(3, 3)` is spent on it (`queue.poll(): StdCachedValue#1`,
  `map.remove(1, StdCachedValue#1): false`), key 2 survives, and the cache stays one entry above the limit.
- (c) Overshoot — found after 7 / 2 / 2 executions:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | put(2, 2): null | put(3, 3): null |
  | size(): 2 | |
  | put(4, 4): null | |
  | size(): 2 | |

  Check-then-act: one thread evicts (`AbstractCacheMap.java:193-195`) and has not inserted yet (`:199`),
  the other sees room (`isFull`, `:254-262`) and inserts without evicting.
  Each `put` evicts at most one entry, so the excess is never corrected.
  This symptom is bounded by the number of concurrent writers; (a) and (b) add one entry per occurrence.
- Contract: the documentation does not promise the property these tests assume —
  no Javadoc states a hard size bound or says anything about concurrent use.
  What exists: `LRUCacheMap`: "LRU (least recently used) cache.", `Cache extends ConcurrentMap`;
  `LocalCachedMapOptions.cacheSize`: "Defines local cache size. If size is 0 then local cache is unbounded.";
  and the project's own tests on `master`, which assert the bound, also after concurrent traffic:
  `LFUCacheMapTest.concurrentTrafficRespectsMaxSizeAndDoesNotThrow` (8 threads of put/get/remove, then
  `assertThat(map.size()).isLessThanOrEqualTo(maxSize)`), `AbstractCacheMapTest` ("eviction should hold the
  line at maxSize"), `LFUCacheMapTest` ("no entry may be lost and the size bound must still hold").
  Linearizability of the eviction order is not promised and not assumed: the three scenarios only observe
  whether a key that every sequential order evicts is still there, or the size at rest.
- Hardware: not run (scout mode; plain interleavings).
- Upstream: not found (searched LRUCacheMap, LFUCacheMap, AbstractCacheMap, "cacheSize", "local cache size",
  "putIfAbsent local cache"). `AbstractCacheMap`, `LRUCacheMap`, `FastRemovalQueue` are unchanged on `master`.
  `LFUCacheMap` shares `AbstractCacheMap.put/putIfAbsent` and evicts with `accessMap.pollFirstEntry()`
  (`LFUCacheMap.java:195-205`); the same races are expected there but were not run.
- Verified: FAIL under all three checkers; (a) explained from the `jmm` graph and the `classic` trace,
  (b) and (c) from the `classic` traces. Not verified: any reproduction with real threads.
- Confidence: high for the behaviour; medium that the maintainers treat it as a bug rather than as a soft limit
  ((a) and (b) are the stronger cases: an entry the LRU policy can never reach, an eviction that evicts nothing).

### F3. `putIfAbsent` never evicts: a size-limited cache grows without bound, in one thread — BUG-SC candidate (sequential)
- Test: `tests/LruCacheMapTests.kt` (`FindingLruPutIfAbsentNoEvictionTest`, explicit specification
  `CacheOfOneSpec`: a cache limited to one entry holds at most one); logs as above,
  extracts `out/logs/by-class/FindingLruPutIfAbsentNoEvictionTest.*.log`.
- Scenario and results (one thread; first execution under all three checkers):

  | Thread 1 |
  |---|
  | putIfAbsent(1, 1): null |
  | putIfAbsent(2, 2): null |
  | size(): 2 |

- Explanation: `AbstractCacheMap.putIfAbsent` inserts first (`map.putIfAbsent(key, entry)`,
  `AbstractCacheMap.java:490`) and asks `isFull(key)` afterwards (`:495`).
  `isFull` returns `!map.containsKey(key)` once the map is at its limit (`:258-259`), and the key has just been
  inserted, so it is always `false` and `onMapFull()` (`:497`) is never reached
  (`classic` trace: `map.size(): 2`, `map.containsKey(2): true`, `isFull(2): false`).
  The code has been in this shape since at least January 2024 (commit 0482efe147).
  Reachable through `RLocalCachedMap.fastPutIfAbsent` / `putIfAbsent` in `StoreMode.LOCALCACHE`
  (`RedissonLocalCachedMap.java:847` and `:1347`).
- Contract: as in F2 — only the size parameter and "Defines local cache size…"; nothing says that `putIfAbsent`
  evicts. The code itself calls `isFull` and `onMapFull()` in `putIfAbsent`, which shows the intent.
  The explicit specification encodes my reading of that intent, not a documented sentence.
- Hardware: not applicable (single thread).
- Upstream: not found; no upstream test covers `putIfAbsent` on a full cache.
- Verified: FAIL under all three checkers in a single-threaded scenario, explained from the trace.
- Confidence: high.

## Tool gaps and limitations met
- No tool gap: `classic`, `sc` and `jmm` agree on every class that ran under more than one of them.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` at the start of `AsyncSemaphoreTest.jmm.log`
  (the capturing lambda of `AsyncSemaphore.acquire`, `AsyncSemaphore.java:61`); the run completed normally.
- A passing run says nothing about coverage unless `-Dlincheck.logLevel=INFO` is passed (used for every run here):
  scenarios 3 and 4 of `AsyncSemaphoreTest` stopped at the cap of 1000 executions.
- The event-structure checker needed 741 (`sc`) and 767 (`jmm`) executions, about 38 s, for the interleaving of
  F2 (a) that `classic` reaches in 10 executions (one context switch).
- The checker replaces `System.currentTimeMillis()` by a constant, so time-based expiry of the caches
  (TTL, max idle) cannot be explored; the tests use caches without it.

## Notes
- Calls (8): `hunt-fetch`; `hunt-compile`; `hunt-run RedissonFindingsSuite jmm` (FAIL, 42.9 s), `… sc`
  (FAIL, 44.2 s), `… classic` (FAIL, 4.5 s); `hunt-run AsyncSemaphoreTest jmm` (PASS, 52.7 s);
  a second `hunt-compile` after adding the control class (the existing test classes were not changed);
  `hunt-run-class org.redisson.pubsub.LockEntryReleaseFirstControlTest` (`jmm` PASS, 2.9 s) —
  the runs with `HUNT_JVM_ARGS="-Dlincheck.logLevel=INFO"`. No test was run twice.
  `hunt-run` was used instead of `hunt-run-class` for the suite to keep each call below the shell's 10-minute
  limit; the order jmm, sc, classic is the one `hunt-run-class` uses.
- `RedissonFindingsSuite` calls the `classic` / `sc` / `jmm` method of each finding class in turn and prints one
  `HUNT_SUB_RESULT` line per class, so that five small classes take one queue slot per checker.
  Each finding class has its own three methods and can be run alone, e.g.
  `bin/hunt-run-class repos/redisson org.redisson.pubsub.FindingLockEntryLostWakeupTest 120`.
  `out/logs/by-class/` holds the per-class parts of the three suite logs (first line says so).
- The finding tests do not assert their failure: FAIL is the expected result.
- `FindingLockEntryLostWakeupTest` is in package `org.redisson.pubsub` because `onMessage` is protected.
  Its waiter step is two library calls written out in the test (quoted from the lines given in F1);
  the notifier and `addListener` are the library's own code.
- From reading, not tested:
  - `RedissonCountDownLatch.await(entry)` (asynchronous path, `RedissonCountDownLatch.java:76-100`) reads the
    count from the server and then calls `entry.addListener` with no re-check;
    `CountDownLatchPubSub.onMessage` drains the listeners and opens the latch (`CountDownLatchPubSub.java:43-50`).
    A zero-count message handled between the two leaves `awaitAsync()` incomplete. Needs a model of the server.
  - `LockPubSub.onMessage` for `READ_UNLOCK_MESSAGE` releases `getQueueLength()` permits (`LockPubSub.java:50`):
    a synchronous waiter that has not parked yet is not counted.
  - `FastRemovalQueue.add(x)` returns without queueing when another thread has indexed, but not yet queued,
    the same element (`FastRemovalQueue.java:54-60`), so `add(x); poll()` can return `null`;
    `moveToTail` can set the flag after `poll` has read it; `size()` / `isEmpty()` lag behind `queue.add`
    (`FastRemovalQueue.java:70-71`). Redisson's callers add distinct objects, `AsyncSemaphore.tryRun` re-checks
    after `isEmpty()`, and nothing documents these operations, so I did not test them.
- `out/upstream/` holds the `master` files compared (64d5fbf7c7) and the upstream tests quoted.
