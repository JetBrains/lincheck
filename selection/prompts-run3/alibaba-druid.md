# Brief: alibaba/druid (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/alibaba-druid/`. Work only inside that directory.

## Your repository
- GitHub: alibaba/druid — rank 64 of the run, 28126 stars on 2026-12-12, primary language Java
- Description: 阿里云计算平台DataWorks(https://help.aliyun.com/document_detail/137663.html) 团队出品，为监控而生的数据库连接池
- Default branch `master`, pinned commit `fa8dc9912637a2f729eef9f55356621fec18d40e`
- Directory: `./repos/alibaba-druid/`
- Where the code is: com.alibaba:druid — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

com.alibaba.druid.pool.DruidDataSource (pool: lock + notEmpty/empty conditions, getConnection/recycle/shrink; build it with com.alibaba.druid.mock.MockDriver and without its background threads if possible), com.alibaba.druid.stat.JdbcSqlStat (field-updater counters), com.alibaba.druid.util.Histogram, wall/SQL caches (LRU). apache/druid (a different project) was tested in run 1.
