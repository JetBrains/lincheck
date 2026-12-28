# Brief: ben-manes/concurrentlinkedhashmap (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/clhm/`. Work only inside that directory.

## Your repository
- GitHub: ben-manes/concurrentlinkedhashmap (478 stars on 2026-12-08)
- Directory: `./repos/clhm/`
- Artifacts: com.googlecode.concurrentlinkedhashmap:concurrentlinkedhashmap-lru:1.4.2
- First command: `cd . && bin/hunt-fetch repos/clhm com.googlecode.concurrentlinkedhashmap:concurrentlinkedhashmap-lru:1.4.2`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap built with Builder().maximumWeightedCapacity(n): put/get/remove/putIfAbsent/replace/size; reads and writes are recorded in buffers drained under a tryLock (eviction is amortised: weightedSize vs capacity is promised only after the drain); WeightedValue state (alive / retired / dead). The ancestor of Caffeine (first run: F05) and of the copies in micronaut-core, groovy and jackson-databind.
