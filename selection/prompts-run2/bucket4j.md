# Brief: bucket4j/bucket4j (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/bucket4j/`. Work only inside that directory.

## Your repository
- GitHub: bucket4j/bucket4j (2827 stars on 2026-12-08)
- Directory: `./repos/bucket4j/`
- Artifacts: com.bucket4j:bucket4j_jdk17-core:8.23.0
- First command: `cd . && bin/hunt-fetch repos/bucket4j com.bucket4j:bucket4j_jdk17-core:8.23.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

Not in the first run's pool. io.github.bucket4j.local: LockFreeBucket (CAS on an AtomicReference to an immutable-by-discipline BucketState: tryConsume/addTokens/forceAddTokens/reset/replaceConfiguration/getAvailableTokens/estimateAbilityToConsume), SynchronizedBucket, LocalBucketBuilder with a custom TimeMeter (manual time) and ConcurrencyStrategy (LOCK_FREE, SYNCHRONIZED, REENTRANT_LOCK_PROTECTED); BucketState64BitsInteger / BucketStateIEEE754. Check that a state published by CAS is never mutated afterwards and that tokens are never over-consumed.
