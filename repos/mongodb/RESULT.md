# mongodb/mongo-java-driver — org.mongodb:mongodb-driver-core:5.17.0

JDK 17 (the default). Fetched jars: `mongodb-driver-core-5.17.0`, `bson-5.17.0`, `bson-record-codec-5.17.0`.

## Scope
The driver core has no relaxed-order accesses at all: the grep of `GUIDE.md` §3a over `sources/` finds
`VarHandle`/`Unsafe`/`lazySet`-style code only in the vendored `tlschannel` I/O package.
Shared state elsewhere is volatile, atomic, guarded by a `ReentrantLock`/`StampedLock`, or kept in JDK concurrent
collections. So no `jmm`-only behaviour was expected, and the budget went to the thread-safe internal structures
of the connection layer, tested for plain-interleaving bugs (all classes package-private; the tests live in the
library's packages):

- `com.mongodb.internal.connection.ConcurrentPool` — the pool under `DefaultConnectionPool`: permits
  (`StateAndPermits`, `ReentrantLock` + volatile `permits`/`paused`/`closed`) plus idle items in a JDK
  `ConcurrentLinkedDeque`. Annotated `@ThreadSafe` (`ConcurrentPool.java:312`). Two findings, F1 and F2.
- `com.mongodb.internal.connection.RoundTripTimeSampler` with its `@ThreadSafe` inner class `RecentSamples`
  (`RoundTripTimeSampler.java:46`): written by two threads of `DefaultServerMonitor` (the `ServerMonitor` thread,
  `DefaultServerMonitor.java:264`, `:283`, `:335`, and the `RoundTripTimeMonitor` thread, `:558`, `:568`).
  Two findings, F3 and F4.
- `com.mongodb.internal.connection.ExponentiallyWeightedMovingAverage` — one `AtomicLong` updated with
  `accumulateAndGet` (the average part of the sampler). No finding.
- `com.mongodb.internal.operation.CursorResourceManager` — the `@ThreadSafe` cursor state machine
  (IDLE / OPERATION_IN_PROGRESS / CLOSE_PENDING / CLOSED) whose deferred `doClose` must be "totally ordered with
  other operations". No finding under `classic`; `sc`/`jmm` timed out.

Contracts used: the `@ThreadSafe` annotation (`com/mongodb/annotations/ThreadSafe.java`): "no sequences of accesses
(reads and writes to public fields, calls to public methods) may put the object into an invalid state, regardless of
the interleaving of those actions by the runtime, and without requiring any additional synchronization or coordination
on the part of the caller"; the CMAP spec for the pool (mongodb/specifications@135c9d8292d1,
`source/connection-monitoring-and-pooling/connection-monitoring-and-pooling.md:249-251`, `:389-392`, `:649-652`);
the SDAM monitoring spec for the sampler (same commit, `source/server-discovery-and-monitoring/server-monitoring.md:444`).
Threading contracts: an item of the pool has one owner between `get` and `release` (each test thread keeps its item in
its own slot); cursor operations are not thread-safe ("Only methods explicitly documented as thread-safe are
thread-safe", `CursorResourceManager.java:51-52`), so they run in one `nonParallelGroup`, while `close` may run in any
thread.

Left out: `ServerSessionPool` (`ServerSessionImpl` draws `UUID.randomUUID()`, and `get` needs a `Cluster`);
`DefaultConnectionPool`'s inner helpers (`OpenConcurrencyLimiter`, `StateAndGeneration`, `AsyncWorkManager`,
`BackgroundMaintenanceManager`: inner classes bound to the whole pool, executors, listeners and logging);
`ClusterClock`, `ClientMetadata`, `MongoCredentialWithCache.Cache` (every field access under one lock);
`SameObjectProvider`, `AbstractReferenceCounted` (a single atomic each); `PowerOfTwoBufferPool` (static default
instance with a scheduled pruner, `ByteBuffer`s); the cluster, monitor, stream and TLS classes (threads and sockets).
`getInUseCount`/`getAvailableCount`/`getCount` of the pool and `getMin` of the sampler are statistics; they are only
read after all threads finished.

