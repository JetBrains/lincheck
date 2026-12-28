# alibaba/druid — com.alibaba:druid:1.2.28

## Scope
JDK 17. The newest release on Maven Central (1.2.28, `maven-metadata.xml` of 2026-03-10), fetched with
`bin/hunt-fetch repos/alibaba-druid com.alibaba:druid:1.2.28` (`fetch-commands.txt`); every dependency of the POM is
`provided` or `test`, so the jar is alone in `lib/`. The four files the findings live in (`DruidDataSource`,
`DruidPooledConnection`, `ConcurrentLruCache`, `WebAppStat`) were fetched at the pinned commit
`fa8dc9912637a2f729eef9f55356621fec18d40e` of `master` (GET on raw.githubusercontent.com, not committed) and diffed
against the 1.2.28 sources: `ConcurrentLruCache`, `WebAppStat`, `DruidPooledConnection` and `LRUCache` are identical,
`DruidDataSource` differs only in an Oracle driver-version check and the `maxWaitThreadCount` comparison
(`getConnectionInternal`). All four findings are present on the default branch.

Survey: the grep of `GUIDE-RUN3.md` §2 over `sources/com/alibaba/druid` (1802 files; most of the hits in `sql/` are
the word `Condition` in the SQL parsers and AST). Top files with real concurrency: `DruidAbstractDataSource` (148
hits, field updaters for statistics, the pool lock and its two conditions), `JdbcSqlStat` (104), `WebAppStat` (73),
`WebURIStat` (63), `DruidDataSource` (45), `WebSessionStat` (43), `SpringMethodStat` (38), `ConcurrentLruCache` (25),
`JdbcConnectionStat` (18), `DruidConnectionHolder` (17). Relaxed accesses (`lazySet`) occur only in
`ConcurrentLruCache` and in the one-slot filter-chain cache of `DruidAbstractDataSource` (`createChain` /
`recycleFilterChain`, lines 303-314); there is no `Unsafe`, `VarHandle` or `setRelease`. The pool's own state is
under one `ReentrantLock`; the handles use volatile flags and a CAS.

Chosen, most valuable first:

