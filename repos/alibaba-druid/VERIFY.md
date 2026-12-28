# alibaba/druid — verification (com.alibaba:druid:1.2.28)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 two overlapping `shrink()` calls leak a connection and throw NPE (BUG-SC) | REAL-BUG, BUG-SC, high | Source of `shrink`, `DestroyTask`, `DestroyConnectionThread`; every caller of `shrink`; agent's classic trace; classic re-run FAIL; new variant with the destroy task as first shrink, classic FAIL; wiki contract; upstream issues, master diff |
| F2 `ConcurrentLruCache` double decrement on eviction + `remove` (BUG-SC) | REAL-BUG, BUG-SC, low (latent) | Source; classic trace; classic re-run FAIL; Spring fix c1aa1b7405 / gh-37268 read; compared with F70 and gh-37287; F70's path checked in druid's copy (classic FAIL); no `remove()` callers in druid |
| F3 `ConcurrentLruCache.clear()` keeps a finished put (BUG-SC) | REAL-BUG, BUG-SC, medium | Source; classic trace; classic re-run FAIL; Spring fix bb7ea37f1b / gh-37287 read; reachability through `WallProvider`/`WallFilter` JMX operations |
| F4 `WebAppStat.reset()` clears under the read lock: CME (BUG-SC) | REAL-BUG, BUG-SC, medium | Source; callers (`/reset-all.json`, JMX); classic trace; classic re-run FAIL; wiki on Reset All |
| F5 racing `close()` returns before the connection is back (BY-DESIGN) | BY-DESIGN | Source of `close`/`syncClose`; v1 log |

Tool gaps: the agent reported none, and I found none to re-check. The `sc`/`jmm` timeouts on F2 and F4 have no report.
F2 drains under a contended `tryLock`, which `GUIDE-RUN3.md` §6 already lists: a false hang under `sc`/`jmm`, a
regression of fix the experimental change. F4's `reset()` makes about 60 atomic writes under a `ReentrantReadWriteLock` (L26).
For these interleaving candidates the classic checker is the evidence.

## F1. Two overlapping `DruidDataSource.shrink()` calls leak a physical connection, and the NPE can end the destroy thread

**Source** (`sources/com/alibaba/druid/pool/DruidDataSource.java`).
`evictConnections` and `keepAliveConnections` are instance fields (lines 113-114), the same array for every shrink.
`shrink(boolean checkTime, boolean keepAlive)` (line 3069) works in three steps:
- it takes the pool lock (3076);
- it writes the connections to close into `evictConnections[evictCount++]` (3109, 3123, 3126 for the timed shrink, 3143
  for `shrink()`), compacts `connections` and lowers `poolingCount` (3155-3165), and unlocks (3172);
- only then does it close `evictConnections[0..evictCount)` (3176-3181) and null the whole array (3183).

`evictCount` is local, but the array is shared. A second shrink that takes the lock in the window writes its entries
from slot 0. The first shrink then either closes the second one's connection and leaks its own (already removed from
`connections`), or reads `null` after the second shrink's line 3183 and throws `NullPointerException` at line 3178.
The agent's classic trace follows these steps exactly (log lines 28-70): T1 unlocks at 3172, T2's `close()` goes
through `recycle` → `putLast` (2029, 2200), T2's shrink writes slot 0 (3143) and nulls the array (3183), and T1 reads
`null` at 3177. The agent's explanation is right.

**Who calls `shrink()` concurrently.** A grep over `sources/` finds one internal caller, `DestroyTask.run()`
(`shrink(true, keepAlive)`, line 2893). That task runs either on the single `DestroyConnectionThread` (line 2878) or
as one `scheduleAtFixedRate` task of a `destroyScheduler` (lines 986-993), which never overlaps itself. Nothing
inside druid runs `shrink` from `removeAbandoned`, `checkTime` or anywhere else. The second caller is always outside:
- the public `shrink()` (line 3061), also a JMX operation (`DruidDataSourceMBean.java:33`);
- `DruidDataSourceC3P0Adapter.shrink()` (line 337, also in its MBean);
- `shrink(boolean)`, called by application code.

So the real race is the destroy task against a manual or JMX `shrink()`. The tests' `NoopScheduler` removes the
destroy thread entirely; it does not add a caller. The agent's test pits two public shrinks against each other, which
can also happen (two JMX calls).

I added `tests/FindingShrinkDestroyTaskTest.kt` to show the realistic pairing. Thread 1 runs `DestroyTask.run()`, the
exact job of the destroy thread. Thread 2 returns the borrowed connection and calls `shrink()`. The idle connection
gets a last-active time far in the past, so the timed shrink evicts it by idle time (lines 3114-3124). This works
under both Lincheck's constant clock (1337) and the real clock. Classic FAIL: `destroyTask(): NullPointerException`.
The trace shows T1 listing the idle holder at line 3123 and unlocking at 3172. T2 writes slot 0 at 3143, closes it
and nulls the array at 3183. T1 then reads `null` at 3177 and throws at 3178.

