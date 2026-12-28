# Brief: twitter/util (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/twitter-util/`. Work only inside that directory.

## Your repository
- GitHub: twitter/util (2717 stars on 2026-12-08)
- Directory: `./repos/twitter-util/`
- Artifacts: com.twitter:util-core_2.13:24.2.0
- First command: `cd . && bin/hunt-fetch repos/twitter-util com.twitter:util-core_2.13:24.2.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.twitter.concurrent: AsyncQueue (offer/poll/fail; state in an AtomicReference), AsyncSemaphore (acquire/release: waiters queue + permits), AsyncMutex; com.twitter.util.Promise (setValue/updateIfEmpty/respond/poll/isDefined; interrupt handlers; become/link), com.twitter.util.Var (update/sample/observe), com.twitter.util.Memoize. Scala classes callable from Kotlin; Futures are built on Promise, keep to the non-blocking API.