- `com.alibaba.druid.pool.DruidDataSource` with `DruidPooledConnection` — the pool (the brief's first hint). Built in
  the test constructor with `init()`, a private `MockDriver` and a no-op create/destroy scheduler, so no background
  thread runs (`tests/DruidSupport.kt`). Tested: the borrow/return protocol, including two threads closing one handle
  (`DruidPoolBorrowCloseTest`), and two shrinks at once (`FindingShrinkSharedArrayTest`, F1).
- `com.alibaba.druid.util.ConcurrentLruCache` — a copy of Spring's `ConcurrentLruCache` (class Javadoc, lines 15-20):
  read buffers on `AtomicReferenceArray.lazySet`, a write-task queue drained under `tryLock`. Behind the SQL firewall's
  white/black lists (`WallProvider`, lines 67-69). Compared with Spring's history (GET on the GitHub API): two of
  Spring's 2026 fixes are missing in druid's copy; each was tested with one custom scenario (F2, F3).
- `com.alibaba.druid.support.http.stat.WebAppStat` — the web-monitoring statistics: a `LinkedHashMap` of sessions under a
  `ReentrantReadWriteLock` whose `reset()` changes the map under the read lock (F4).

Left out (details in the inventory): the statistics classes (`JdbcSqlStat`, `WebURIStat`, `WebSessionStat`,
`SpringMethodStat`, `Jdbc*Stat`, `Histogram`: atomic counters, approximate by nature, addendum B4), static
registries (`DruidDataSourceStatManager`, `DruidDriver`, `WebAppStatManager`, `JdbcStatManager`), the HA data source
(own validation/recovery threads, ZooKeeper or file node listeners), `removeAbandoned` (documented as not for
production) and the one-slot filter-chain cache (release/acquire pairing correct by inspection).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| com.alibaba.druid.pool.DruidDataSource | pool | `ReentrantLock` + `notEmpty`/`empty` conditions over a plain holder array and plain counters; shared scratch arrays `evictConnections`/`keepAliveConnections` used outside the lock by `shrink`; field-updater counters | tests/DruidPoolBorrowCloseTest.kt, tests/FindingShrinkSharedArrayTest.kt (F1) |
| com.alibaba.druid.pool.DruidPooledConnection | state machine | volatile `disable`/`closed`/`holder`, CAS on `closing`; non-owner close (`syncClose`) under the holder's `ReentrantLock` | tests/DruidPoolBorrowCloseTest.kt (F5, BY-DESIGN) |
| com.alibaba.druid.pool.DruidConnectionHolder | other | volatile `discard`/`active`/timestamps; `ReentrantLock` over the statement trace; check-then-act cache of one `FilterChainImpl` on a volatile field | no: used by one handle at a time (the close CAS orders the users); exercised through the pool tests |
| com.alibaba.druid.pool.DruidAbstractDataSource (`createChain`/`recycleFilterChain`) | pool | one-slot cache: `AtomicReferenceFieldUpdater.getAndSet` takes, `lazySet` returns after `reset()` | no: the getAndSet acquires what the lazySet released; used only with filters |
| com.alibaba.druid.pool.DruidDataSource.CreateConnectionThread / CreateConnectionTask / DestroyConnectionThread | scheduler | own threads, `empty` condition, `createTasks` array under the pool lock, `Thread.sleep` loops | no: own threads with sleeps and timed waits; replaced by a no-op scheduler in the tests |
| com.alibaba.druid.pool.DruidDataSource (`removeAbandoned`) | registry | `activeConnectionLock` over an `IdentityHashMap` of traced handles, volatile `running` flag | no: logged as "removeAbandoned is true, not use in production." (DruidDataSource.java:1178) |
| com.alibaba.druid.util.ConcurrentLruCache | cache | `ConcurrentHashMap` + `ConcurrentLinkedQueue` of write tasks + `AtomicReferenceArray` read buffers (`lazySet`), `tryLock`-guarded drain, `AtomicReference` drain status, `lazySet` size counter | tests/FindingLruCacheDoubleDecrementTest.kt (F2), tests/FindingLruCacheClearTest.kt (F3) |
| com.alibaba.druid.wall.WallProvider | cache | three `ConcurrentLruCache`s, `ConcurrentHashMap` table/function stats, atomic counters | no: SQL parsing on every check; its caches are tested directly (F3 is reachable through `clearCache`) |
| com.alibaba.druid.support.http.stat.WebAppStat | registry | `ReentrantReadWriteLock` over an `LRUCache` (`LinkedHashMap`) of sessions; `ConcurrentHashMap` of URIs; atomic counters | tests/FindingWebAppStatResetTest.kt (F4) |
| com.alibaba.druid.util.LRUCache | cache | plain `LinkedHashMap` with `removeEldestEntry` | no: not thread-safe; callers lock (WebAppStat) or confine it |
| com.alibaba.druid.pool.PreparedStatementPool | cache | `LinkedHashMap` LRU per physical connection | no: confined to the connection's current user |
| com.alibaba.druid.stat.JdbcDataSourceStat | registry | `ReentrantReadWriteLock` over a `LinkedHashMap` of SQL stats; every change under the write lock | no: lock used correctly by inspection; statistics |
| com.alibaba.druid.stat.JdbcSqlStat | counter | volatile fields + `Atomic*FieldUpdater`, CAS max loops | no: statistics (addendum B4); single atomic steps |
| com.alibaba.druid.util.Histogram | counter | `AtomicLongArray` | no: trivial |
| com.alibaba.druid.support.http.stat.WebURIStat, WebSessionStat; support.spring.stat.SpringMethodStat; stat.JdbcConnectionStat, JdbcStatementStat, JdbcResultSetStat; wall.WallSqlStat, WallTableStat | counter | `AtomicLong` / field updaters, CAS max loops | no: statistics |
| com.alibaba.druid.stat.DruidDataSourceStatManager | registry | static `synchronized`, static `ReentrantLock`, synchronized `IdentityHashMap` kept in `System.getProperties()` | no: static global state (addendum B3) |
| com.alibaba.druid.proxy.DruidDriver | registry, id generator | static `ConcurrentHashMap` of proxy data sources, static `AtomicInteger` seeds | no: static |
| com.alibaba.druid.support.http.stat.WebAppStatManager | registry | `synchronized` + `CopyOnWriteArraySet` kept in `System.getProperties()` | no: static global state |
| com.alibaba.druid.pool.ha.HighAvailableDataSource (+ PoolUpdater, RandomDataSourceSelector, RandomDataSourceValidateThread, RandomDataSourceRecoverThread) | registry | `synchronized` init, volatile `inited`, `ConcurrentHashMap` + `CopyOnWriteArraySet` blacklist, `ReentrantLock` in PoolUpdater, own threads | no: needs several data sources, its own threads and ZooKeeper or file node listeners |
| com.alibaba.druid.filter.stat.StatFilterContext | listeners | static singleton with a `CopyOnWriteArrayList` of listeners | no: delegates to a JDK collection |
| com.alibaba.druid.util.MySqlUtils | lazy init | static volatile reflection handles | no: static, needs a MySQL driver |

## Results
Custom scenarios: 2 threads, up to 3000 invocations; the pool test adds 6 random scenarios × 500 invocations
(2 threads × 2 operations, 1 before, 1 after). Every row is one `hunt-run-class` call with a checker timeout of 120 s
(jmm, then sc if jmm did not pass, then classic if sc did not pass), unless said otherwise.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingShrinkSharedArrayTest | com.alibaba.druid.pool.DruidDataSource | shrink ‖ close, shrink; post leaked (one connection borrowed, one idle) | FAIL (32 s) | FAIL (76 s) | FAIL (85 s) | BUG-SC (F1) |
| DruidPoolBorrowCloseTest, v2 | com.alibaba.druid.pool.DruidDataSource, DruidPooledConnection | borrow, close(slot 3..5), state; 2 custom + 6 random | TIMEOUT 120 s (scenarios 1-5 passed) | TIMEOUT 120 s (scenarios 1-7 passed) | TIMEOUT 120 s (scenarios 1-4 passed) | NO-FINDING (partial: both custom scenarios passed under all three) |
| DruidPoolBorrowCloseTest, v1 (`out/logs/v1/`, source `out/logs/v1/DruidPoolBorrowCloseTest.kt.txt`) | same | borrow returned the index of the physical connection | FAIL (29 s, scenario 1) | FAIL (53 s, scenario 1) | FAIL (61 s, scenario 1) | BY-DESIGN (F5); test changed in v2 |
| FindingLruCacheDoubleDecrementTest | com.alibaba.druid.util.ConcurrentLruCache | init put(2); remove(2) ‖ put(3); post put(4), get(3), size (capacity 1) | FAIL (20 s) | TIMEOUT 120 s | TIMEOUT 120 s | BUG-SC (F2) |
| FindingLruCacheClearTest (`hunt-run … classic` only) | com.alibaba.druid.util.ConcurrentLruCache | put(3) ‖ put(2), clear; post get(2) (capacity 4) | FAIL (19 s) | not run (same `tryLock` drain as the row above, whose sc and jmm timed out) | not run (same) | BUG-SC (F3) |
| FindingWebAppStatResetTest | com.alibaba.druid.support.http.stat.WebAppStat | reset ‖ reset; post hasSession (two sessions) | FAIL (27 s) | TIMEOUT 120 s | TIMEOUT 120 s | BUG-SC (F4) |

## Findings

### F1. Two concurrent `DruidDataSource.shrink()` calls leak an evicted physical connection and throw `NullPointerException` — BUG-SC
- Test: `tests/FindingShrinkSharedArrayTest.kt`; logs: `out/logs/FindingShrinkSharedArrayTest.{classic,sc,jmm}.log`.
- Scenario and results (classic; sc and jmm report the same outcome with the threads' roles swapped):

  | Thread 1 | Thread 2 |
  |---|---|
  | shrink(): NullPointerException | close(): void |
  | | shrink(): ok |
  | leaked(): 1 | |

  Pool: two physical connections, minIdle 0; one borrowed in the constructor (by another thread), one idle.
  Sequentially both shrinks return `ok` and `leaked()` (open physical connections minus idle and in-use ones) is 0.
- Explanation: `evictConnections` and `keepAliveConnections` are fields (`DruidDataSource.java:113-114`).
  `shrink(boolean, boolean)` fills `evictConnections` and removes the entries from the pool under the pool lock
  (lines 3143, 3155-3165), releases the lock (line 3172), and only then closes `evictConnections[0..evictCount)` and
  nulls the array (lines 3175-3184). The classic trace: thread 1 lists the idle connection h0 and unlocks; thread 2
  returns h1 to the pool (`recycle` → `putLast`, lines 2029, 2200), shrinks, lists h1 in slot 0 over h0, closes h1 and
  nulls the array; thread 1 reads slot 0 = `null` and calls `getConnection()` on it (line 3178). h0's physical
  connection is never closed. A plain interleaving; no reordering involved. `setMaxActive` on an initialized pool
  replaces the same arrays under the lock (lines 586-599), which a shrink outside the lock can meet in the same way
  (reasoning, not tested).
- Contract: no sentence documents `shrink` for concurrent use; the evident contract of a connection pool. `shrink()` is
  public and a JMX operation (`DruidDataSourceMBean.java:33`, forwarded by `DruidDataSourceC3P0Adapter.shrink()`), and
  the pool runs `shrink(true, keepAlive)` itself from the destroy task (line 2893), so the two run concurrently by
  design of the class. When the exception hits the destroy thread, the thread dies: `DestroyConnectionThread.run`
  catches only `InterruptedException` (lines 2858-2882), so idle eviction, keep-alive and abandoned checks stop.
- Hardware: not applicable (an interleaving, reproduced by the classic checker on real memory).
- Upstream: not found. Issue search for `shrink` / `evictConnections` finds #4692 and #3733 (single-threaded logic of
  shrink) and PR #6706 (closing the raw connection on eviction, #6664); none concerns two shrinks at once. The code is
  unchanged at the pinned commit.
- Confidence: high that it happens; medium for its frequency (it needs a manual `shrink()` — JMX, application code —
  during the destroy task's shrink, with idle connections returned in between).

### F2. `ConcurrentLruCache`: an eviction overlapping a `remove` counts the entry down twice, and the cache exceeds its capacity for good — BUG-SC
- Test: `tests/FindingLruCacheDoubleDecrementTest.kt`; log: `out/logs/FindingLruCacheDoubleDecrementTest.classic.log`
  (sc and jmm: TIMEOUT, logs next to it).
- Scenario and results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2): 20 | |
  | remove(2): true | put(3): 30 |
  | put(4): 40 | |
  | get(3): 30 | |
  | size(): 2 | |

  Capacity 1. Sequentially `put(4)` evicts key 3: `get(3)` = null and `size()` = 1 in every order.
- Explanation: `markAsRemoved` (`ConcurrentLruCache.java:147-156`) decrements `currentSize` (a `lazySet` of
  `get() - 1`, line 152) without checking whether the entry is already `REMOVED`. The classic trace: thread 2's add
  task counts up to 2 and starts to evict key 2 (lines 214-223); thread 1's `remove(2)` takes key 2 out of the map,
  marks it pending removal and queues a removal task, whose `tryLock` fails (lines 176-181, 109); thread 2's eviction
  counts down to 1 (line 228), and its drain loop then runs the removal task, which counts down again to 0
  (lines 245-246). The tasks run serially under `evictionLock`; the two decrements are a logic error, not a lost
  update. Afterwards `currentSize` is one below the number of entries, so the eviction threshold is never reached
  again for that entry.
- Contract: class Javadoc, `ConcurrentLruCache.java:16`: "Simple LRU (Least Recently Used) cache, bounded by a
  specified cache capacity." The breach is permanent and grows by one with every such race.
- Hardware: not applicable (interleaving).
- Upstream: the class is a copy of Spring's `org.springframework.util.ConcurrentLruCache` (Javadoc link, lines 17-19).
  Spring fixed exactly this in commit c1aa1b7405 ("Prevent double size decrement in ConcurrentLruCache",
  2026-09-14: "markAsRemoved() now returns without decrementing when the entry is already in the removed state").
  druid's copy (last changed 2023-12-14, commit 3dfb396a88) does not have the fix; no druid issue or PR mentions it.
- Impact in druid: none through druid's own code — `WallProvider` calls only `computeIfAbsent`, `get`, `keys`, `clear`
  and `forEach` (lines 258-359, 831-850), never `remove`. The class is public API in `com.alibaba.druid.util`.
- Confidence: high.

### F3. `ConcurrentLruCache.clear()` keeps an entry whose put returned before the clear started — BUG-SC
- Test: `tests/FindingLruCacheClearTest.kt`; log: `out/logs/FindingLruCacheClearTest.classic.log` (`hunt-run … classic`).
- Scenario and results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(3): 30 | put(2): 20 |
  | | clear(): void |
  | get(2): 20 | |

  Capacity 4 (no evictions). `put(2)` precedes `clear()` in thread 2, so `get(2)` is null in every sequential order.
- Explanation: a put that loses `tryLock` (`ConcurrentLruCache.java:109`) returns with its add task still queued; the
  entry is in the map but not in the eviction queue. `clear()` (lines 129-142) removes only the entries it polls from
  the eviction queue (lines 133-136) and runs the queued tasks afterwards (`writeOperations.drainAll()`, line 138),
  which links the finished put's entry back in. The classic trace: thread 1's drain is releasing the lock (line 116)
  when thread 2's put fails `tryLock` and returns 20; thread 2's `clear()` waits for the lock, removes key 3, then
  runs key 2's add task.
- Contract: no Javadoc on `clear()` in druid's copy; the evident meaning of "clear" for an entry whose insertion
  completed before the call. Spring treated the same outcome as a bug: commit bb7ea37f1b ("Drain pending writes before
  evicting in ConcurrentLruCache.clear()", closes spring-projects/spring-framework#37287): "an entry already fully added
  to the cache could still be present immediately after clear() returned, with no further concurrent activity
  required at that point". Spring now documents that only a put "genuinely concurrent with an in-progress clear()" may
  survive.
- Impact in druid: `WallProvider.clearCache()` / `clearWhiteList()` (`WallProvider.java:338-346`), reached from
  `WallFilter.clearProviderCache()` and the JMX operation `WallFilterMBean.clearWhiteList()`: a SQL statement checked
  just before the clear can keep its cached white-list (or parsed-SQL) entry (reasoning, not tested through
  `WallProvider`).
- Hardware: not applicable (interleaving).
- Upstream: fixed in Spring (above); not found in druid's issues or PRs.
- Confidence: high that it happens; medium that the druid maintainers call it a bug (no documented contract, small
  impact).

### F4. `WebAppStat.reset()` clears the session map under the read lock: concurrent resets throw `ConcurrentModificationException` — BUG-SC
- Test: `tests/FindingWebAppStatResetTest.kt`; log: `out/logs/FindingWebAppStatResetTest.classic.log` (sc and jmm:
  TIMEOUT).
- Scenario and results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | reset(): ok | reset(): ConcurrentModificationException |
  | hasSession(): false | |

  Two sessions recorded. Sequentially both resets return `ok`.
- Explanation: the sessions are an `LRUCache` (a `LinkedHashMap`, `LRUCache.java:21`) guarded by
  `sessionStatLock` (`WebAppStat.java:64-66`); `getSessionStat(id, true)` changes it under the write lock
  (lines 328-350), but `reset()` iterates it and calls `clear()` under the read lock (lines 151-160). In the classic
  trace thread 2 is inside its iteration (line 155) when thread 1, also holding the read lock, clears the map
  (line 158); thread 2's next `iter.next()` throws. `getSessionStatDataList()` iterates under the read lock too
  (lines 501-520), so the monitoring page's session list fails the same way during a reset (reasoning, not tested).
- Contract: no sentence; the class's own locking (the write lock for changes) is the evident contract, and `reset()`
  is the monitoring page's "/reset-all.json" (`DruidStatService.java:85-86` → `DruidStatManagerFacade.resetAll()` →
  `WebAppStatManager.resetStat()`); the exception aborts the request and skips the SQL and data source resets that
  follow in `resetAll()` (`DruidStatManagerFacade.java:76-86`).
- Hardware: not applicable (interleaving).
- Upstream: not found (issue search for `WebAppStat`, `reset-all`, `ConcurrentModificationException reset`); unchanged at
  the pinned commit.
- Confidence: high that it happens; low impact (monitoring statistics, two overlapping resets or a reset during the
  session page).

### F5. A `close()` of a pooled handle racing with its owner's `close()` returns before the connection is back in the pool — BY-DESIGN
- Test: v1 of `tests/DruidPoolBorrowCloseTest.kt` (source kept as `out/logs/v1/DruidPoolBorrowCloseTest.kt.txt`); logs:
  `out/logs/v1/DruidPoolBorrowCloseTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | borrow(): 5 | |
  | close(5): void | close(5): void |
  | | borrow(): 4 |
  | state(): pooling=5 active=1 | |

  Sequentially thread 2's `borrow()` gets connection 5 back (the pool is LIFO), whichever close does the work.
- Explanation: the owner's `close()` wins the CAS on `closing` (`DruidPooledConnection.java:260`) and recycles; the other
  thread goes through `syncClose()` (line 257), sees `closing != 0` and returns at once (line 293), before the owner's
  `recycle` has pushed the connection back (`DruidDataSource.java:2029`). Its next `borrow()` takes another connection.
  The final counts are consistent; nothing leaks and nothing is handed out twice (v2 of the test checks that and
  passes these scenarios under all three checkers).
- Contract: nothing promises that a `close()` racing with another `close()` of the same handle returns only after the
  connection is back; `java.sql.Connection.close` says only that closing a closed connection is a no-op. Listed so that
  the v1 failure is not mistaken for a bug.
- Confidence: high that it is harmless.

## Tool gaps and limitations met
- sc and jmm TIMEOUT (120 s) on `FindingLruCacheDoubleDecrementTest` and `FindingWebAppStatResetTest`, with no report in
  the logs. `ConcurrentLruCache` drains under a contended `ReentrantLock.tryLock`, which `GUIDE-RUN3.md` §6 lists as
  unreliable under sc/jmm (conductor); `WebAppStat.reset()` sets about 60 atomics per call under a
  `ReentrantReadWriteLock` (lock-heavy, long executions: L26). Not reduced to a reproducer; for these BUG-SC candidates
  the classic checker is the evidence.
- `DruidPoolBorrowCloseTest` v2 timed out under all three checkers (8 scenarios × ≤ 500 invocations of pool code); the
  scenarios reached are listed in the table, none failed.
- No new tool gap. Every log has `[WARN] Failed to get object field offset for field arg$1 …` for the captured fields
  of a JDK lambda class; it did not affect the runs.

## Notes
- Calls: 10 `hunt-*` calls of 18 (1 fetch, 3 compiles, 5 `hunt-run-class`, 1 `hunt-run … classic`); no jcstress and no
  herd7 (every candidate is a plain interleaving).
- Fixtures (`tests/DruidSupport.kt`): `DruidDataSource` built with `init()` in the test constructor (Lincheck does not
  analyse the constructor), `setCreateScheduler`/`setDestroyScheduler` with a scheduler that runs nothing (so `init()`
  starts no create or destroy thread), `setLoadSpifilterSkip(true)`, `setTestWhileIdle(false)`, a private `MockDriver`,
  and `unregisterMbean()` right after `init()` so the invocations do not accumulate JMX beans. druid logs through
  `java.util.logging` here (no slf4j on the classpath); the root logger is set to `OFF`. No library class was stubbed or
  modified.
- The pool tests never let a borrower find the pool empty: with the no-op scheduler nobody would create a connection,
  and `pollLast` would wait forever (maxWait -1).
- `DruidPoolBorrowCloseTest` v1 asserted which physical connection a borrow gets; that is not a promise when a close
  of the same handle is still in progress (F5). v2 returns only "ok" from `borrow()` and checks idle/active/open counts.
- First-run comparison: no copy of a JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap structure. The
  `ConcurrentLruCache` is a copy of Spring's (itself inspired by ConcurrentLinkedHashMap); the earlier runs did not
  test it.
