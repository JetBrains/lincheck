# Brief: JetBrains/xodus (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/xodus/`. Work only inside that directory.

## Your repository
- GitHub: JetBrains/xodus (1260 stars on 2026-12-08)
- Directory: `./repos/xodus/`
- Artifacts: org.jetbrains.xodus:xodus-utils:2.0.1
- First command: `cd . && bin/hunt-fetch repos/xodus org.jetbrains.xodus:xodus-utils:2.0.1`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

jetbrains.exodus.core.dataStructures: ConcurrentObjectCache, ConcurrentLongObjectCache, ConcurrentIntObjectCache (lock-free hash caches over plain arrays of entries), persistent.PersistentHashMap / PersistentLong23TreeMap / Persistent23TreeMap (beginWrite/endWrite: a CAS of the root publishes a mutable copy), persistent.PersistentLinkedHashMap. Xodus is partly Kotlin: compile with HUNT_KOTLINC_ARGS=-Xskip-metadata-version-check if needed.
