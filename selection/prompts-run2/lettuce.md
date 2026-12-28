# Brief: redis/lettuce (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/lettuce/`. Work only inside that directory.

## Your repository
- GitHub: redis/lettuce (5792 stars on 2026-12-08)
- Directory: `./repos/lettuce/`
- Artifacts: io.lettuce:lettuce-core:7.9.0.RELEASE
- First command: `cd . && bin/hunt-fetch repos/lettuce io.lettuce:lettuce-core:7.9.0.RELEASE`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.lettuce.core.support.BoundedAsyncPool (objectCount/idleCount via CAS + queues: acquire/release with maxTotal, maxIdle, minIdle; never more than maxTotal objects), io.lettuce.core.protocol.SharedLock (shared/exclusive lock built on an AtomicLong + ReentrantLock), io.lettuce.core.internal.AsyncCloseable, io.lettuce.core.RedisPublisher (reactive state machine: heavy, maybe skip).