The first run tested no copy of a structure carried here. The driver's own fork of `ConcurrentLinkedDeque` (the
brief's first starting point) no longer exists: it was removed in 2022 (upstream commit 3702de367d, "Remove copy of
ConcurrentLinkedDeque (#956)", JAVA-4630); the pool and the sampler use the JDK class. The first run's JDK finding F65
(`ConcurrentLinkedDeque.pollFirst` racing `addFirst`) does not matter for these uses: the pool takes and returns
items at the tail and promises no order, and `RecentSamples` never calls `addFirst`.

## Results
`hunt-run-class` runs `jmm` first and `sc`/`classic` only if the previous checker did not pass; 120 s per checker.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ConcurrentPoolTest | com.mongodb.internal.connection.ConcurrentPool | get(0 ms), getImmediate, release, release(prune), prune, pause, ready; 8 random scenarios × 1000 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic only) |
| ConcurrentPoolHandOffTest | com.mongodb.internal.connection.ConcurrentPool | 3 custom scenarios: getImmediate ‖ getImmediate, getImmediate ‖ prune, release ‖ getImmediate | not run | not run | PASS | NO-FINDING |
| FindingPoolReleaseCloseTest | com.mongodb.internal.connection.ConcurrentPool | custom: release ‖ close | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingPoolGetCloseTest | com.mongodb.internal.connection.ConcurrentPool | custom: get ‖ close | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingRttSamplesOvershootTest | com.mongodb.internal.connection.RoundTripTimeSampler (RecentSamples) | custom: addSample ‖ addSample at 9 samples | FAIL ¹ | FAIL | FAIL | BUG-SC (F3) |
| FindingRttSamplesResetTest | com.mongodb.internal.connection.RoundTripTimeSampler (RecentSamples) | custom: addSample ‖ reset at 10 samples | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F4) |
| ExponentiallyWeightedMovingAverageTest | com.mongodb.internal.connection.ExponentiallyWeightedMovingAverage | addSample, getAverage, reset; 8 random scenarios × 1000, 2 threads × 3 | not run | not run | PASS | NO-FINDING |
| CursorResourceManagerTest | com.mongodb.internal.operation.CursorResourceManager | 2 custom scenarios: operation ×2 ‖ close, operation + close ‖ close | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic only) |
| CursorResourceManagerCloseTest | com.mongodb.internal.operation.CursorResourceManager | custom: operation ‖ close (2000 invocations) | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic only) |

¹ The first `classic` run passed falsely (defect L24 b, see "Tool gaps"); after `loopIterationsBeforeThreadSwitch = 40`
was added to the test's options it fails. The `sc` and `jmm` logs are from the first run, before that option was added
(the operations and the scenario did not change); all three logs of the first run are kept in
`out/logs/before-loop-threshold/`.

## Findings

### F1. An item released while the pool closes stays open in the closed pool forever — BUG-SC
- Test: `tests/FindingPoolReleaseCloseTest.kt`; logs: `out/logs/com.mongodb.internal.connection.FindingPoolReleaseCloseTest.{classic,sc,jmm}.log`.
- Scenario and results (capacity 2; `idle()` = `getAvailableCount()`, `open()` = items never closed):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(0): true | |
  | release(0): void | close(): void |
  | idle(): 1 | |
  | open(): 1 | |

  In both sequential orders the item ends up closed and the pool empty: released before `close()`, it is closed by
  `close()`; released after, `release` sees the closed pool and closes it (lines 118–120).
