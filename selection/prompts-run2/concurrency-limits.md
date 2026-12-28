# Brief: Netflix/concurrency-limits (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/concurrency-limits/`. Work only inside that directory.

## Your repository
- GitHub: Netflix/concurrency-limits (3629 stars on 2026-12-08)
- Directory: `./repos/concurrency-limits/`
- Artifacts: com.netflix.concurrency-limits:concurrency-limits-core:0.5.4
- First command: `cd . && bin/hunt-fetch repos/concurrency-limits com.netflix.concurrency-limits:concurrency-limits-core:0.5.4`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.netflix.concurrency.limits.limiter: SimpleLimiter (acquire -> Listener.onSuccess/onIgnore/onDropped; never more than limit in flight), AbstractPartitionedLimiter (partitions with their own busy counts + a shared in-flight count), AbstractLimiter (bypass resolver, limit updates), LifoBlockingLimiter / BlockingLimiter (blocking: careful); limit: WindowedLimit (sample windows swapped by CAS), AIMDLimit, VegasLimit, Gradient2Limit, SettableLimit. Builders accept a clock (nanoTime supplier): inject a constant or manual one.
