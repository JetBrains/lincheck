# Brief: kestra-io/kestra (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/kestra/`. Work only inside that directory.

## Your repository
- GitHub: kestra-io/kestra — rank 52 of the run, 30493 stars on 2026-12-12, primary language Java
- Description: Orchestrate everything, everywhere. The open-source control plane for workflows across data, infrastructure, business processes and AI agent
- Default branch `develop`, pinned commit `a7e1237dce6388208ba10146fd3d91dfa4c29a68`
- Directory: `./repos/kestra/`
- Where the code is: io.kestra:core — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

Runner and queue implementations (in-memory/local queues if any), io.kestra.core.utils caches, executor state maps. Check which modules are published.