**Does the NPE end `DestroyConnectionThread`?** Yes. Its loop (lines 2861-2882) calls `destroyTask.run()` inside a
`try` that catches only `InterruptedException` (2879). A `RuntimeException` leaves `run()` and the thread
terminates. `createAndStartDestroyThread` is called only from `init()` (line 809), so the thread comes back only after
`restart()`. With a `destroyScheduler`, `ScheduledExecutorService.scheduleAtFixedRate` suppresses all later runs after
an exception. From then on, nothing evicts idle connections by `minEvictableIdleTimeMillis` / `phyTimeoutMillis`, the
keep-alive stops, and `removeAbandoned` stops.

**Contract.** druid wiki "DruidDataSource配置属性列表", `timeBetweenEvictionRunsMillis`: "1) Destroy线程会检测连接的间隔时间，
如果连接空闲时间大于等于minEvictableIdleTimeMillis则关闭物理连接。" (the Destroy thread checks connections at this
interval and closes the physical connection of every connection idle for at least `minEvictableIdleTimeMillis`).
Both effects break it: the evicted connection's physical connection is never closed, and a dead destroy thread
checks nothing. Nothing documents `shrink()` as single-caller, and the class exposes it as a management operation.

**Checker artefacts.** None. These are classic runs on real memory with real JDK classes. The pool, driver and
handles are built in the test constructor, `shrink()` = `shrink(false, false)` reads no clock, and the variant's
eviction holds under both clocks. The agent's `sc`/`jmm` runs fail with the same outcome. No `VerifyError` or
retransform failure appears in the logs.

**Upstream.** Issue/PR search (`shrink evictConnections`, `shrink NullPointerException`,
`DestroyConnectionThread NullPointerException`, `shrink concurrent`) finds only single-threaded shrink problems:
#4692, #3733, #5119, #4688, #2147. #5939 is an unrelated startup NPE. `DruidDataSource.java` on `master` (fa8dc99)
differs from 1.2.28 only in an Oracle driver check and the `maxWaitThreadCount` comparison. Not found.

**Severity: high.** The reproducer shows a leaked physical connection and an exception out of the destroy task. The
loss of the destroy thread is permanent (until `restart()`), but the pool keeps lending connections: `testWhileIdle`,
on by default, validates idle connections on borrow. So this is a resource leak plus a lost maintenance function,
not lost data or a hang. The lead may rate it critical if a permanently dead maintenance thread counts as a permanent
hang.

Explanation: `explanations/F1.md` corrected ("two scratch arrays", the caller analysis, the destroy-thread loop
quoted, the variant test). `stories/F1.json`: dropped the misleading `stale` mark (T1 reads the newest value, `null`),
and the outcome now names the variant. The story check passes.

## F2. `ConcurrentLruCache`: an eviction overlapping a `remove()` counts the entry down twice

**Source** (`sources/com/alibaba/druid/util/ConcurrentLruCache.java`).
`remove(K)` (175-183) takes the node out of the map (176), marks it `PENDING_REMOVAL` (`markForRemoval`, 189-200) and
queues a `RemovalTask` (181) whose drain loses `tryLock` (109) while another thread drains. Meanwhile the drainer's
`AddTask.run` counts up (214) and `evictEntries` (221-230) polls the same node, finds no map entry (227) and calls
`markAsRemoved` (228). That call moves PENDING → REMOVED and decrements (152). The drain loop then runs the queued
`RemovalTask` (243-247): `evictionQueue.remove` is a no-op, because the node is no longer linked, but `markAsRemoved`
CASes REMOVED → REMOVED and decrements again, since nothing checks the state (147-156). `currentSize` is now one below
the number of entries. The eviction threshold is then never reached for that extra entry, and `clear()` keeps the
offset too (it decrements per removed node).

The classic trace matches. T2's add task counts 1 → 2 and starts polling key 2. T1's `remove(2)` runs completely, its
`tryLock` failing. T2's eviction counts 2 → 1, and the drain loop runs the removal task (count 1 → 0). Post:
`put(4)` counts 0 → 1, which is not above the capacity, so `get(3)` = 30 and `size()` = 2.

