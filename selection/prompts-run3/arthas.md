# Brief: alibaba/arthas (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/arthas/`. Work only inside that directory.

## Your repository
- GitHub: alibaba/arthas — rank 31 of the run, 37650 stars on 2026-12-12, primary language Java
- Description: Alibaba Java Diagnostic Tool Arthas/Alibaba Java诊断利器Arthas
- Default branch `master`, pinned commit `f320dddd3a7041135834aa6cc208a60bf6d4b8dc`
- Directory: `./repos/arthas/`
- Where the code is: com.taobao.arthas:arthas-core, arthas-common — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

com.taobao.arthas.core.distribution.impl.SharingResultDistributorImpl / PackingResultDistributorImpl (result queues with consumers), com.taobao.arthas.core.advisor.AdviceListenerManager, com.taobao.arthas.core.shell.session, com.taobao.arthas.core.shell.term.impl.http.session.LocalSessionManager, com.taobao.arthas.core.util.LogUtil.
