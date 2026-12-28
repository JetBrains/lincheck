# Verification — redis/lettuce (io.lettuce:lettuce-core:7.9.0.RELEASE, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `AsyncConnectionProvider` null connection (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 222–280 and callers; classic re-run of both finding tests (FAIL); upstream #1301/#1331 stack traces against the 5.1.7/5.2.1/5.3.1 sources; consequences in `PooledClusterConnectionProvider`, `ClusterDistributionChannelWriter`, `RedisChannelHandler`, `AbstractRedisClient` |
| F2 `LockFreeSlidingTimeWindowMetrics` stale-tail ABA (BUG-SC) | REAL-BUG (BUG-SC, medium) | source 141–242 against Resilience4j's original and first-run F69; classic re-run (FAIL) and hand replay of the trace; use in `CircuitBreakerImpl`; upstream |
| F3 `Partitions.getPartition(int)` torn read (BUG-SC) | REAL-BUG (BUG-SC, medium) | source 56–57, 262–285; JDK 17 `ArrayList` get/clear/addAll; classic re-run of both finding tests (FAIL); callers (`randomkey()`) and refresh path; upstream |
| F4 `BoundedAsyncPool` exceeds `maxTotal = 1` (BY-DESIGN) | BY-DESIGN | source 229–310; class Javadoc and `maxTotal` Javadoc; classic re-run (FAIL) |

## F1. AsyncConnectionProvider marks a pending connection complete before storing it: close(key), close() and forEach get null

**Source.** `Sync`'s callback on the connect future (`AsyncConnectionProvider.java:222-239`) first does
`PHASE.compareAndSet(this, PHASE_IN_PROGRESS, PHASE_COMPLETE)` (:233) and only then the volatile store
`Sync.this.connection = connection` (:236). `doWithConnection` decides by the phase alone:
`if (isComplete()) action.accept(connection); else future.thenAccept(action);` (:260-267, `isComplete()` :278-280;
the BiConsumer twin :269-276). A caller between :233 and :236 runs the action at once with `connection == null`.
`close(key)` has already removed the entry (:163-165) and calls `AsyncCloseable::closeAsync` on `null` (:166).
`close()` runs `closeable.closeAsync()` in a `forEach(BiConsumer)` (:139-152): the NPE leaves `ConcurrentHashMap.forEach`
and the entries not yet visited are not closed either. `getSynchronizer` reaches the same window through
`createdSync.cancel()` when `closed` is set concurrently (:87-88, :251-254), as the agent's random `sc` run shows.
All accesses are volatile/CAS; one thread switch between two adjacent statements of the completing thread suffices.
The agent's explanation is correct.

**Who uses it, on which threads.** `PooledClusterConnectionProvider` (cluster node connections, :100, :117) and
`MasterReplicaConnectionProvider` (master/replica, also with Sentinel-provided topology, :53, :71); nothing else.
The Sync callback runs on the thread that completes the node connect future (the Netty event loop that finishes the
handshake, `AbstractRedisClient.java:436-443`, or the async executor for READ connections,
`PooledClusterConnectionProvider.java:748-756`). It races with user threads in `flushCommands()` (:647),
`setAutoFlushCommands()` (:642) and `StatefulRedisClusterConnection.close()` → `ClusterDistributionChannelWriter.closeAsync()`
(:456) → `PooledClusterConnectionProvider.closeAsync()` (:550), and with the topology refresh in
`closeStaleConnections()` → `close(key)` (:604-606). Master/replica: :238, :252, :209, :229. A pending connect exists
whenever a command is routed to a node that has no connection yet.

**Is the connection leaked for good?** No, but for the life of the client. The provider forgets it, and nothing chains a
close to its future. Every node connection is also registered in the client's `closeableResources`
(`AbstractRedisClient.java:442`) and its channel in the client's channel group, so `RedisClusterClient.shutdown()` closes
it. Until then the socket stays open (and auto-reconnects).
Not run, derived from source: on the `close()` path the NPE escapes `RedisChannelHandler.closeAsync()` after it set
`ST_CLOSED` (:164-167) and before it attached the handler that completes `closeFuture` (:169-179). A second `close()` then
returns that never-completed future (:159-161) and `join()`s it forever, and `client.shutdown()` collects it in
`closeResources()` (`AbstractRedisClient.java:552-556, 587`) and `get()`s without a timeout (:503).

**Contract.** `AsyncConnectionProvider.java:155` "Close a connection by its connection {@code key}. Pending connections are
closed using future chaining."; :136 "Close all connections. Pending connections are closed using future chaining.";
:171 "Execute an action for all established and pending connections." The class is in an `internal` package; the finding
stands through Lettuce's own callers listed above.

