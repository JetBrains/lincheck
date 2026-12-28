# Verification — Netflix/concurrency-limits (concurrency-limits-core 0.5.4)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `LifoBlockingLimiter` lost wake-up (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `tryAcquire`/`unblock`/`SimpleLimiter.Listener` read line by line; classic re-run (FAIL, hung, same interleaving); new real-thread test without Lincheck (FAIL: rejected after 501 ms of a 500 ms timeout with the token free; the next release repairs it); upstream issue list (not found); `main` identical |
| F2 `AbstractPartitionedLimiter` over the global limit (BUG-SC) | **REAL-BUG** (BUG-SC, high), upstream known (#234) | Source of `acquire`/`Partition`; classic re-run (FAIL, same interleaving); #234 and #233 read by GET (both open, no replies); upstream test tolerance read; `main` identical |
| F3 percentile window loses a sample (BY-DESIGN) | **BY-DESIGN** | Source of `addSample`/`onSample`; classic log; maintainer's review comment in PR #119 read by GET and quoted |
| F4 sc/jmm failure of the percentile test (LINCHECK-FALSE-POSITIVE) | **LINCHECK-FALSE-POSITIVE** (tool) | sc and jmm logs at the cited lines; `LINCHECK-OPEN-DEFECTS.md` L21 and `GUIDE.md` §5 |

## F1. `LifoBlockingLimiter` loses the release that happens while a request enters the backlog

**Source** (`sources/com/netflix/concurrency/limits/limiter/LifoBlockingLimiter.java`, identical on `main`):
`tryAcquire` calls `delegate.acquire(context)` (line 182) and returns if it got a token (183–185).
Otherwise it checks `backlogCounter.get() >= backlogSize` (188), increments it (194), creates a `ListenerHolder` (195),
adds it with `backlog.addFirst(event)` inside `synchronized (lock)` (198–200) and waits on the holder's
`CountDownLatch` with `event.await(backlogTimeoutMillis.apply(context), MILLISECONDS)` (202, 129–131).
On timeout it removes the holder (205–207) and returns `event.listener` (210), which is `Optional.empty()` (121)
unless `set` ran.
The release side: `LifoBlockingLimiter$1.onSuccess` calls `delegate.onSuccess()` (247), i.e. `SimpleLimiter.Listener`
(`SimpleLimiter.java:100-102`: inner listener, then `semaphore.release()`), and then `unblock()` (248).
`unblock()` takes the lock (226) and, only if the backlog is not empty (227), asks the delegate for a token for the
first holder and hands it over with `event.set` (228–232).
So the waiter checks the limit (182) *before* the release returns the permit, and the release looks at the backlog
(227) *before* the holder is in it (199): a classic lost wake-up. Nothing re-checks the delegate after `addFirst`.
`BlockingLimiter` avoids it by trying and waiting inside one `synchronized (lock)` (`BlockingLimiter.java:80-100`) and
notifying under the same lock (103–107).

**Effect, from the source and the real-thread run.** The waiter is woken only by a *later* release whose `unblock()`
finds it (or by its timeout). The permit returned by the lost release stays in the semaphore. A new request that
arrives meanwhile takes it directly at line 182 (the waiter is bypassed), and that request's release then wakes the
waiter: the next release repairs the state. Without further traffic the waiter sleeps its whole backlog timeout
(default 1 s, `LifoBlockingLimiter.java:43-45`) and is rejected with `Optional.empty()` although capacity is free.
Not permanent: after the timeout the holder is removed and `backlogCounter` decremented (221).

**Contract.** `Limiter.java:53`: "Acquire a token from the limiter.  Returns an Optional.empty() if the limit has been
exceeded." Class Javadoc, `LifoBlockingLimiter.java:29-32`: "Limiter decorator that blocks the caller when the limit
has been reached.  This strategy ensures the resource is properly protected but favors availability over latency by not
fast failing requests when the limit has been reached.  To help keep success latencies low and minimize timeouts any
blocked requests are processed in last in/first out order." Builder, lines 71–73: "Set maximum timeout for threads
blocked on the limiter. Default is 1 second." The request is blocked although the limit is no longer reached, and
then rejected as if it were exceeded.

**Checker artefacts.** None: all accesses are `synchronized`, `AtomicInteger`, `Semaphore`, `CountDownLatch`, volatile;
no §B1/§B3 shape. Objects are built in the test constructor. The hang wording is a consequence of the one-hour timeout
and the frozen clock: classic reports "livelock due to non-terminating loops" (the AQS timed-park loop reaches loop
bound 50, L32 wording), sc/jmm report "deadlock" (timed park treated as untimed, L34 wording). In every interleaving
where the release comes after `addFirst`, the latch is counted down and the loop ends; the `BlockingLimiter` control
passes classic on the same scenario. The classic trace folds the three `onSuccess` frames and does not print
`semaphore.release()`; the sc graph shows it (`out/logs/FindingLifoLostWakeupTest.sc.log:1120`).

**Evidence.**
- Classic re-run: FAIL (hung) in 8.4 s, `out/verify-logs/FindingLifoLostWakeupTest.classic.log`: Thread 1
  `delegate.acquire("c")` rejected, `backlogCounter.get(): 0`, switch (lines 39–45); Thread 2 `releaseFirst` with
  `backlog.isEmpty(): true` at `LifoBlockingLimiter.java:227` (line 150); Thread 1 `backlog.addFirst` (167) and
  `event.await(3600000, MILLISECONDS)` (180). Same as the agent's log.
- Real threads, no Lincheck: `tests/VerifyLifoRealThreadsTest.kt` (written by the verifier) wraps the
  `SimpleLimiter` in a `Limiter` that delays the return of one rejection until the main thread has released the
  first token — the same schedule as a thread switch right after line 182. Log
  `out/verify-logs/VerifyLifoRealThreadsTest.realThreads.log:4-5`:
  `SCENARIO1 timeout=500ms waiter.got=false waiter.millis=501 delegate.inflight.afterRelease=0 freshAcquireAfterwards=true`
  and
  `SCENARIO2 timeout=5000ms waiterParkedInBacklog=true thirdRequest.got=true thirdRequest.millis=0 waiter.got=true waiter.millis=1`.
  So the request is rejected after its full timeout with a free token, and the next release (by a third request that
  took the free token at once) wakes it.

**Upstream.** Not found. GET of all 235 issues and PRs (`out/verify-upstream/issues-all.txt`): the only LIFO-limiter
race is #179 (merged 2022-10-27), "If a token was acquired around the same time that an operation timed out, then the
token would get lost" — a different race (the timeout path). v0.5.4 is the newest tag; the six relevant files are
identical on `main` (the default branch; RESULT.md says `master`).

**Severity: high** — a lost wake-up: a core operation returns "limit exceeded" after the full timeout while a token is
free and a permit idles; bounded by the timeout and repaired by the next release, so not critical.

**Explanation and story.** `explanations/F1.md`: lines and values checked against the sources and logs; added the
real-thread result to the brief and a closing paragraph. `stories/F1.json`: removed the `stale` mark from the
`unblock()` step (the read is not stale; the order is the problem). `--check-story`: 8 steps, 0 problems.

## F2. `AbstractPartitionedLimiter` admits more requests than the global limit

**Source** (`AbstractPartitionedLimiter.java`, identical on `main`): `acquire` resolves the partition (232), then
`if (getInflight() >= getLimit())` (240) uses `partition.tryAcquire()` (242; CAS loop while `busy < limit`, 148–158),
else `partition.acquire()` (246), which increments `busy` unconditionally (139–142). The in-flight count rises only in
`createListener()` (265 → `AbstractLimiter.java:161`). Check and increment are separate steps with no lock, so two
requests both read in-flight 0 and both take the "below the global limit" branch. With one partition of 100% the
partition limit is `max(1, ceil(1 × 1.0)) = 1` (132), so the second request exceeds the global limit *and* the
partition limit; run sequentially it would be rejected (line 150 fails, 262).

**Contract.** `AbstractPartitionedLimiter.java:234-237`: "This is a little unusual in that the partition is not a hard
limit. It is only a limit that it is applied if the global limit is exceeded. This allows for excess capacity in each
partition to allow for bursting over the limit, but only if there is spare global capacity." `Limiter.java:53`:
"Returns an Optional.empty() if the limit has been exceeded." README (Percentage, `README.md:40` on `main`): "Here we
guarantee specific types of requests get a certain percentage of the concurrency limit." Note: by design the over-limit
branch can admit a request of a partition below its own share although the global limit is reached; the reproducer
avoids that case (partition limit = global limit = 1), so the overshoot is not explained by the design.

**Evidence.** Classic re-run: FAIL in 10.1 s, `out/verify-logs/FindingPartitionedOverLimitTest.classic.log`: results
`acquire(): true | acquire(): true` (lines 15–21); Thread 2 `getInflight(): 0` at line 240 and switch (76–79); Thread 1
`getInflight(): 0`, `busy.incrementAndGet(): 1`, `inFlight.incrementAndGet(): 1` (107–127); Thread 2 continues,
`busy.incrementAndGet(): 2`, `inFlight.incrementAndGet(): 2` (129–145). No §B1/§B3 shape (atomics and a volatile only).

**Upstream: known (#234).** Issue #234 "Respect Global Limits When Acquiring a Partitioned Listener" (open, opened
2026-03-12, no comments): "A critical race condition in `AbstractPartitionedLimiter` allows multiple concurrent requests
to circumvent the global concurrency limit". Draft PR #233 "DRAFT: Fix Race Condition in AbstractPartitionedLimiter That
Allows Exceeding Global Limit" (open, not merged, opened 2026-03-11, no comments), same author. No maintainer reply.
Upstream's `testConcurrentPartitions` asserts `globalMaxInflight.get() <= LIMIT + THREAD_COUNT` under the message
"Global max inflight should not exceed total limit." (`AbstractPartitionedLimiterTest.java:317-318` on `main`): the test
tolerates the overshoot, but no documentation calls the limit approximate.

**Severity: high** — `acquire` admits a request when it must reject: the configured global limit (and the partition's
limit) is exceeded by up to the number of racing requests; no data is lost.

**Explanation and story.** `explanations/F2.md` and `stories/F2.json` checked line by line against the sources and the
log; no change needed. `--check-story`: 6 steps, 0 problems.

## F3. `ImmutablePercentileSampleWindow.addSample` loses a concurrent sample — BY-DESIGN

`WindowedLimit.onSample` adds samples with `sample.updateAndGet(current -> current.addSample(rtt, inflight, didDrop))`
(`WindowedLimit.java:139`); `addSample` writes `observedRtts.set(sampleCount, rtt)` (`ImmutablePercentileSampleWindow.java:60`)
into the `AtomicLongArray` that all copies of the window share (passed on at line 65) before the CAS. The classic log
(`out/logs/PercentileWindowLostSampleTest.classic.log:36-54`, detail at :175, :182, :190) shows Thread 2 overwriting
slot 8 (2 ms → 3 ms) and adding 3 ms again at slot 9 after its CAS lost; `flush()` returns 3000000 instead of 2000000.

The design is deliberate. In the review of PR #119 (which introduced the shared array; merged 2019-06-08, released in
0.3.1), the maintainer elandau wrote
(https://github.com/Netflix/concurrency-limits/pull/119#discussion_r278726401, 2019-04-25): "One way to address this is
to have a fixed size array that is passed from window to window along with the number of samples in the array.  The
array should be an AtomicLongArray to ensure updates are atomic.  Whenever addSample is called just set the next element
of the array and increment the element counter.  It's OK if there's a race in updating the next element as such races
can be considered noise." Confirmed: BY-DESIGN. (Each new window gets a fresh array,
`PercentileSampleWindowFactory.java:35-36`; the sharing is only between the immutable copies of one window.)

