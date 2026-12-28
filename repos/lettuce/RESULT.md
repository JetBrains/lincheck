# redis/lettuce — io.lettuce:lettuce-core:7.9.0.RELEASE

JDK 17 (the default). Lettuce 7.9.0 has no relaxed-order accesses at all (no `lazySet`, `set/getRelease/Acquire/Opaque`,
`putOrdered*`, `VarHandle`), and its lock-free code is built from volatile fields, field updaters, `Atomic*`,
`ConcurrentHashMap`/`ConcurrentLinkedQueue` and `CompletableFuture`. So `jmm` cannot differ from `sc` except through
plain fields, and all four structures below are about plain interleavings.

## Scope
Chosen (4 structures, in the order of value):

- `io.lettuce.core.internal.AsyncConnectionProvider` — the per-node connection cache of the cluster client
  (`PooledClusterConnectionProvider`) and of the master/replica client (`MasterReplicaConnectionProvider`).
  A small lock-free state machine (`Sync`: phase CAS + volatile connection) over a `ConcurrentHashMap`, completed from the
  event loop while user threads close, flush or connect. Contract: class Javadoc (`AsyncConnectionProvider.java:17-24`),
  `close()` "Close all connections. Pending connections are closed using future chaining." (`:136`),
  `close(key)` (`:155`), `forEach` "Execute an action for all established and pending connections." (`:171`).
- `io.lettuce.core.failover.metrics.LockFreeSlidingTimeWindowMetrics` — the time window behind the circuit breaker of the
  7.x multi-database failover (`CircuitBreakerImpl`, `MetricsFactory.createDefaultMetrics`). It is a port of Resilience4j's
  class of the same name (header, lines 22-29), which the first run tested (first-run finding F69). The class and its
  `Clock` are package-private, so the tests live in package `io.lettuce.core.failover.metrics`, with a manual clock.
- `io.lettuce.core.cluster.models.partitions.Partitions` — the cluster topology view, shared by all cluster connections
  and reloaded in place by the topology refresh (`RedisClusterClient.java:961`). Class Javadoc (`Partitions.java:56-57`):
  "All query/read operations use the read-only view. Updates to Partitions are performed in an atomic way. Changes to the
  read-only cache become visible after the partition update is completed."
- `io.lettuce.core.support.BoundedAsyncPool` (brief's first starting point) — counters (`AtomicInteger`) plus two
  `ConcurrentLinkedQueue`s; `maxTotal = 1`, `maxIdle = 1`, `minIdle = 0`, a factory that completes synchronously.

Left out:
- `io.lettuce.core.protocol.SharedLock` (package-private): every access is volatile, a CAS or under its `ReentrantLock`,
  so `jmm` cannot add anything; the per-thread writer counts live in a **static** `ThreadLocal<WeakHashMap>`
  (static state survives between explored executions, addendum B3 / L20, and weak references are not deterministic);
  the exclusive lock busy-waits with a CAS loop while holding the lock.
- `io.lettuce.core.internal.AsyncCloseable` — an interface; nothing to test. (It is the connection type of
  `AsyncConnectionProvider`, tested above.)
- `io.lettuce.core.RedisPublisher` — the reactive command state machine needs a command, an endpoint and a subscriber
  protocol around it; too heavy for the budget, and its fields are volatile/updaters as well.
- `CommandWrapper` (lock-free callback array): a callback registered after `complete()` is silently dropped and resets the
  completion marker, but `CompleteableCommand` promises nothing about late registration — no contract to test against.
- Everything that needs a Netty channel or a server (`DefaultEndpoint`, `CommandHandler`, `ConnectionWatchdog`), and the
  health checks (`HealthCheckImpl` runs on its own static thread pool).

## Results
Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations, 1 operation before (2 for the metrics test) and
1 after. Finding tests: one custom scenario, 5 000 invocations (10 000 for the metrics one). Checker timeout 100 s
(finding tests) or 120 s (random tests). `hunt-run-class` order: `jmm`, then `sc`, then `classic`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AsyncConnectionProviderTest | io.lettuce.core.internal.AsyncConnectionProvider | connect, complete, closeKey, closeAll, closes | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingConnectionProviderCloseNullTest | io.lettuce.core.internal.AsyncConnectionProvider | custom: complete ‖ close(key) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingConnectionProviderForEachNullTest | io.lettuce.core.internal.AsyncConnectionProvider | custom: complete ‖ forEach(action) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| io.lettuce.core.failover.metrics.LockFreeSlidingTimeWindowMetricsTest | io.lettuce.core.failover.metrics.LockFreeSlidingTimeWindowMetrics (window 2 s) | recordSuccess, recordFailure, getSnapshot, advanceOneSecond | PASS | TIMEOUT | TIMEOUT | NO-FINDING by random scenarios; see F2 |
| io.lettuce.core.failover.metrics.FindingSlidingWindowStaleTailTest | io.lettuce.core.failover.metrics.LockFreeSlidingTimeWindowMetrics (window 2 s) | custom scenario of first-run F69 | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F2) |
| PartitionsTest | io.lettuce.core.cluster.models.partitions.Partitions | reloadOne, reloadTwo, firstNode, size, nodeIds | TIMEOUT | FAIL (checker error) | FAIL (checker error) | TOOL-GAP (G2) |
| FindingPartitionsReloadTornReadTest | io.lettuce.core.cluster.models.partitions.Partitions | custom: reload ‖ getPartition(0) | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingPartitionsReloadPickTest | Partitions, as used by `randomkey()` | custom: reload ‖ size() + getPartition(size − 1) | FAIL | FAIL | FAIL | consequence of F3 in `randomkey()` (two calls; not a Partitions contract by itself) |
| BoundedAsyncPoolTest | io.lettuce.core.support.BoundedAsyncPool | acquire, release, objectCount, idle | FAIL | FAIL | FAIL | BY-DESIGN (F4) |
| FindingBoundedPoolMaxTotalTest | io.lettuce.core.support.BoundedAsyncPool | custom: acquire ‖ acquire | FAIL | FAIL | FAIL | BY-DESIGN (F4) |

