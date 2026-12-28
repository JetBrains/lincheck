# Brief: cache2k/cache2k (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/cache2k/`. Work only inside that directory.

## Your repository
- GitHub: cache2k/cache2k (746 stars on 2026-12-08)
- Directory: `./repos/cache2k/`
- Artifacts: org.cache2k:cache2k-core:2.6.1.Final
- First command: `cd . && bin/hunt-fetch repos/cache2k org.cache2k:cache2k-core:2.6.1.Final`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.cache2k.core: HeapCache via Cache2kBuilder (entryCapacity small, a fixed time reference, executor(Runnable::run)): put/peek/remove/containsAndRemove/putIfAbsent/computeIfAbsent/invoke; Hash2 (own hash table: lock-free reads of a plain entry array, segment locks for writes), Entry (processing state machine), eviction.ClockProPlusEviction / SegmentedEviction.