## F4. sc/jmm failure of `PercentileWindowLostSampleTest` — LINCHECK-FALSE-POSITIVE (tool)

In the sc execution the two samples run one after the other: `observedRtts[8].set(2000000)` (sc.log:322), Thread 1's
CAS succeeds (:337), `observedRtts[9].set(3000000)` (:356), the flush sample `observedRtts[10].set(1000000)` (:390).
`getTrackedRttNanos` copies the 11 values (`LongArray#2[8..10] = 2000000, 3000000, 1000000`, :496–506), calls
`Arrays.sort(LongArray#2)` (:509, source line 85) and reads `LongArray#2[9] ➜ 3000000` (:513, source line 89). Real code
reads the sorted copy, 2 ms; the checker returns the unsorted value because `java.util.Arrays` is not instrumented and
the sort's stores are not events. The jmm log has the same events at the same lines. Root cause as in
`LINCHECK-OPEN-DEFECTS.md` L21 ("`java.util.Arrays` is not instrumented", `TransformationProfile.kt:748`) and
`GUIDE.md` §5 ("`java.util.Arrays` methods other than `fill` that write into an existing array (`sort`, `setAll`…)").
L21 is filed as a false negative and names only `Arrays.copyOf`; this is its false-failure symptom (stores into an
array that already has tracked writes are dropped) and could be added there.

