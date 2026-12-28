# Brief: mongodb/mongo-java-driver (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/mongodb/`. Work only inside that directory.

## Your repository
- GitHub: mongodb/mongo-java-driver (2664 stars on 2026-12-08)
- Directory: `./repos/mongodb/`
- Artifacts: org.mongodb:mongodb-driver-core:5.17.0
- First command: `cd . && bin/hunt-fetch repos/mongodb org.mongodb:mongodb-driver-core:5.17.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.mongodb.internal.connection.ConcurrentLinkedDeque (the driver's own fork of the JSR166 deque with a removal-reporting iterator), com.mongodb.internal.connection.ConcurrentPool (permits + available items: get with a zero timeout / release / close / prune; StateAndPermits with a lock and condition), com.mongodb.internal.connection.ExponentiallyWeightedMovingAverage / RoundTripTimeSampler, com.mongodb.internal.Locks.