## Findings

### F1. `AsyncConnectionProvider` hands a `null` connection to `close(key)`, `close()` and `forEach`: NullPointerException, connection never closed — BUG-SC
- Tests: `tests/FindingConnectionProviderCloseNullTest.kt`, `tests/FindingConnectionProviderForEachNullTest.kt`,
  `tests/AsyncConnectionProviderTest.kt`; logs: `out/logs/FindingConnectionProviderCloseNullTest.{classic,sc,jmm}.log`,
  `out/logs/FindingConnectionProviderForEachNullTest.{classic,sc,jmm}.log`, `out/logs/AsyncConnectionProviderTest.*.log`.
- Scenario and results (one pending connection attempt for key `"k"`; `closes()` counts `closeAsync()` calls):

  | Thread 1 | Thread 2 |
  |---|---|
  | connect(): ok | |
  | complete(): true | closeKey(): NullPointerException |
  | closes(): 0 | |

  Sequentially `close("k")` either closes the established connection or chains the close to the pending future
  (`future.thenAccept`), so it returns normally and the connection is closed once. The `forEach` variant returns
  `flushAll(): action got null` (the action is handed `null`). The random test found two more paths with the same cause:
  `complete() ‖ closeAll(): NullPointerException` (classic) and `closeAll() ‖ connect(): NullPointerException` (sc, jmm:
  `getSynchronizer` sees `closed` and calls `createdSync.cancel()`, `AsyncConnectionProvider.java:87-88, 251-253`).
- Explanation: the connect future's callback in `Sync`'s constructor first moves the phase with a CAS and only then stores
  the connection (`AsyncConnectionProvider.java:233` `PHASE.compareAndSet(this, PHASE_IN_PROGRESS, PHASE_COMPLETE)`,
  then `:236` `Sync.this.connection = connection;`, a volatile store). `doWithConnection` trusts the phase:
  `if (isComplete()) action.accept(connection);` (`:262-263`, `isComplete()` at `:278-280`). A thread that runs
  `doWithConnection` between lines 233 and 236 reads phase `COMPLETE` and `connection == null`. `close(key)` has already
  removed the entry (`:165`), so `AsyncCloseable::closeAsync` on `null` throws and the connection that the event loop is
  about to store is never closed. All accesses are volatile or CAS; one thread switch between two adjacent statements of
  the completing thread is enough (classic trace: `phase.compareAndSet(0, 1): true`, switch, `closeKey()` throws, then
  `connection = TestConnection#1`).
