# Brief: micronaut-projects/micronaut-core (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/micronaut/`. Work only inside that directory.

## Your repository
- GitHub: micronaut-projects/micronaut-core (6436 stars on 2026-12-08)
- Directory: `./repos/micronaut/`
- Artifacts: io.micronaut:micronaut-core:5.3.0
- First command: `cd . && bin/hunt-fetch repos/micronaut io.micronaut:micronaut-core:5.3.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.micronaut.core.util.clhm.ConcurrentLinkedHashMap (a copy of ConcurrentLinkedHashMap 1.4: read/write buffers drained under a tryLock), io.micronaut.core.util.CopyOnWriteMap (own copy-on-write map with bounded size and random eviction: put/get/remove/computeIfAbsent), io.micronaut.core.util.SupplierUtil.memoized / memoizedNonEmpty (lazy initialisation), io.micronaut.core.async publishers (skip). Micronaut 5 may need JDK 21; fall back to the newest 4.x if 5.x does not load.
