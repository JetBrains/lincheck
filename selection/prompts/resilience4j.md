# Brief: resilience4j/resilience4j

You are one agent of a bug hunt that tests the concurrent data structures of 40 open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md` completely before doing anything else. It defines the rules, the tools,
   how to write tests, how to triage failures, and the exact format of the deliverable.
2. Look at the reference example `./repos/jctools/` (RESULT.md, tests/, jcstress/).
3. Do the work for your repository and write `./repos/resilience4j/RESULT.md`.

## Your repository
- GitHub: resilience4j/resilience4j (10809 stars on 2026-11-18)
- Directory: `./repos/resilience4j/`
- Artifacts: io.github.resilience4j:resilience4j-core:2.4.0 io.github.resilience4j:resilience4j-circularbuffer:2.4.0 io.github.resilience4j:resilience4j-ratelimiter:2.4.0 io.github.resilience4j:resilience4j-circuitbreaker:2.4.0 io.github.resilience4j:resilience4j-bulkhead:2.4.0
- First command: `cd . && bin/hunt-fetch repos/resilience4j io.github.resilience4j:resilience4j-core:2.4.0 io.github.resilience4j:resilience4j-circularbuffer:2.4.0 io.github.resilience4j:resilience4j-ratelimiter:2.4.0 io.github.resilience4j:resilience4j-circuitbreaker:2.4.0 io.github.resilience4j:resilience4j-bulkhead:2.4.0`
- JDK 17 (the default).

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources, drop what does not exist, and choose better targets if you find them (GUIDE §3a).

io.github.resilience4j.circularbuffer.ConcurrentEvictingQueue (offer/poll/peek/size/clear/toArray; StampedLock with optimistic reads over plain fields) and ConcurrentCircularFifoBuffer; io.github.resilience4j.core.metrics: LockFreeFixedSizeSlidingWindowMetrics, LockFreeSlidingTimeWindowMetrics (with a fixed java.time.Clock), FixedSizeSlidingWindowMetrics, SlidingTimeWindowMetrics (record/getSnapshot: totals must add up); io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter (acquirePermission with zero timeout; uses System.nanoTime — subclass/override currentNanoTime if possible), SemaphoreBasedRateLimiter-free; io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine (tryAcquirePermission/onSuccess/onError/transition…; with a fixed Clock), io.github.resilience4j.bulkhead.internal.SemaphoreBulkhead (tryAcquirePermission/releasePermission), io.github.resilience4j.core.registry.InMemoryRegistryStore.

## Reminders
- The machine is busy: two cores are shared by about ten agents, so every `hunt-*` call queues, often for
  5–15 minutes. That is normal; do not retry, do not work around it. Batch your work: write all test classes
  first, compile once, then use `hunt-run-class` (it runs `jmm` first and stops when that passes).
- Budget for this repository: 4–6 test classes, chosen where relaxed memory can matter (GUIDE §3a);
  prefer one custom scenario per suspicion over long random runs.
- Never start a JVM except through the `hunt-*` scripts; never run anything in the background; never use
  `pkill`/`kill`.
- Only `./bin/hunt-*` scripts may start JVMs; work only inside your directory; GitHub is read-only.
- A finding counts only after GUIDE §6: minimized test, explanation from the library's source lines,
  quoted contract, model check (tool gap?), jcstress for store-buffering patterns, upstream check.
- Report exactly what ran. TIMEOUT, "not run" and NO-FINDING are fine results; invented passes and
  unverified "bugs" are not.
- Your final message: the results table from RESULT.md, one paragraph per finding, one line per tool gap.