- Contract: `close(K key)` "Close a connection by its connection {@code key}. Pending connections are closed using future
  chaining." (`AsyncConnectionProvider.java:155`); `close()` "Close all connections." (`:136`); `forEach(Consumer)`
  "Execute an action for all established and pending connections." (`:171`). Production callers:
  `PooledClusterConnectionProvider.flushCommands`/`setAutoFlushCommands`/`closeStaleConnections`/`close`
  (`PooledClusterConnectionProvider.java:647, 642, 604-606, 550`) and the same in `MasterReplicaConnectionProvider`
  (`:238, 252, 209, 229`).
- Hardware: not needed — an interleaving bug (classic, sc and jmm all fail).
- Upstream: **the symptom is known, the cause was not found.** redis/lettuce#1301 (2020) reports exactly this
  `NullPointerException at AsyncConnectionProvider$Sync.doWithConnection(AsyncConnectionProvider.java:266)` from
  `forEach` ← `PooledClusterConnectionProvider.flushCommands`; the maintainer answered "there should be no way that the
  action callback object is `null`" and added guards for a null action and a null sync (commit f8d2b8b), not for the
  null connection. #1331 (master/replica, NPE inside the `setAutoFlushCommands` lambda) was closed as its duplicate;
  later comments report the NPE again on 5.3.1 and "6.18". The code is unchanged on `main` (checked 2026-12-08).
  #3997 (open) is a different race in the same class (eviction of a newer same-key entry).
- Confidence: high (mature checker plus both experimental ones, trace explained line by line, matches field reports).

### F2. `LockFreeSlidingTimeWindowMetrics` (port of Resilience4j's): a recorded call leaves the 2-second window one second early — BUG-SC (first-run F69 present in the copy)
- Test: `tests/FindingSlidingWindowStaleTailTest.kt`, log: `out/logs/io.lettuce.core.failover.metrics.FindingSlidingWindowStaleTailTest.classic.log`.
- Scenario and results (window 2 s, clock at 0 at construction, moved to 2 s with no calls):

  | Thread 1 | Thread 2 |
  |---|---|
  | advanceOneSecond(): void | |
  | advanceOneSecond(): void | |
  | recordSuccess(): void | recordFailure(): void |
  | advanceOneSecond(): void | |
  | getSnapshot(): s=0 f=1 | |

  The success is recorded at 2 s and the snapshot is taken at 3 s, so in every order of the three parallel calls the
  snapshot holds both calls (`s=1 f=1`); observed `s=0 f=1`.
- Explanation (classic trace replayed against the 7.9.0 source): thread 2 reads `tailRef` (slice 1, time 0) at
  `LockFreeSlidingTimeWindowMetrics.java:143` and is preempted. Thread 1 records at 2 s: a two-slice catch-up appends
  (0, 1 s) and (1, 2 s) and records into (1, 2 s); then the clock moves to 3 s. Thread 2 continues with its stale tail:
  `tail.timeSlice` is now processed (`:144`), `now` = 3 s (`:146`), `elapsedSlices` = min(3, 2) = 2 (`:170`),
  `nextSecond` = 0 and `nextTime` = 2 s (`:179-180`), `updateWindow(0, 2 s)` (`:185`). The guard
  `if (second != nextSecond || time < tailTimeSlice.time) return;` (`:212`) lets it through: the slice index wrapped
  around and the times are equal. A second slice for 2 s is appended without the live slice (1, 2 s) being marked
  processed (`:216-230`); the next advance to 3 s drops that live slice as head and subtracts thread 1's call
  (`discard`, `PackedAggregation.java:72-79`). All accesses are volatile or CAS: an ABA on the slice index.
- Contract: class Javadoc, `LockFreeSlidingTimeWindowMetrics.java:43-44` "The algorithm needs to ensure that only one
  thread succeeds in advancing the time slice, i.e. a single time slice is advanced not multiple." and `:48` "It also
  needs to ensure that no stats updates are lost by updating a time slice in the past."
- Relevance in Lettuce: the default window is 2 s (`CircuitBreakerConfig.java:29`, `DEFAULT_METRICS_WINDOW_SIZE = 2`;
  the builder rejects less than 2, `:226-227`), the size for which the first run's verifier derived that the bug needs
  only a pause that straddles one second boundary after the window was idle for at least 2 s. Every circuit breaker gets
  this class (`MetricsFactory.java:22-23`, `CircuitBreakerImpl.java:52-53, 187`). Effect: one slice's calls leave the
  window one slice early; the failure rate of the next evaluation is computed from fewer calls.
