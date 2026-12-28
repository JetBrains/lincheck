# Brief: NationalSecurityAgency/ghidra (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/ghidra/`. Work only inside that directory.

## Your repository
- GitHub: NationalSecurityAgency/ghidra — rank 1 of the run, 102815 stars on 2026-12-12, primary language Java
- Description: Ghidra is a software reverse engineering (SRE) framework
- Default branch `master`, pinned commit `89a3e1f6f0cf3749f0e894f9dd4cce771955dde7`
- Directory: `./repos/ghidra/`
- Where the code is: not published as a library: upstream sources at the pinned commit (`GUIDE-RUN3.md` §3)
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

Not on Maven Central. Framework/Generic (package generic.concurrent: ConcurrentQ, GThreadPool, QResult, ConcurrentListenerSet?; ghidra.util.datastruct: WeakValueHashMap, LRUMap, CopyOnWrite*; generic.cache), Framework/Utility, Framework/DB (ghidra.framework.data locks, ghidra.util.Lock), SoftwareModeling caches. Framework/Generic needs only a few published jars (guava, commons-lang3, log4j-api).
