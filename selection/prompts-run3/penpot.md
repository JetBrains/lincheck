# Brief: penpot/penpot (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/penpot/`. Work only inside that directory.

## Your repository
- GitHub: penpot/penpot — rank 9 of the run, 63417 stars on 2026-12-12, primary language Clojure
- Description: Penpot: The open-source design platform for Product teams that need scalable collaboration.
- Default branch `develop`, pinned commit `31c139b49f349699cb838968c8504f0f6813a360`
- Directory: `./repos/penpot/`
- Where the code is: not published as a library: upstream sources at the pinned commit (`GUIDE-RUN3.md` §3)
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

Clojure backend (backend/src/app: worker, msgbus, redis, util, rpc) and common/ (.cljc). Own concurrency in Clojure is usually atoms/agents/core.async; test only if a namespace loads with published dependencies.