**Checker artefacts.** None: `classic` runs the real code; the failure is an NPE in the library's own frames, objects are
created in the test instance, no static state, no reflection.

**Evidence.** Re-run `classic`: `verify-logs/FindingConnectionProviderCloseNullTest.classic.log` FAIL —
`complete(): true ‖ closeKey(): NullPointerException`, then `closes(): 0`; trace: `phase.compareAndSet(0, 1): true` at :233,
switch, `connections.remove("k")` at :165, `phase.get(): 1` at :279, `connection ➜ null` at :263,
`action.accept(null): threw NullPointerException`, then `connection = TestConnection#1` at :236.
`verify-logs/FindingConnectionProviderForEachNullTest.classic.log` FAIL — `flushAll(): action got null`.
Sequentially `close("k")` returns normally and closes the connection once in both orders.

**Upstream.** Matches #1301/#1331. #1301 (cluster, 5.2.1, closed 2020-06-08 "we cannot do here without further
knowledge"): `NullPointerException at io.lettuce.core.internal.AsyncConnectionProvider$Sync.doWithConnection(AsyncConnectionProvider.java:266)`
← `AsyncConnectionProvider.lambda$forEach$3(AsyncConnectionProvider.java:190)` ← `ConcurrentHashMap$ValuesView.forEach` ←
`PooledClusterConnectionProvider.flushCommands(PooledClusterConnectionProvider.java:555)`. #1331 (master/replica "sentinel
mode", 5.1.7, closed as duplicate): the same frames from `MasterSlaveConnectionProvider.flushCommands(...:240)`, and a second
trace `at io.lettuce.core.masterslave.MasterSlaveConnectionProvider.lambda$setAutoFlushCommands$0(MasterSlaveConnectionProvider.java:253)`
← `doWithConnection(AsyncConnectionProvider.java:266)`. In the 5.1.7 and 5.2.1 sources line 266 is
`action.accept(connection);` (inside `doWithConnection(Consumer)`) and line 190 is the `forEach`; MasterSlave line 253 is
`connectionProvider.forEach(connection -> connection.setAutoFlushCommands(autoFlush));` — the lambda can throw only on a
`null` connection. The 2020 fix f8d2b8b ("Add guards to catch null arguments in AsyncConnectionProvider.forEach(…) #1301")
added `LettuceAssert.notNull(action)` and `if (sync != null)`; a comment on #1331 then shows the same NPE on 5.3.1 at
`doWithConnection(AsyncConnectionProvider.java:273)` ← `lambda$forEach$3(...:195)`, and line 273 of 5.3.1 is again
`action.accept(connection);` — which leaves the null connection as the only cause. `AsyncConnectionProvider.java` on `main`
is identical to 7.9.0 (2026-12-08). The frames cannot tell F1's window apart from a Sync that completed with a `null` value,
but no factory in Lettuce completes a connect future with `null`, and the reports say the NPE is intermittent.

**Severity.** high: user-facing `close()`, `flushCommands()`, `setAutoFlushCommands()` and the refresh's
`closeStaleConnections()` throw, and node connections stay open until client shutdown.

## F2. LockFreeSlidingTimeWindowMetrics drops a recorded call one second early when a thread advances the window from a stale tail

**Source.** Same lines as first-run F69. Lettuce's copy (`LockFreeSlidingTimeWindowMetrics.java`) differs from
Resilience4j's only in the header-listed modifications (:27-29): `AtomicReferenceFieldUpdater`s instead of VarHandles
(:58-68) and no duration/slow-call tracking (`record(Outcome)` :103-123, `snapshot` :284-287). `advanceTimeSlice` (:141-187)
and `updateWindow` (:189-242) are line-for-line the same algorithm; the guard is
`if (second != nextSecond || time < tailTimeSlice.time) return;` (:212). A thread that read `tailRef` at :143 before a
full-round catch-up resumes with the old tail (slice 1, time 0), computes `elapsedSlices = min(3, 2)` (:170) and proposes
(0, 2 s) (:179-180, :185); the live tail is (1, 2 s), so the index matches after wrapping and the equal time is not `<`:
a second slice for 2 s is appended (:216-230) without the live slice being marked processed, and the next advance drops
that live slice as head, subtracting its calls (:217-218, `PackedAggregation.discard` :72-79). All accesses volatile/CAS.

