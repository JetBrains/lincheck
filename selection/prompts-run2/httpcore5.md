# Brief: apache/httpcomponents-core (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/httpcore5/`. Work only inside that directory.

## Your repository
- GitHub: apache/httpcomponents-core (367 stars on 2026-12-08)
- Directory: `./repos/httpcore5/`
- Artifacts: org.apache.httpcomponents.core5:httpcore5:5.5
- First command: `cd . && bin/hunt-fetch repos/httpcore5 org.apache.httpcomponents.core5:httpcore5:5.5`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.apache.hc.core5.pool: StrictConnPool (lease/release with max per route and total, lock-based), LaxConnPool (per-route pools on ConcurrentLinkedDeque + atomic counters: lease/release/closeIdle), PoolEntry; use a trivial ModalCloseable connection and leases that complete immediately. org.apache.hc.core5.concurrent: BasicFuture (completed/failed/cancel vs get), ComplexFuture, ComplexCancellable, CallbackContribution.
