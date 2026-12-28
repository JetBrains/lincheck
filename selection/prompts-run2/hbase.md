# Brief: apache/hbase (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/hbase/`. Work only inside that directory.

## Your repository
- GitHub: apache/hbase (5571 stars on 2026-12-08)
- Directory: `./repos/hbase/`
- Artifacts: org.apache.hbase:hbase-common:2.6.7
- First command: `cd . && bin/hunt-fetch repos/hbase org.apache.hbase:hbase-common:2.6.7`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.apache.hadoop.hbase.types.CopyOnWriteArrayMap (a copy-on-write sorted map: put/get/remove/putIfAbsent/firstKey/ceilingKey), org.apache.hadoop.hbase.util: ObjectPool / WeakObjectPool / SoftObjectPool (getLock-style pools: GC-dependent parts must be avoided), KeyLocker, AtomicUtils (updateMax/updateMin), Counter (deprecated striped counter), RollingStatCalculator. hbase-server (IdLock, LruBlockCache, ChunkCreator) is a heavy closure: only if hbase-common is exhausted.