## Runs made by the verifier

All from `.`, JDK 17, `HUNT_LOG_DIR=repos/concurrency-limits/out/verify-logs` (4 `hunt-*` calls):

| Call | Result |
|---|---|
| `bin/hunt-compile repos/concurrency-limits repos/concurrency-limits/tests/VerifyLifoRealThreadsTest.kt` | compiled 1 file |
| `bin/hunt-run repos/concurrency-limits FindingLifoLostWakeupTest classic 120` | FAIL (hung), 8404 ms |
| `bin/hunt-run repos/concurrency-limits FindingPartitionedOverLimitTest classic 120` | FAIL (invalid results), 10126 ms |
| `bin/hunt-run repos/concurrency-limits VerifyLifoRealThreadsTest realThreads 120` | FAIL as intended (bug shown), 828 ms |

GitHub, GET only (`curl` to `api.github.com` and `raw.githubusercontent.com`; the `gh` wrapper refused to run outside a
checkout): repository metadata (default branch `main`), tags (newest `v0.5.4`), all issues/PRs
(`out/verify-upstream/issues-all.txt`), #234, #233, #179, #140, #119 with review comments, `main` copies of the six
sources (`out/verify-upstream/main-*.java`, identical to 0.5.4), the upstream `AbstractPartitionedLimiterTest.java`
and `README.md`.

Not re-checked by a run: F3 (classic log read; the maintainer statement decides it) and F4 (sc/jmm logs read).
Seen in the agent's notes, not a candidate and not tested: `tryAcquire`'s backlog-size check (188) and increment (194)
are the same check-then-act shape as F2, so racing requests can exceed `backlogSize`.