**Reachability.** Every circuit breaker of the multi-database failover client uses it
(`MetricsFactory.java:22-23` ← `CircuitBreakerImpl.java:52-53, 187`), fed by every command result
(`MultiDbOutboundHandler.java:65, 81`, `DatabaseCommandTracker.java:94, 118, 138`); the default window is 2 s
(`CircuitBreakerConfig.java:29`, minimum 2, :226-227). `evaluateMetrics` opens the breaker on
`failureRate >= threshold && failureCount >= minimumNumberOfFailures` (`CircuitBreakerImpl.java:140-148`), so the dropped
slice makes one evaluation use fewer calls (a dropped success raises the failure rate, a dropped failure lowers the count).
By the timing worked out for W = 2: no call during one whole slice, then a thread paused across the next slice boundary
between :143 and :146.

**Contract.** `CircuitBreakerMetrics.java:11` "Time-based: Automatic expiration of old data outside the window" and :9
"Thread-safe: Safe for concurrent access from multiple threads"; `CircuitBreakerConfig.java:221` "Set the metrics window size
in seconds. Metrics are collected over this time window."; class Javadoc `LockFreeSlidingTimeWindowMetrics.java:43-44`
"only one thread succeeds in advancing the time slice, i.e. a single time slice is advanced not multiple" and :48 "no stats
updates are lost".

**Evidence.** Re-run `classic`: `verify-logs/io.lettuce.core.failover.metrics.FindingSlidingWindowStaleTailTest.classic.log`
FAIL — `getSnapshot(): s=0 f=1` at 3 s; every order of `recordSuccess()`+`advanceOneSecond()` ‖ `recordFailure()` gives
`s=1 f=1` (recomputed by hand). Trace: T2 `tailRef ➜ Node#1` (:143), switch; T1 two catch-up slices and its record; T2
`clock.monotonicTime(): 3000000000` (:146), `Math.min(3, 2): 2` (:170), `updateWindow(0, 2000000000)` (:185), append and
`headRef.compareAndSet(Node#3, Node#4)` (:227); next round `updateWindow(1, 3000000000)` discards the head with
`IntArray#7[3] ➜ 1` (T1's call). `sc`/`jmm` TIMEOUT (agent's logs; CAS loops), so only `classic` supports it, as for F69.

**Upstream.** Not found in redis/lettuce (issues mention the class only in the porting PR #3521 and #3574); the file on
`main` is identical to 7.9.0. Known in Resilience4j: #2574 open (0 comments), fix PR #2575 open, not merged (2026-12-08).

**Severity.** medium: statistics of the failover circuit breaker are off for one evaluation window.

## F3. Partitions.getPartition(int) reads the internal list that reload() is clearing

**Source.** `getPartition(int)` is `return partitions.get(index);` (`Partitions.java:264-266`) on the internal
`ArrayList` (:69), without the `lock`. `reload` holds the lock and runs `this.partitions.clear()` (:279),
`this.partitions.addAll(partitions)` (:280), then `updateCache()` (:281), which publishes the read view through the
volatile `nodeReadView` (:196). JDK 17 `ArrayList.get` is `Objects.checkIndex(index, size); return elementData(index);`
(:427-428); `clear()` writes `size = 0` before nulling the slots (:652-653); `addAll` writes the new size last (:679-680).
A reader between :279 and :280 throws `IndexOutOfBoundsException`; a reader that passed `checkIndex` before `clear()` and
reads the slot after it gets `null` (derived from the JDK source, not shown by a run).

**Thread-safety statement.** `Partitions.java:55-58`: "All query/read operations use the read-only view. Updates to
Partitions are performed in an atomic way. Changes to the read-only cache become visible after the partition update is
completed." `getPartition(int)`'s own Javadoc, :262: "@return the requested element using the read-view." The internal list
is documented as needing synchronization (:221-225, `getPartitions()`), which `getPartition(int)` does not take.

**Who calls it concurrently with a refresh.** `RedisAdvancedClusterAsyncCommandsImpl.randomkey()` (:563-568) and the reactive
twin (:427-433), on user threads, with the connection's `Partitions` — the client's shared instance
(`RedisClusterClient.java:700, 817, 993`). The refresh calls `this.partitions.reload(...)` on that instance on every refresh,
changed or not (`RedisClusterClient.java:961`), in the `thenAccept` of `loadPartitionsAsync()`, i.e. on the thread that
finishes loading the topology. `randomkey()` then throws `IndexOutOfBoundsException` (or NPE at `partition.getUri()` on a
`null` node) instead of returning a future. Independently, `randomkey()` takes `size()` from the read view and the index
from the list, so a refresh that shrinks the topology between the two calls also throws (the `Pick` test), and would even
with a read-view `getPartition(int)`.

**Checker artefacts.** None for the `classic` failures. The agent's `jmm` "null" (default `nodeId` of a node published by
plain `ArrayList` stores) is a different, unclaimed shape; G2/G3 are replay errors after the reported execution.