- Explanation: `release` checks `stateAndPermits.closed()` (a volatile read, `ConcurrentPool.java:118`) and adds the
  item to the idle deque only later (`available.addLast(t)`, line 126). `close()` sets `closed` under the lock
  (`StateAndPermits.close`, line 421) and then walks the deque, closing and removing what it finds (lines 243–249).
  The classic trace: thread 1 reads `closed = false` and enters `addLast`; thread 2 runs all of `close()` and finds
  the deque empty; thread 1 then links the item (`p.next.compareAndSet(null, Node#2): true`) and releases its permit
  (line 129). The item is now idle in a closed pool: `get`/`getImmediate` throw on a closed pool, `prune` is only
  called by the pool's maintenance, which `DefaultConnectionPool.close()` stops (`DefaultConnectionPool.java:323`),
  so nothing closes it. A plain check-then-act race; every access involved is volatile, locked or a CAS.
  In the driver the release is `PooledConnection.close()` → `tryHandOverOrRelease` → `pool.release(openConnection)`
  (`DefaultConnectionPool.java:682`, `:1163`), and the close is `DefaultConnectionPool.close()` → `pool.close()`
  (`:321-322`): a connection checked in while the `MongoClient` closes keeps its socket open and never gets its
  `ConnectionClosedEvent`.
- Contract: CMAP spec (`connection-monitoring-and-pooling.md:249-251`): "When a Pool is closed, the following behaviors
  change: Checking in a Connection to the Pool automatically closes the Connection"; `:389-392`: "When a pool is
  closed, it MUST first close all available Connections in that pool. ... In use Connections MUST be closed when they
  are checked in to the closed pool." `ConcurrentPool.close` Javadoc (line 238): "Clears the pool of all objects."
- Hardware: an interleaving bug; reproduced by all three checkers. No jcstress run (not store buffering).
- Upstream: not found in JIRA (searches for ConcurrentPool, "checked in" + "closed pool", pool close/release leaks).
  JAVA-4156 (Backlog, "Connections and threads may stay active after calling `MongoClient.close`") is about
  connections that are still in use during the close and are closed later; here the connection is never closed.
  `ConcurrentPool.java` on `main` is identical to 5.17.0 (fetched 2026-12-08).
- Confidence: high that the interleaving exists (classic trace through the library code); medium on impact: it needs a
  check-in to overlap `MongoClient.close()` within a few instructions, and the leak is one connection per such overlap.

### F2. `get` can hand out an item that a concurrent `close` closes — BUG-SC (low impact)
- Test: `tests/FindingPoolGetCloseTest.kt`; logs: `out/logs/com.mongodb.internal.connection.FindingPoolGetCloseTest.{classic,sc,jmm}.log`.
- Scenario and results (capacity 2, one idle item; `heldItem(1)` = state of the item thread 1 got):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(0): true | |
  | release(0): void | |
  | get(1): true | close(): void |
  | heldItem(1): closed | |

  Sequentially either `get(1)` comes first and keeps an open item (close() finds the deque empty), or `close()` comes
  first and `get(1)` throws `MongoServerUnavailableException`.
- Explanation: `get` takes a permit under the lock, where `throwIfClosedOrPaused` reads `closed` (lines 153,
  362–364), and only then polls the deque (line 157). `close()` sets `closed` (line 421), takes each item from the
  deque's weakly consistent iterator (line 246), closes it (line 247) and removes it only afterwards (line 248).
  The classic trace: thread 1 takes its permit and starts `pollLast`; thread 2 sets `closed` and its iterator returns
  the item; thread 1 unlinks the item and returns it; thread 2 closes it. (Closing at line 247 before `get` polls at
  line 157 gives the same result.) In the driver, `DefaultConnectionPool.get` then hands out a connection whose
  socket is closed (`getPooledConnection` checks generation and age, not `isClosed()`, `DefaultConnectionPool.java:467-468`),
  emits `ConnectionCheckedOutEvent` after its `ConnectionClosedEvent`, and closes it again at check-in.
- Contract: CMAP spec `:389-392`: close "MUST first close all available Connections"; "In use Connections MUST be
  closed when they are checked in to the closed pool" — so the pool must not close a connection it hands out.
