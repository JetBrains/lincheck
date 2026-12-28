# Brief: chinabugotech/hutool (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/hutool/`. Work only inside that directory.

## Your repository
- GitHub: chinabugotech/hutool — rank 55 of the run, 30210 stars on 2026-12-12, primary language Java
- Description: 🍬A set of tools that keep Java sweet.
- Default branch `v5-master`, pinned commit `87ec11862baae72914df703e25939eb44a8a843c`
- Directory: `./repos/hutool/`
- Where the code is: cn.hutool:hutool-all (5.8.x) — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

cn.hutool.cache.impl: LRUCache, LFUCache, FIFOCache, TimedCache (ReentrantCache vs StampedCache: optimistic reads; get(key, supplier) with per-key locks), cn.hutool.core.lang.SimpleCache (read/write lock + key locks), cn.hutool.core.lang.loader.LazyLoader / AtomicLoader (lazy init), cn.hutool.core.lang.Snowflake, cn.hutool.core.map.WeakConcurrentMap / SafeConcurrentHashMap, cn.hutool.core.thread.lock.SegmentLock.