**Evidence.** Re-run `classic`: `verify-logs/FindingPartitionsReloadTornReadTest.classic.log` FAIL —
`reloadOne(): void ‖ firstNode(): IndexOutOfBoundsException`; trace: `partitions.clear()`, `addAll` reads
`elementData` (ArrayList :677), switch, reader throws from `Partitions.getPartition(Partitions.java:265)`, then
`size ➜ 0`, `System.arraycopy`, `size = 1`. Both states `[n4, n5]` and `[n3]` have a node at index 0.
`verify-logs/FindingPartitionsReloadPickTest.classic.log` FAIL — `size(): 2`, switch, the whole reload, then
`getPartition(1)` throws (recompiled first: the `.kt` was newer than `out/classes`).

**Upstream.** Not found (issue searches for `randomkey`, `IndexOutOfBoundsException`, `getPartition`, `Partitions`);
`Partitions.java` on `main` is identical to 7.9.0.

**Severity.** medium: an index query of the topology view, and the one command built on it (`randomkey()` in cluster mode),
throw while a refresh reloads the topology; slot routing (`getPartitionBySlot`, volatile caches) is not affected.

## F4. BoundedAsyncPool with maxTotal = 1 lets two concurrent acquires create two objects

**Source.** `acquire0` checks `getObjectCount() + getCreationInProgress()` (:229-231); `makeObject0` reads
`getObjectCount()` (:241) before `objectsInCreationCount.incrementAndGet()` (:242) and checks
`maxTotal < total + creations` (:244). The other acquire's whole synchronous creation (:242, :295 `objectCount.incrementAndGet()`,
:310 `objectsInCreationCount.decrementAndGet()`) fits between :241 and :242 and is counted in neither, so both create.
Re-run `classic`: `verify-logs/FindingBoundedPoolMaxTotalTest.classic.log` FAIL — `acquire(): ok ‖ acquire(): ok`,
`objectCount(): 2`; the switch is right after `getObjectCount(): 0` in `makeObject0`.

**Contract.** `getMaxTotal()` (:435-436) and `BoundedPoolConfig.Builder.maxTotal` (:159-161) describe "the maximum number of
objects that can be allocated by the pool ... at a given time", but the class Javadoc qualifies every bound,
`BoundedAsyncPool.java:20-22`: "Object pool bounds are maintained on a best-effort basis as bounds are maintained upon object
request whereas the actual object creation might finish at a later time. You might see temporarily slight differences in
object usage vs. pool count ...". The stated reason is asynchronous creation, not this check, but "best-effort" bounds allow
an overshoot under concurrent acquires; the extra object is destroyed on release once idle exceeds `maxIdle`.
BY-DESIGN. Upstream: not found (#3609 is a different leak on cancelled acquires).

## Runs made

All with `HUNT_LOG_DIR=repos/lettuce/out/verify-logs`, JDK 17, checker timeout 120 s; 7 `hunt-*` calls, no jcstress, no herd.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-run FindingConnectionProviderCloseNullTest classic` | FAIL (closeKey NPE, closes 0) |
| 2 | `hunt-run FindingConnectionProviderForEachNullTest classic` | FAIL (action got null) |
| 3 | `hunt-run io.lettuce.core.failover.metrics.FindingSlidingWindowStaleTailTest classic` | FAIL (s=0 f=1) |
| 4 | `hunt-run FindingPartitionsReloadTornReadTest classic` | FAIL (IndexOutOfBoundsException) |
| 5 | `hunt-compile` (FindingPartitionsReloadPickTest.kt was newer than out/classes) | compiled 11 files |
| 6 | `hunt-run FindingPartitionsReloadPickTest classic` | FAIL (IndexOutOfBoundsException) |
| 7 | `hunt-run FindingBoundedPoolMaxTotalTest classic` | FAIL (objectCount 2) |

Edited in place: `explanations/F1.md` (connection open until client shutdown, the `close()` loop, the upstream
frames checked against the old sources), `stories/F1.json` (no "stale" mark on a read that misses no write; last row),
`explanations/F2.md` (timing condition, differences of the port), `explanations/F3.md` (classic only; refresh thread and
unconditional reload). All three stories pass `--check-story`.