- Hardware: interleaving bug, all three checkers.
- Upstream: not found (same searches as F1).
- Confidence: high that the interleaving exists; low on impact: the operation that raced the close fails with a
  socket error instead of "pool closed" during client shutdown. The maintainers may consider it acceptable.

### F3. Two concurrent `addSample` calls break the 10-sample window of the RTT sampler for good — BUG-SC
- Test: `tests/FindingRttSamplesOvershootTest.kt`; logs: `out/logs/com.mongodb.internal.connection.FindingRttSamplesOvershootTest.{classic,sc,jmm}.log`.
- Scenario and results (`fill()` adds 1 and then eight times 50):

  | Thread 1 | Thread 2 |
  |---|---|
  | fill(): void | |
  | addSample(50): void | addSample(50): void |
  | getMin(): 1 | |
  | addSample(50): void | |
  | getMin(): 1 | |

  Sequentially the 11th sample pushes the oldest one (1) out, and both `getMin()` calls return 50.
- Explanation: `RecentSamples.add` removes the oldest sample only when `samples.size() == MAX_SIZE` (10)
  (`RoundTripTimeSampler.java:57-58`) and then appends (line 60). Check and append are separate steps on a
  `ConcurrentLinkedDeque`. The classic trace: thread 2 reads size 9 and starts linking its node; thread 1 runs its
  whole `addSample`, also reads size 9 and appends; thread 2's CAS then retries and appends: 11 samples. From then on
  `size()` never equals 10 again, so no sample is ever removed (the post part shows it: one more add, 12 samples,
  `getMin()` still 1) until the next `reset()`. `getMin()` (line 69) reports the minimum over every sample since the
  overshoot, and the deque grows by one sample per heartbeat.
  Two threads do write the same sampler (`DefaultServerMonitor.java:105`): the `ServerMonitor` thread on every new
  monitoring connection (`:283`; also on every polling check, `:335`, but then no RTT thread runs), and the
  `RoundTripTimeMonitor` thread, started once streaming is seen (`:206`), on every ping (`:568`) and every new RTT
  connection (`:558`). They overlap when the server monitor reconnects while the RTT thread pings. Each reconnection
  follows a failed check, whose `reset()` (`:264`) empties the deque, so the overlap must come when the RTT thread has
  added 9 or more samples since that reset (a short `heartbeatFrequencyMS` and a slow handshake). By reading, not run:
  at 10 samples the same overshoot follows when one thread's `size()` falls between the other's `removeFirst()` and
  its append.
- Contract: `@ThreadSafe` on `RecentSamples` (line 46) with the annotation's Javadoc quoted under Scope; SDAM
  monitoring spec `server-monitoring.md:444`: "Clients MUST track the minimum RTT out of the (at most) last 10
  samples." The minimum is copied into the server description and shortens CSOT timeouts (`OperationContext.java:235`, `TimeoutContext.timeoutIncludingRoundTrip`, `TimeoutContext.java:170-172`).
- Hardware: interleaving bug; `sc`, `jmm` and (after the loop-threshold fix) `classic` fail.
- Upstream: not found in JIRA (searches for RoundTripTimeSampler, RecentSamples, "minimum RTT");
  `RoundTripTimeSampler.java` on `main` is identical to 5.17.0 (fetched 2026-12-08).
- Confidence: high that the interleaving exists and that the effect is permanent; low on frequency in the driver
  (two adds must overlap within a few instructions while the deque holds 9 or 10 samples, which the monitor's
  reconnection pattern makes rare).

### F4. `addSample` racing `reset` throws `NoSuchElementException` — BUG-SC (low impact)
- Test: `tests/FindingRttSamplesResetTest.kt`; logs: `out/logs/com.mongodb.internal.connection.FindingRttSamplesResetTest.{classic,sc,jmm}.log`.
- Scenario and results (`fill(5)` adds five samples of 20):

  | Thread 1 | Thread 2 |
  |---|---|
  | fill(5): void | |
  | fill(5): void | |
  | addSample(7): NoSuchElementException | reset(): void |
  | getMin(): 0 | |