- Hardware: not attempted (interleaving bug; needs a real clock crossing a second boundary during a pause).
- Upstream: known in Resilience4j — resilience4j/resilience4j#2574 (open, 0 comments) with fix PR #2575 (open, not
  merged). Not reported to redis/lettuce (searched issues for the class name: only the porting PR #3521 and #3574);
  the file is identical on lettuce `main` (2026-12-08).
- Confidence: high (same trace as the first run's F69; sc/jmm time out on the CAS loops, so only the classic checker
  supports it, as in the first run).

### F3. `Partitions.getPartition(int)` reads the list that `reload()` is clearing: `IndexOutOfBoundsException` or `null` during a topology refresh — BUG-SC
- Tests: `tests/FindingPartitionsReloadTornReadTest.kt` (the contract violation) and `tests/FindingPartitionsReloadPickTest.kt`
  (the `randomkey()` usage); logs: `out/logs/FindingPartitionsReloadTornReadTest.{classic,sc,jmm}.log`,
  `out/logs/FindingPartitionsReloadPickTest.{classic,sc,jmm}.log`.
- Scenario and results (topology `[n4, n5]`, reloaded to `[n3]`):

  | Thread 1 | Thread 2 |
  |---|---|
  | reloadOne(): void | firstNode(): IndexOutOfBoundsException |

  Every state the topology ever has (`[n4, n5]` before, `[n3]` after) has a node at index 0, so `getPartition(0)` must
  return `n4` or `n3`. classic and sc report `IndexOutOfBoundsException`; jmm reports `null` (see Notes).
  The `randomkey()` shape (`size()` then `getPartition(size − 1)`) gives `pickLast(): IndexOutOfBoundsException` under all
  three checkers.
- Explanation: `getPartition(int)` returns `partitions.get(index)` (`Partitions.java:264-265`), the mutable source
  `ArrayList`, without the `lock`. `reload` holds the lock while it runs `this.partitions.clear()` and
  `this.partitions.addAll(partitions)` and only then rebuilds the read view (`:277-281`). A reader between `clear()` and
  `addAll()` sees an empty list: `ArrayList.get` throws (classic trace: `size ➜ 0`). By the JDK 17 code (`ArrayList.java:652-653`,
  `size = 0` is written before the slots are nulled) a reader that passed the size check before `clear()` and reads the slot
  after it gets `null`. `RedisAdvancedClusterAsyncCommandsImpl.randomkey()` (`:563-568`) and its reactive twin (`:427-433`)
  take `size()` from the read view and the index from the source list, so a refresh that runs `reload` on the shared object
  (`RedisClusterClient.java:961`) makes `randomkey()` throw `IndexOutOfBoundsException` or `NullPointerException`
  (`partition.getUri()` on `null`) — also when the topology simply shrinks between the two calls.
- Contract: `Partitions.java:56-57` (quoted in Scope) and the method's own Javadoc, `:262` "@return the requested element
  using the read-view." — it does not use the read view.
- Hardware: not needed (interleaving bug).
- Upstream: not found (searched redis/lettuce issues for `getPartition`, `randomkey`, `Partitions` + reload); the method
  is unchanged on `main` (2026-12-08).
- Confidence: high for the behaviour; medium for the impact (`randomkey()` in cluster mode is the only production caller
  of `getPartition(int)`; user code calling it is exposed too).

### F4. `BoundedAsyncPool` creates two objects with `maxTotal = 1` — BY-DESIGN
- Test: `tests/FindingBoundedPoolMaxTotalTest.kt`; logs `out/logs/FindingBoundedPoolMaxTotalTest.{classic,sc,jmm}.log`
  (also found by `BoundedAsyncPoolTest`).
- Scenario and results: `acquire(): ok ‖ acquire(): ok`, then `objectCount(): 2` (sequentially one acquire gets
  `NoSuchElementException: Pool exhausted`).
- Explanation: `makeObject0` reads the object count (`BoundedAsyncPool.java:241`) before it increments the creation
  counter (`:242`) and checks `maxTotal < total + creations` (`:244`). The other acquire's whole creation (`:242`, `:295`
  `objectCount.incrementAndGet()`, `:310` `objectsInCreationCount.decrementAndGet()`) fits between the two reads, so it is
  counted in neither and both creations pass. Plain interleaving of `AtomicInteger` accesses.
