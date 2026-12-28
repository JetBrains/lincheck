# mongodb/mongo-java-driver (org.mongodb:mongodb-driver-core:5.17.0) — verification

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ConcurrentPool`: an item released while the pool closes stays open in the closed pool (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source of `release`/`close`; `DefaultConnectionPool` callers and threads; nothing closes the item later; CMAP spec text; classic re-run FAIL; upstream |
| F2 `ConcurrentPool`: `get()` can hand out an item that a concurrent `close()` closes (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source of `get`/`close`; the driver's checks after `pool.get` (`shouldPrune`, `opened()`) and what the first write does; CMAP spec text; classic re-run FAIL; upstream |
| F3 `RoundTripTimeSampler`: two concurrent `addSample` break the 10-sample window (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source of `RecentSamples.add`; the two adding threads of `DefaultServerMonitor`; where the minimum goes (public `ServerDescription`, CSOT), the average is unaffected; SDAM spec text; classic re-run FAIL with the raised loop threshold; upstream |
| F4 `RoundTripTimeSampler`: `addSample` racing `reset` throws `NoSuchElementException` (BUG-SC) | **BY-DESIGN** | source; which thread can see the exception and what catches it; classic re-run FAIL; no user-visible path |

## The package is internal

Every candidate lives in `com.mongodb.internal.connection`.
`com/mongodb/internal/connection/package-info.java`: "This package contains internal functionality that may change at
any time." and `@Internal`, whose Javadoc (`com/mongodb/annotations/Internal.java`) says "Signifies that a public API
element is intended for internal use only."
`ConcurrentPool.java:49`: "This class is not part of the public API and may be removed or changed at any time".
`RoundTripTimeSampler` is package-private.
So each candidate counts only through the driver's own use of the class.
Both classes have exactly one production user: `DefaultConnectionPool` (`new ConcurrentPool`, `DefaultConnectionPool.java:170`)
and `DefaultServerMonitor` (`DefaultServerMonitor.java:105`).

Correction to `RESULT.md`: the `@ThreadSafe` at `ConcurrentPool.java:312` is on the private inner class
`StateAndPermits`, not on `ConcurrentPool`; `DefaultConnectionPool` itself is `@ThreadSafe` (`DefaultConnectionPool.java:127`).
`ConcurrentPool` is public, not package-private.

No checker artefact of addendum §B1/§B3 applies to any of the four: every racing access is volatile, locked or a CAS
inside the JDK's `ConcurrentLinkedDeque`, the failures are plain interleavings shown by the `classic` checker (real
memory), the objects are created per invocation, there is no static state, reflection, record or clone.

## F1. A connection checked in while the pool closes stays open in the closed pool

**Source.** `ConcurrentPool.release` (`ConcurrentPool.java:114-130`) reads `stateAndPermits.closed()` (volatile `closed`,
lines 118, 452-454) and only then calls `available.addLast(t)` (line 126) and `releasePermit()` (line 129).
`close()` (lines 242-251) sets `closed = true` under the lock (`StateAndPermits.close`, lines 417-429) and walks the
deque's iterator, closing and removing each item (lines 244-249).
If `close()` runs between line 118 and the link CAS inside `addLast`, it sees an empty deque; the item is linked
afterwards.
Nothing closes it later: `get`/`getImmediate` throw on a closed pool (`throwIfClosedOrPaused`, lines 443-444),
a second `close()` is a no-op (`stateAndPermits.close()` returns `false`, line 243), and `prune` runs only from the
pool's maintenance, which `DefaultConnectionPool.close()` shuts down right after `pool.close()` (`DefaultConnectionPool.java:321-323`,
`BackgroundMaintenanceManager.close`, lines 1497-1501).

**Driver path.** The items are `UsageTrackingInternalConnection`s (`DefaultConnectionPool.java:131`).
`release` is called by the thread that checks a connection in — `PooledConnection.close()` →
`openConcurrencyLimiter.tryHandOverOrRelease(wrapped)` → `pool.release(openConnection)` (lines 674-684, 1150-1164) —
and by the maintenance thread (`ensureMinSize` → `openImmediatelyAndTryHandOverOrRelease`, lines 434-437, 1002).
`close` is `DefaultServer.close()` → `connectionPool.close()` (`DefaultServer.java:164-166`) → `pool.close()`
(`DefaultConnectionPool.java:321-322`), reached from `MongoClient.close()` through the cluster
(`AbstractMultiServerCluster.java:122-127`) and when a server leaves the topology (lines 161, 372-376, 446).
Effect: a user operation that returns its connection at that moment leaves the connection's socket open in a closed
pool; the driver never closes it and never sends its `ConnectionClosedEvent` (the item factory's `close`,
`DefaultConnectionPool.java:879-884`, is never called). It stays open as long as the pool object is reachable
(the closed cluster keeps its server map), at best until a JDK socket Cleaner closes the descriptor after GC.
This contradicts `MongoClient.close()`'s Javadoc (driver-sync `MongoClient.java:44-45` on `main`): "Close the client,
which will close all underlying cached resources, including, for example, sockets and background monitoring threads."

**Contract.** CMAP spec (mongodb/specifications@135c9d8292d1, `source/connection-monitoring-and-pooling/connection-monitoring-and-pooling.md`),
lines 249-250: "When a Pool is closed, the following behaviors change: Checking in a Connection to the Pool
automatically closes the Connection"; lines 389-392: "When a pool is closed, it MUST first close all available
Connections in that pool. ... In use Connections MUST be closed when they are checked in to the closed pool."
`DefaultConnectionPool` cites CMAP as its specification (e.g. `DefaultConnectionPool.java:155-158`, 1455-1457).

**Evidence.** `classic` FAIL (verifier re-run, `out/verify-logs/…FindingPoolReleaseCloseTest.classic.log`):
thread 1 reads `closed → false`, enters `linkLast`, switches before `p.next.compareAndSet(null, Node#2)`;
thread 2 runs all of `close()` (`closed = true` at line 421, `iter.hasNext(): false` at line 245); thread 1 links
the node and releases its permit. Results `idle(): 1`, `open(): 1`; in either sequential order the item is closed.
`sc` and `jmm` FAIL too (agent logs).

**Upstream.** Not found: JIRA GET searches (ConcurrentPool + close; "checked in" + "closed pool"; pool close leak).
JAVA-4156 (Backlog) is about in-use connections closed late after `MongoClient.close`, not never closed.
`ConcurrentPool.java`, `DefaultConnectionPool.java` on `main` (82176a03dfe9, 2026-12-08) are identical to 5.17.0.

**Severity.** high: a resource leak (an open socket, no close event) after `MongoClient.close()` or a server removal.
Explanation and story reviewed; added the server-removal path, the no-op second `close()` and "until GC".

## F2. `get()` can hand out a connection that a concurrent `close()` closes

**Source.** `get` checks the flag only while taking a permit under the lock (`ConcurrentPool.java:153`,
`acquirePermit` lines 358-384, `throwIfClosedOrPaused` lines 362-364, 443-444) and polls the deque afterwards (line 157).
`close()` takes each item from the weakly consistent iterator (line 246), closes it (line 247) and removes it after
(line 248). A `get` that took its permit before `closed = true` (line 421) polls the same item and returns it.

**Driver path.** `DefaultConnectionPool.get` (lines 194-209) → `getPooledConnection` → `pool.get` (lines 341-352;
`getAsync` the same, line 237). The checks after `pool.get` do not catch a closed connection: `shouldPrune`
(lines 467-468) looks at generation, life time and idle time only, and `connection.opened()` (line 200) stays `true`
because `InternalStreamConnection.close()` sets only `isClosed` (`InternalStreamConnection.java:375-385`).
The user's operation then fails at its first write with `MongoSocketClosedException("Cannot write to a closed stream")`
(lines 893-897), or with a socket error if the close lands while the command is in flight — "a connection handed out
and then closed under the user". Events: `ConnectionClosedEvent(POOL_CLOSED)` before the `ConnectionCheckedOutEvent`,
and a second `ConnectionClosedEvent` at check-in (`PooledConnection.close`, lines 679-680).

**Contract.** CMAP lines 389-393 (as F1, plus "Attempting to check out a Connection MUST result in an error"): close
closes the available connections, in-use ones only at check-in; line 152: "A Connection MUST NOT be used after it is
closed." No sequential order explains a checkout that succeeds with a connection the close treated as available.
The agent's "CMAP violation" refers to lines 389-392; confirmed.

**Evidence.** `classic` FAIL (verifier re-run, `out/verify-logs/…FindingPoolGetCloseTest.classic.log`): thread 1's
`pollLast` reads `p.next ➜ Node#2` and switches; thread 2 runs `stateAndPermits.close(): true`, `iter.next(): PoolItem#1`;
thread 1 finishes `pollLast` (unlink) and returns the item; thread 2 calls `close(PoolItem#1)`, `iter.remove()`.
`heldItem(1): closed`. `sc`/`jmm` FAIL too (agent logs). The driver path was read, not run.

**Upstream.** Not found (same searches; JAVA-3647, "Race condition between closing a connection and reusing it", is a
different race fixed in 4.0.1). Unchanged on `main`.

**Severity.** medium: only an operation overlapping a pool close is hit; it fails with a retryable socket error
(`CommandOperationHelper.java:96`) where it should either complete (get first) or fail with
`MongoServerUnavailableException` (close first). The lead may weigh it as high ("a core operation throws").
Explanation reviewed; added the driver section (`opened()` stays true, the first write throws, CMAP line 152).

## F3. Two concurrent `addSample` calls break the 10-sample minimum-RTT window until the next reset

**Source.** `RecentSamples.add` (`RoundTripTimeSampler.java:56-61`): `if (samples.size() == MAX_SIZE) samples.removeFirst();
samples.add(sample);` on a `ConcurrentLinkedDeque` (line 53). Two adds that both read 9 both append → 11; `size() == 10`
never holds again, so the deque only grows until `reset()` (lines 63-65), and `min()` (line 69) is the minimum of all
samples since the overshoot. (At 10 samples the same follows when one `size()` falls between the other add's
`removeFirst()` and its append — by reading.)

**Driver path.** One sampler per server (`DefaultServerMonitor.java:105`), written by two threads: the `ServerMonitor`
thread on each new monitoring connection (line 283; line 335 only in polling mode) and the `RoundTripTimeMonitor`
thread, started in streaming mode (line 206) and never stopped until close, on every ping (line 568) and every new RTT
connection (line 558). `reset()` is called only by the `ServerMonitor` thread after a failed check (line 264), right
before the reconnection whose add (line 283) can race the RTT thread.
What the window feeds: `getMin()` goes into every server description (lines 316-317), into the public
`ServerDescription.getMinRoundTripTimeNanos()` ("Get the recent min time it took to make the round trip",
`ServerDescription.java:879-888`, `@Alpha`), and into CSOT: `OperationContext.withMinRoundTripTime` (lines 233-235)
→ `TimeoutContext.timeoutIncludingRoundTrip()` (lines 170-172), used for `maxTimeMS` (`runMaxTimeMS`, lines 454-474)
and the pre-send deadline check (`InternalStreamConnection.java:564-566`). The average RTT used for server selection
(`localThresholdMS`) is a separate EWMA (`RoundTripTimeSampler.java:25`, `:35`) and is **not** affected.
So: the minimum RTT is wrong (it can only fall) until the next failed heartbeat, `maxTimeMS` comes out too large by
the difference, and the deque grows by one sample per heartbeat until then.

**Contract.** SDAM monitoring spec (mongodb/specifications@135c9d8292d1,
`source/server-discovery-and-monitoring/server-monitoring.md:444`): "Clients MUST track the minimum RTT out of the (at
most) last 10 samples." The spec's RTT-thread pseudocode (lines 704-713) uses `deque(maxlen=10)` and does `reset` and
`addSample` "with lock". Internally, `@ThreadSafe` on `RecentSamples` (line 46).

