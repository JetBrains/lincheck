# Brief: conductor-oss/conductor (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/conductor/`. Work only inside that directory.

## Your repository
- GitHub: conductor-oss/conductor — rank 45 of the run, 32580 stars on 2026-12-12, primary language Java
- Description: Durable workflow and agent orchestration. Open-source durable execution for workflows, microservices, and AI agents. Created at Netflix.
- Default branch `main`, pinned commit `1b1cce2c6ddf6ffbc19de732c3c29870762a3818`
- Directory: `./repos/conductor/`
- Where the code is: org.conductoross:conductor-core (or com.netflix.conductor:conductor-core) — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

com.netflix.conductor.core.sync.local.LocalOnlyLock (semaphore per lock id in a cache, lease expiry), com.netflix.conductor.core.utils.SemaphoreUtil, in-memory queue / DAO implementations if any.