- Explanation: `add` reads `size() == 10` (line 57) and calls `samples.removeFirst()` (line 58); `reset()` →
  `RecentSamples.reset` → `samples.clear()` (lines 28–31, 63–65) empties the deque in between, and
  `ConcurrentLinkedDeque.removeFirst` throws on an empty deque (stack trace in the classic log:
  `screenNullResult(ConcurrentLinkedDeque.java:764)` ← `removeFirst(:959)` ← `RecentSamples.add(RoundTripTimeSampler.java:58)`).
  In the driver the reset runs on the `ServerMonitor` thread after a failed check (`DefaultServerMonitor.java:264`)
  while the `RoundTripTimeMonitor` thread adds (`:558`, `:568`); the exception reaches the RTT thread's
  `catch (Exception t)` (`:534-538`), which closes the RTT connection, and the sample is lost. Same root cause as F3
  (check-then-act on `size()`), different trigger and effect.
- Contract: `@ThreadSafe` on `RecentSamples` (line 46).
- Hardware: interleaving bug; `classic` fails, `sc`/`jmm` timed out (see "Tool gaps").
- Upstream: not found (as F3).
- Confidence: high that the interleaving exists; low on impact (one RTT connection reopened).

## Tool gaps and limitations met
- **Classic loop threshold (defect L24 b)**: `ConcurrentLinkedDeque.size()` walks every node, about 11 loop
  iterations at 9 samples. In the initial part of `FindingRttSamplesOvershootTest` that reached the default
  `loopIterationsBeforeThreadSwitch = 10`, and `classic` reported PASS
  (`out/logs/before-loop-threshold/…FindingRttSamplesOvershootTest.classic.log`) while `sc`/`jmm` failed. With the
  threshold at 40 (below `loopBound` 50), `classic` fails. The same option is set in `FindingRttSamplesResetTest`
  before its first run.
- **Timeouts of the experimental checker (defect L26)**: `sc` and `jmm` ran out of the 120 s on the random scenarios
  of `ConcurrentPoolTest`, on both `CursorResourceManager` tests (even one operation against one `close()`, three lock
  acquisitions in all) and on `FindingRttSamplesResetTest` (a 10-iteration `clear()` loop against `add`); `classic`
  passed or failed those in 12–45 s. Why the smallest `CursorResourceManager` scenario does not finish while the three
  `ConcurrentPoolHandOffTest` scenarios pass in 62 s was not determined (the TIMEOUT logs carry no thread dump).
- Avoided, not met: under the checkers `System.nanoTime()` does not advance, so `ConcurrentPool.get(0, ms)` on
  exhausted permits would call `Condition.awaitNanos(0)` forever (`ConcurrentPool.java:362-370`). The tests size the
  pool so that `get` always finds a permit, and use `getImmediate` where none may be left.

## Notes
- All tests are in the library's packages (`com.mongodb.internal.connection`, `com.mongodb.internal.operation`) to
  reach package-private classes; the jar is not sealed.
- No candidate is a relaxed-memory candidate, so no herd7 litmus test and no jcstress run were made.
- The first compile failed (a public Kotlin subclass exposed the package-private `CursorResourceManager`); the
  subclass was made file-private.
- Budget: 15 `hunt-*` calls (1 fetch, 4 compiles, 10 runs).
- Plain-language explanations and state stories of all four candidates: `explanations/F1.md`–`F4.md`,
  `stories/F1.json`–`F4.json` (each passes `publish/build_findings_report.py --check-story`).
- Spec texts were read from mongodb/specifications at 135c9d8292d1 (master on 2026-12-02); JIRA was searched with
  GET requests to `jira.mongodb.org/rest/api/2/search`.