**Evidence.** `classic` FAIL (verifier re-run with the test's `loopIterationsBeforeThreadSwitch = 40`,
`out/verify-logs/…FindingRttSamplesOvershootTest.classic.log`): thread 2 `samples.size(): 9`, starts `linkLast`,
switch; thread 1 runs its whole `addSample(50)`; thread 2's `p.next.compareAndSet(null, Node#11): false`, retry, append.
Then `getMin(): 1`, `addSample(50)`, `getMin(): 1` (sequentially both 50). The agent's first `classic` run passed
falsely with the default threshold of 10 (`out/logs/before-loop-threshold/`, defect L24b: `ConcurrentLinkedDeque.size()`
walks the nodes in the initial part); its `sc`/`jmm` FAIL logs are from that first build, same scenario. The loops of
the test stay well below `loopBound` 50 (L32 does not apply).

**Upstream.** Not found (JIRA: RoundTripTimeSampler, RecentSamples → 0 hits; minRoundTripTime → JAVA-5254/5255, the
feature). Unchanged on `main`.

**Severity.** medium: a public status value and a CSOT input are wrong until the next failed heartbeat; the memory
growth is one boxed `Long` plus node per heartbeat. Rare in practice: the overshoot needs 9 RTT samples since the
monitor's last reset when its new handshake completes (short `heartbeatFrequencyMS`, slow handshake), or the narrow
10-sample window. Explanation reviewed; added "What the wrong minimum changes"; story outcome "until the next reset()".