**Relation to Spring and to F70** (patches read from github.com, issues with `gh api`):
- Spring commit c1aa1b7405, "Prevent double size decrement in ConcurrentLruCache", closes **gh-37268** (milestone
  7.0.10). It describes exactly this path: "when a write drain runs a queued AddTask whose eviction polls a node that a
  concurrent remove(K) has already taken out of the cache, the eviction decrements the size, and the queued
  RemovalTask for the same node decrements it again". The fix adds `if (current.state == CacheEntryState.REMOVED)
  return;` to `markAsRemoved`. **druid's F2 = Spring gh-37268.**
- gh-37287 (commit bb7ea37f1b) is the `clear()` fix, i.e. druid's F3, not F2.
- F70 (second run, `repos/spring/`, Spring 7.0.10, which already has both fixes) is a third path. A put inserts its
  node and is preempted before `processWrite(new AddTask(node))`. `remove()` drains its `RemovalTask` first, which
  decrements for a node that was never counted. The late `AddTask` counts it back but skips the eviction, because the
  node is not active. The count is wrong only temporarily (one early decrement, undone), and the surplus entry lasts
  until the next miss. In F2 one node is decremented twice, and the error is permanent and grows with each race.
  Spring's guard does not cover F70, and Spring `main` still has it.
- druid's copy also carries F70's path. My `tests/CheckLruCacheRemoveBeforeAddTest.kt` runs Spring's F70 scenario
  with `computeIfAbsent` and fails under classic (`put(1)`; `put(2)` ‖ `remove(2)`, `put(3)`; `put(3)`,
  `size()` = 2 for capacity 1). The preemption falls inside `ConcurrentHashMap.addCount`, after the node is in the
  table, i.e. between lines 70 and 82, the same point as in Spring's trace. It is not an agent candidate; I list it
  for the lead.

**Contract.** Class Javadoc, line 16: "Simple LRU (Least Recently Used) cache, bounded by a specified cache
capacity." It is broken for good.

**Reachability.** `ConcurrentLruCache` is used only by `WallProvider` (lines 67-69), which calls `computeIfAbsent`,
`get`, `keys`, `clear` and `forEach`, never `remove`. `keys()` returns the map's key set, but `WallProvider` only copies
it (305-336). So neither F2 nor the F70 path can happen through druid's own code. The class is public
(`com.alibaba.druid.util`), and the Javadoc contract is broken for any user who calls `remove`. That makes it a latent
real bug, not BY-DESIGN, since nothing documents the overshoot.

**Severity: low** (latent), as the lead's rule for this repository says. Judged on the reproducer alone, the effect
(capacity exceeded for good, one more entry per race) would be high.

**Upstream.** No druid issue or PR (`ConcurrentLruCache` search: only #5602 and #5521, both refactorings). The file
last changed 2023-12-14 (3dfb396a88) and is identical on `master`.

Explanation: `explanations/F2.md` correct; I added the gh-37268 reference and a paragraph on why this is not F70's
path. The story check passes.

## F3. `ConcurrentLruCache.clear()` keeps an entry whose put returned before the clear started

**Source.** `computeIfAbsent` puts the node into the map (69-79) and calls `processWrite` (102-106). If `tryLock`
(109) fails, the put returns with its `AddTask` still queued: the node is in the map but not in the eviction queue.
`clear()` (129-142) takes the lock, removes only the nodes it polls from the eviction queue (133-136), and runs
`writeOperations.drainAll()` last (138). That drain links the finished put's node into the queue, and the node stays
in the map.

The classic trace matches. T1 is inside `evictionLock.unlock()` (116) when T2's `put(2)` fails `tryLock` and returns
20. T2's `clear()` blocks in `lock()` (130), T1 finishes, `clear()` polls only key 3, and `drainAll` runs key 2's add
task. Post `get(2)` = 20, although `put(2)` preceded `clear()` in the same thread.

**Contract.** druid's copy has no Javadoc on `clear()`. The Spring class it copies (linked from the class Javadoc,
lines 17-19) documented it as "Immediately remove all entries from this cache." until bb7ea37f1b. Spring's fixed
Javadoc lets only "An entry added concurrently while this method is running" survive. Here the entry was added before
the call, by the calling thread itself, so it violates the evident meaning, Spring's original promise and Spring's
weakened one.

**Upstream.** Spring gh-37287, "`ConcurrentLruCache.clear()` can miss entries added while it's running" (commit
bb7ea37f1b, 7.0.10): it drains the pending writes before polling. Spring `main` (fetched 2026-12-12) goes further and
walks `this.cache.values()` in `clear()`. Not reported to druid, and druid `master` is unchanged.

**Reachability.** `WallProvider.clearCache/clearWhiteList/clearBlackList` (338-350) and `WallProvider.reset`
(120-130) call `clear()`. They are reached from `WallFilter.clearProviderCache`, `clearWhiteList` (1559-1561) and
`resetViolationCount` (1555-1557), all declared in `WallFilterMBean` (lines 34, 42, 44). A SQL statement checked just
before the clear can keep its white-list, black-list or parsed-SQL entry. Not tested through `WallProvider`.

**Severity: medium.** The reproducer shows a maintenance operation that leaves one entry whose insertion completed
before it. The surviving value is correct, and in druid the operation is an admin/JMX action.

Explanation: `explanations/F3.md` correct; I added Spring's original Javadoc quote and the `reset()` /
`resetViolationCount` path with exact lines. The story check passes.

## F4. `WebAppStat.reset()` clears the session map under the read lock: concurrent resets throw CME

**Source** (`support/http/stat/WebAppStat.java`). `sessionStatMap` is an `LRUCache`, a plain `LinkedHashMap`
(`LRUCache.java:21`, constructed at line 231), guarded by `sessionStatLock` (64-66). Additions take the write lock
(328-350). `reset()` takes the read lock (151), iterates (153-157) and calls `clear()` (158). Two readers hold the
read lock at once, so one reset's `clear()` (`modCount` 2 → 3, visible in the trace) makes the other's `iter.next()`
(155) throw `ConcurrentModificationException`. The classic trace shows exactly this: T2 stops inside
`WebSessionStat.reset()` of the first entry, T1 resets and clears, and T2's next `next()` throws.
`getSessionStatDataList()` (501-520) iterates under the read lock too, so the session page can fail during a reset
(reasoning). `getSessionStatData(id)` (293) reads the map without any lock: a separate, untested observation.

**Callers.** The statistics page's "Reset All" → `/reset-all.json` (`DruidStatService.java:85-86`) →
`DruidStatManagerFacade.resetAll()` (76-86; `resetEnable = true` by default, line 43) →
`WebAppStatManager.resetStat()` (155-160) → `WebAppStatUtils.reset` → `WebAppStat.reset()`. `DruidStatService` is
also a JMX bean (`registerMBean`, line 353), whose `service(url)` takes the same path. Two concurrent resets need two
admin requests (or JMX calls). Request threads do not trigger it, because they take the write lock.

**Contract.** No thread-safety sentence. The class's own discipline (changes under the write lock) is the evident
contract, and Reset All is documented: wiki "配置_StatViewServlet配置" §3, "在StatViewSerlvet输出的html页面中，有一个功能是Reset
All，执行这个操作之后，会导致所有计数器清零，重新计数。" (the page has a Reset All function; afterwards all counters are
zero). The failing request throws and skips the rest of its `resetAll()`. The concurrent reset completes.

**Upstream.** Not found (searches for `WebAppStat ConcurrentModificationException`, `reset-all
ConcurrentModificationException`). The file is unchanged on `master` (last change 2024-02-25, 246ef7140c).

**Severity: medium.** An auxiliary operation throws.

Explanation: `explanations/F4.md` correct; I changed the `resetAll()` consequence to "that request skips …" and
added the default `resetEnable`. The story check passes.

## F5. A racing `close()` returns before the connection is back — BY-DESIGN (agreed)

A non-owner `close()` sets `asyncCloseConnectionEnable` (`DruidPooledConnection.java:253`) and goes through
`syncClose()` (257). If the owner's `close()` already passed its check of that flag and won the `closing` CAS (261),
`syncClose` sees `closing != 0` and returns (293) while the owner is still in `recycle`
(`DruidDataSource.java:2029`). The v1 failure is only `borrow(): 4` instead of `5`, and the state is consistent
(`pooling=5 active=1`). Nothing promises which connection a borrow gets (LIFO order) or that a racing second
`close()` waits for the first. v2 checks the counts and passes the custom scenarios under all three checkers.
Not re-run.

## Runs (verifier)

All with `HUNT_LOG_DIR=repos/alibaba-druid/out/verify-logs`, JDK 17, checker timeout 120 s; 7 `hunt-*` calls of 10.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (adds `FindingShrinkDestroyTaskTest`, `CheckLruCacheRemoveBeforeAddTest`) | 8 files compiled |
| 2 | `FindingShrinkSharedArrayTest classic` | FAIL 35.7 s: `shrink(): NullPointerException`, `leaked(): 1` |
| 3 | `FindingShrinkDestroyTaskTest classic` | FAIL 35.2 s: `destroyTask(): NullPointerException` |
| 4 | `FindingLruCacheDoubleDecrementTest classic` | FAIL 13.3 s: `get(3): 30`, `size(): 2` (capacity 1) |
| 5 | `FindingLruCacheClearTest classic` | FAIL 25.3 s: `get(2): 20` after `put(2)`, `clear()` |
| 6 | `FindingWebAppStatResetTest classic` | FAIL 28.2 s: `reset(): ConcurrentModificationException` |
| 7 | `CheckLruCacheRemoveBeforeAddTest classic` | FAIL 22.1 s: `size(): 2` (capacity 1), F70's path |

No jcstress and no herd (all candidates are plain interleavings). Upstream reads: druid `master` files from
raw.githubusercontent.com, the two Spring patches from github.com, issues with `gh api` (GET only). The temporary
`upstream/` clone was deleted.
