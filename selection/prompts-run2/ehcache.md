# Brief: ehcache/ehcache3 (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/ehcache/`. Work only inside that directory.

## Your repository
- GitHub: ehcache/ehcache3 (2087 stars on 2026-12-08)
- Directory: `./repos/ehcache/`
- Artifacts: org.ehcache:ehcache:3.12.0
- First command: `cd . && bin/hunt-fetch repos/ehcache org.ehcache:ehcache:3.12.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.ehcache.impl.internal.concurrent.ConcurrentHashMap (fork of the JSR166 v8 map with extra methods: getEvictionCandidate, removeAllWithHash, ...); a heap-only cache built with CacheManagerBuilder / CacheConfigurationBuilder (ResourcePoolsBuilder.heap(n)) and a fixed TimeSource: put/get/remove/putIfAbsent/replace on one key range; OnHeapStore eviction is documented as best-effort; org.ehcache.core.StatusTransitioner (init/close state machine).