## F4. `addSample` racing `reset` throws `NoSuchElementException`

**Source.** Confirmed: `add` reads `size() == 10` (line 57), `reset()` → `samples.clear()` (lines 28-31, 63-65) empties
the deque, `removeFirst()` (line 58) throws (`ConcurrentLinkedDeque.java:959` → `screenNullResult` `:764`, stack in the
verifier's classic log).

**Driver path.** `reset()` runs only on the `ServerMonitor` thread (`DefaultServerMonitor.java:264`), whose own adds
cannot overlap it, so the exception can only hit the `RoundTripTimeMonitor` thread (lines 558, 568). Its loop catches
`Exception` (lines 534-538), closes the RTT connection without logging, and opens a new one on the next round
(lines 529-530, 554-558). No thread dies, no user operation sees an exception; the lost sample is the first after a
reset that emptied the window anyway (the moving average skips it, `RoundTripTimeSampler.java:34-35`).

**Verdict.** BY-DESIGN — internal class, no caller exposes it. The interleaving is real (`classic` FAIL, re-run);
same root cause as F3, so a fix of F3 removes it too. `explanations/F4.md`, `stories/F4.json` left unchanged.

## Runs made by the verifier (5 `hunt-*` calls)

| Call | Result |
|---|---|
| `bin/hunt-compile repos/mongodb` (`FindingPoolGetCloseTest.kt` was newer than its class files) | 9 files compiled |
| `HUNT_LOG_DIR=repos/mongodb/out/verify-logs bin/hunt-run repos/mongodb com.mongodb.internal.connection.FindingPoolReleaseCloseTest classic 120` | FAIL, 13.8 s |
| `… FindingPoolGetCloseTest classic 120` | FAIL, 15.6 s |
| `… FindingRttSamplesOvershootTest classic 120` | FAIL, 11.5 s |
| `… FindingRttSamplesResetTest classic 120` | FAIL, 11.6 s |

GET requests: the CMAP and SDAM monitoring specs at 135c9d8292d1, `ConcurrentPool.java`, `RoundTripTimeSampler.java`,
`DefaultConnectionPool.java`, `DefaultServerMonitor.java` and driver-sync `MongoClient.java` on `main` (copies in
`out/verify-spec/`), JIRA REST searches and issues JAVA-3647, JAVA-4156, JAVA-767.
`python3 publish/build_findings_report.py --check-story` passes for `stories/F1.json`, `F2.json`, `F3.json`.