- Contract: `getMaxTotal()` says "the maximum number of objects that can be allocated by the pool ... at a given time"
  (`:435-436`), but the class Javadoc weakens it: "Object pool bounds are maintained on a best-effort basis ..."
  (`:20-22`). The stated reason is asynchronous creation, not this check; still, the documentation allows exceeding the
  bound, hence BY-DESIGN.
- Upstream: not found.
- Confidence: high that it happens; whether it is a bug is the maintainers' call.

## Tool gaps and limitations met
- **G1 (L16)**: the first version of `FindingConnectionProviderCloseNullTest` passed the connection factory as a Kotlin
  lambda that read a field of the test instance. Under `sc` and `jmm` every replay failed with
  `Expected to replay event with label [0, 60] Read^req(FindingConnectionProviderCloseNullTest@4::pending) but got
  Read^req(FindingConnectionProviderCloseNullTest@38::pending)` (the test instance changes identity between executions;
  the lambda's captured field `arg$1` is not tracked: `[WARN] Failed to get object field offset for field arg$1`), and the
  logs grew to 454 MB (`jmm`) and 339 MB (`sc`) in 48 s. Fixed in the test with a named factory class
  (`PendingConnectionFactory`); the re-run overwrote those logs (I had first truncated them).
- **G2 (L15/L16 family)**: `PartitionsTest` (random) under `sc` and `jmm`: replay divergence right after Kotlin's
  `listOf(a, b)` (`Arrays.asList` → `Arrays$ArrayList.<init>`: `Expected to replay event ... Read^req(Partitions@5::lock)
  but got Write(ArrayList@18::a, 6)`, then `... but got Freeze(ArrayList@18::a)`), also in single-threaded scenarios; the
  minimisation ends in "Wow! You've caught a bug in Lincheck". No verdict from either. `classic` timed out (120 s, three of
  eight scenarios), probably the two 16 384-slot arrays that every `reload` allocates (`Partitions.java:180-181`).
- **G3 (L15 family)**: an `IndexOutOfBoundsException` from `ArrayList.get` is built by the JDK
  (`Preconditions.outOfBounds` → `List.of` over a varargs `Number[]`), and the replay of that array read fails
  (`Read^req(Number[]@52[0]) but got Read^req(Number[]@83[0])`, "Non-determinism found"). The checker reports the invalid
  first execution before the error, so the `sc` verdicts of the Partitions finding tests stand.
- **G4 (L26)**: `LockFreeSlidingTimeWindowMetrics` under `sc`/`jmm`: TIMEOUT at 100 s (custom scenario, 3 parallel
  operations) and at 120 s (random, two of eight scenarios done). CAS retry loops plus many volatile reads.

## Notes
- First-run copy (GUIDE-RUN2 §4): Lettuce carries a port of Resilience4j's `LockFreeSlidingTimeWindowMetrics`
  (VarHandles replaced by field updaters, slow-call tracking removed). The first run's F69 is **present** in the copy (F2);
  the guard at `LockFreeSlidingTimeWindowMetrics.java:212` is the same `time < tailTimeSlice.time`.
- `FindingPartitionsReloadTornReadTest.jmm` reported `firstNode(): null` for a different reason than the `null` described
  in F3: the reader read the new node `n3` from the list and then its `nodeId` field as the default `null` (the graph's
  `rf` of `nodeId` is the node's allocation), i.e. unsafe publication through the plain `ArrayList` stores. Not claimed as
  a candidate: `sc` already fails, and on HotSpot the node's stores come before later allocations (`SingletonList`,
  `toArray`) whose store-store barrier orders them, while the reader's field load depends on the loaded reference.
- `FindingPartitionsReloadPickTest` asserts that `size()` + `getPartition(size − 1)` behaves atomically, which `Partitions`
  never promised for two calls; it is kept because it is exactly what `randomkey()` does, not as a Partitions verdict.
  `pickLast` was removed from `PartitionsTest` for the same reason before that class ran.
- The finding tests do not assert their failure: FAIL is the expected result of each finding test.
- `hunt-*` calls: 16 of 18 (1 fetch, 4 compiles, 11 `hunt-run-class`).
