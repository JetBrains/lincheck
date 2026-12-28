# Verification — xuxueli/xxl-job (xxl-job-admin @ 693d276, xxl-job-core 3.5.0)

Verifier's re-check of the testing agent's candidates (`RESULT.md`, `findings.json`, `tests/`, `out/logs/`,
`explanations/`, `stories/`).
Sources read: `java-src/` (the agent's unmodified copy of `xxl-job-admin` at `693d27640b`).
`JobScheduleHelper`, `ExecutorRouteLRU`, `ExecutorRouteLFU`, `ExecutorRouteStrategyEnum`, `JobTrigger` and
`JobTriggerPoolHelper` are byte-identical to the 3.5.0 release commit `3bebfc1609` (there is no `v3.5.0` tag) and to
`master` (fetched raw from GitHub and diffed).
Also fetched at the pinned commit: `XxlJobServiceImpl.java`, `AdminJobBizImpl.java`, `XxlJobLog.java`,
`mapper/business/XxlJobLogMapper.xml` and `doc/XXL-JOB官方文档.md` (for the callers, the log row and the quotes).
Upstream checked with GET requests only (GitHub issues and search API).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 time ring: a job pushed while the ring thread takes out the same second is never triggered (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | the copied ring loop, line by line, against lines 214-249; every caller of `pushTimeRing` and of `ringData`; classic re-runs of both tests FAIL; the upstream dispute (#2877, #3527/#3528 and four more PRs) |
| F2 `ExecutorRouteLRU.route` throws `ConcurrentModificationException` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines; classic re-run FAIL (same interleaving); callers of `route` and the threads they run on; what the exception does to the trigger and its log row (mapper SQL); issue search |
| F3 `ExecutorRouteLFU.route` throws `IndexOutOfBoundsException` (BUG-SC) | **REAL-BUG** (BUG-SC, high), a separate finding | source lines and JDK 17 `HashMap.putVal`/`HashIterator`; classic re-run FAIL (same interleaving); the agent's `jmm` NPE (a read-read incoherent execution, not evidence); issue search |

No candidate was dropped. The agent reported no tool gaps (`"tool_gaps": []`); the two 120-s timeouts
(`FindingRouteLruTest.jmm`, `FindingRouteLfuTest.sc`) are slow explorations, not checker defects, and were not re-run.

## F1. A job pushed into the time ring while the ring thread takes out the same second is never triggered

**The copied ring loop.** The ring thread's body exists only inside the anonymous `Runnable` of `start()`
(`JobScheduleHelper.java:199-253`), so the test copies it into `ringBeat` (`tests/XxlJobSupport.kt`). Line by line
against the 3.5.0 source:
`new ArrayList<>()` (216) = `ArrayList<Int>()`; `nowSecond` from `Calendar` (219) = the operation's parameter;
`for (int i = 0; i <= 2; i++)` (220) = `for (i in 0..2)`; `ringData.remove((nowSecond+60-i)%60)` (221) = the same
expression on the same `ConcurrentHashMap` (boxed with `Integer.valueOf` in both);
`CollectionTool.isNotEmpty(ringItemList)` (222) = the same call; `ringItemList.stream().distinct().toList()` (224) =
the same JDK chain (the compiled `XxlJobSupportKt.class` references `java/util/stream/Stream` and no
`kotlin/streams/StreamsKt`, so `toList()` is JDK 16's `Stream.toList()`, not Kotlin's extension);
`ringItemListDistinct.size() < ringItemList.size()` (225) = the same comparison with an empty body (the warning at 226
only concatenates the local `ringItemData`); `ringItemData.addAll(...)` (230) = the same.
Lines 235-243 (debug log of the local list, `trigger` of each collected id, `clear`) are replaced by returning the
collected list; `catch (Throwable e)` (245) = `catch (e: Throwable)` returning `error: …`, and like the original it
triggers nothing.
The copy is faithful. The push side is not a copy: the test calls the private `pushTimeRing` (302-311) itself through
a `MethodHandle`.

**Source.** `ringData` is a `ConcurrentHashMap<Integer, List<Integer>>` of plain `ArrayList`s (40).
`pushTimeRing` gets the second's list with `computeIfAbsent` (304-306) and then calls the plain `add` (309) on it,
outside the map. The ring thread removes the list (221) and copies it with a stream (224). The agent's explanation and
line numbers are correct; I also confirmed in the re-run trace that the switch falls inside `ArrayList.add` (after
`modCount = 2` and `size ➜ 1`, before the element store), and that a switch anywhere between `computeIfAbsent`'s
return and the end of `add` gives the same loss.

**Which threads race (the upstream dispute).** `pushTimeRing` is private; its only call sites are lines 119 and 134,
both inside the schedule thread's `Runnable` (thread created at 52, named
`xxl-job, admin JobScheduleHelper#scheduleThread` at 195). The only other users of `ringData` are the ring thread
(`remove` at 221; thread created at 199, named `…#ringThread` at 255) and `stop()` (reads only, 337-339).
Every other trigger path goes straight to the trigger pool and never touches the ring: the schedule thread's direct
trigger of a just-expired job (106), the misfire handler (`MisfireFireOnceNow.java:15`, called at 97), the manual and
API trigger (`XxlJobServiceImpl.java:442`, reached from `AdminJobBizImpl.java:154`), retries
(`JobFailAlarmMonitorHelper.java:52`) and child jobs (`JobCompleter.java:85`). `XxlJobAdminBootstrap` creates one
`JobScheduleHelper` (105-106).
So the maintainer is right that one thread pushes and one thread takes, and wrong that "ringData 操作时全局串行"
(ringData operations are serial): the race is **schedule thread (`computeIfAbsent` + `add`) ‖ ring thread (`remove` +
stream copy)**, and nothing orders them (the schedule thread's database lock, 81, is not taken by the ring thread).
They do run at the same time: both align on full seconds (181 and 207); a scan that started in second S-1 reads `now`
at 82 and then pushes, for up to (fast max + slow max) × 10 jobs, at least 3000 (67), the jobs due in second S (2.3 branch, 134) and the
next run of just-expired jobs (2.2 branch, 119); when the scan runs past S.000 (or takes more than a second, 178, so
the schedule thread does not even wait), those pushes meet the ring thread emptying S, S-1 and S-2. A push that comes
entirely after the `remove` is safe: `computeIfAbsent` creates a new list and the next beat's look-back (220) finds it.
Only a push whose `computeIfAbsent` returned the list that the ring thread then removes is lost (or, if the `add`
overlaps the stream, makes the whole beat throw).

**Contract.** `doc/XXL-JOB官方文档.md:2947` (v3.3.0 release notes): "调度时间轮组件强化，保障不重不漏：…时间轮转动时校验临近刻度，
避免极端情况下遗漏刻度" ("the time ring is strengthened to guarantee neither repeats nor misses"); the comment at
`JobScheduleHelper.java:220`, "避免调度遗漏" ("avoid missing a schedule"). For a scheduler, a due run that never fires is
an evident violation anyway.

**Checker artefacts.** None. The evidence is a `classic` interleaving on real memory. The tested objects are created in
the test's constructor; the only static state is the logger (SLF4J NOP). No `VerifyError` or retransformation failure
in any log.

**Evidence.** Re-run `FindingTimeRingLostTriggerTest.classic`: FAIL in 8.6 s, `push(3)`; `push(2) ‖ beat(10): [3]`;
`beat(11): []` — job 2 is in no beat (sequentially `[3, 2]`/`[]` or `[3]`/`[2]`); the interleaving is identical to the
agent's. Re-run `TimeRingTest.classic`: FAIL in 49.8 s, `push(2)`; `beat(11): error: ConcurrentModificationException ‖
push(2)` — the `add` falls between the spliterator's `getFence()` (`modCount ➜ 1`) and its final check, so the beat
throws and the job pushed *before* it is dropped too. The agent's `sc` and `jmm` runs of both tests fail as well.

**Consequence.** The lost job is in no log: it never reaches `JobTrigger`. Right after the push the schedule thread moves
its next trigger time past the lost run (123, 138) and writes it to the database (148-153), so neither the misfire
handling nor any retry sees it. In the CME variant every job collected by that beat is dropped; the `catch` (245) only
logs.

**Upstream.** Known and rejected. Issue #2877 (2022, "时间轮有并发问题，极端情况下丢失调度", "一个线程向时间轮添加，一个线程删除") —
closed by the maintainer on 2025-11-19: "新版本代码有针对性优化，另外问题无法复线" (the new code has a targeted optimisation; cannot
reproduce). Issue #3527 (2024, the exact get / remove / addAll / add table of this finding) — closed by its author for
PR #3528, which the maintainer closed on 2025-08-23: "ringThread 单线程运行，针对 ringData 操作时全局串行逻辑，并不存在并发 remove和get。
理论上该问题不存在，实际也未复现。" PRs #2892, #3372 and #3373 (closed by their authors) and #3607 (closed by the maintainer on
2025-11-19 with the #2877 reply) proposed CAS or `merge` fixes. A commenter on #2877 (2024-10-19) describes the same
get → remove → add window. The "optimisation" is `computeIfAbsent`, which fixes #3388 (two pushers' get-then-put; the
maintainer: "限制单线程运行") but not this race. So F1 is a duplicate of a known report that upstream rejected with a wrong
argument; that does not make it not-a-bug. Unchanged on `master`.

**Severity: critical.** A pending trigger accepted by the ring is silently lost: the job's run never happens, with no log
row, no retry and no misfire handling; the CME variant loses every job of the beat. The window is short (the reporters
of #3527 saw losses above 10,000 second-level jobs), but the effect is lost work.

`explanations/F1.md` corrected: which two threads race and why the other trigger paths do not; the database update
comes after the push, not before; the CME variant is attributed to `TimeRingTest` under `classic`.
`stories/F1.json` checked (0 problems), unchanged.

## F2. Two triggers of one job routed at the same time make `ExecutorRouteLRU.route` throw `ConcurrentModificationException`

**Source.** The router is the single instance `new ExecutorRouteLRU()` of `ExecutorRouteStrategyEnum.LEAST_RECENTLY_USED`
(`ExecutorRouteStrategyEnum.java:17`). Its per-job maps are plain `LinkedHashMap`s with `accessOrder = true`
(`ExecutorRouteLRU.java:47`) kept in a static `ConcurrentHashMap` (28) and used without a lock: `containsKey`/`put`
(52-56), a `keySet()` walk (59-63), `remove` (64-68), and `entrySet().iterator().next()` + `get` (71-72). With access
order `get` (72) is a structural change: `afterNodeAccess` moves the entry to the tail and increments `modCount`.
The re-run trace matches the agent's: after the initial route the order is `e2, e1` and `modCount` is 3; thread 2's
key iterator checks `modCount` (3) in its second `next()` and is switched out; thread 1's whole `route` does
`get("e2")` (order `e1, e2`, `modCount` 4); thread 2 steps to `e1.after` (now `e2`), and its third `next()` throws.
The agent's explanation is correct.

**Who calls `route` concurrently for one job.** Only `JobTrigger.processTrigger` (`JobTrigger.java:181`), reached from
`JobTrigger.trigger` (109), which runs only on the trigger pools (`JobTriggerPoolHelper.java:115-123`): fast pool with
10 core threads (30-31), slow pool with 10 core threads (49-50), queues of 2000 and 5000. Every trigger source submits
there: the ring thread (240), the schedule thread's direct trigger (106), misfire (`MisfireFireOnceNow.java:15`),
manual/API (`XxlJobServiceImpl.java:442`), retry (`JobFailAlarmMonitorHelper.java:52`) and child jobs
(`JobCompleter.java:85`). So two pool threads route the same job at once whenever two triggers of that job are taken
from the queue together. The `addressList` passed in is a fresh list per trigger (`group` is loaded per trigger at
`JobTrigger.java:80`, and `XxlJobGroup.getRegistryList` splits its address string into a new list, 27-32), so the only shared state is the router's.

**What the exception does.** It propagates out of `processTrigger` and `trigger` and is only logged
(`JobTriggerPoolHelper.java:124-125`). The log row inserted at `JobTrigger.java:152` keeps `trigger_code = 0` and
`handle_code = 0` (`XxlJobLog.java:26, 31`, `int` defaults; `XxlJobLogMapper.xml:120-133`). `findFailJobLogIds`
(`XxlJobLogMapper.xml:233-240`) needs `handle_code != 0 OR trigger_code NOT IN (0, 200)` and `findLostJobIds` (249-260)
needs `trigger_code = 200`, so the row is neither retried nor alarmed nor marked lost: the trigger is lost and the log
shows a run that never ends.

**Contract.** No Javadoc on threading. The concurrent use is evident and documented: one router object for all trigger
threads; `doc/XXL-JOB官方文档.md:1588` "调度采用线程池方式实现" (triggering is done by a thread pool) and 1591
"XXL-JOB调度模块默认采用并行机制，在多线程调度的情况下…" (parallel, multi-threaded scheduling by default); the strategy promised at
1168, "最久未使用的机器优先被选举" (the machine unused longest is chosen) — an exception chooses none. The code itself
expects two concurrent first calls for one job (`putIfAbsent`, 48), and the project accepted the same kind of fix for
the round-robin router (PR #1883, merged 2020-08-11: "count++多线程的情况可能会出现并发覆盖"). Lost trigger results are treated as
bugs (doc 2858, 3.x: "避免因默认AbortPolicy导致调度结果丢失问题").

**Checker artefacts.** The router's state is static (B3). The test resets it in its constructor (`resetLruRouter`), and
the re-run trace shows the reset state (`CACHE_VALID_TIME ➜ 86401337`, the map created by the initial route). More
importantly, no leftover state can make `route` throw sequentially: the walk at 59 runs before any removal, so a
`ConcurrentModificationException` needs a second thread. `classic`, real memory, real JDK `LinkedHashMap` code.

**Evidence.** Re-run `FindingRouteLruTest.classic`: FAIL in 8.4 s, `route(): ok`; `route(): ok ‖ route():
ConcurrentModificationException`; `route(): ok`, same interleaving as the agent's. The agent's `sc` fails the same way;
its `jmm` timed out at 120 s — a classic failure suffices for an interleaving bug.

**Upstream.** Not found (issue/PR search: ExecutorRouteLRU, jobLRUMap, LRU, ConcurrentModificationException; #435, the experimental change,
#2348 are about stale LRU data, #3159 is an open refactoring to per-app statistics). Unchanged on `master`.

**Severity: high.** The core routing operation throws: that trigger of the job is lost, its log row stays "in progress"
for good, with no retry and no alarm.

`explanations/F2.md` corrected: `classic` and `sc` show it (not all three); the pools' 10 core threads with lines; when
two triggers of one job meet; PR #1883. `stories/F2.json` checked (0 problems), unchanged.

## F3. The first two triggers of a job routed at the same time make `ExecutorRouteLFU.route` throw `IndexOutOfBoundsException`

**Source.** Single instance of `LEAST_FREQUENTLY_USED` (`ExecutorRouteStrategyEnum.java:16`); per-job plain `HashMap`
of use counts (`ExecutorRouteLFU.java:40`) in a static `ConcurrentHashMap` (26), shared after `putIfAbsent` (41,
commented "避免重复覆盖") without a lock. Re-run trace, matching the agent's: thread 1 creates the map, misses `e1`
(46) and calls `put("e1", 0)` (47); inside JDK 17 `HashMap.putVal` it has created the table and stored the node into
its bucket, and is switched out before `++modCount` and `++size`. Thread 2 gets the same map (38), finds `e1` with
`containsKey` and `get` (46, value 0, so no `put`), its `keySet()` walk (52) yields nothing because `HashIterator`
only advances when `size > 0`, `new ArrayList<>(entrySet())` (64) copies `toArray()` of a size-0 collection, and
`get(0)` (67) throws. With one executor `new Random().nextInt(1)` (47) is always 0, so the scenario is deterministic.
The agent's explanation is correct.

**Separate from F2.** Different class, different per-job structure (`HashMap` of counts vs. access-ordered
`LinkedHashMap`), different mechanism (a half-done `put` seen by a reader vs. an access-order `get` racing an iterator),
different exception and a different fix site. Same root pattern (a per-job plain map shared by a singleton router), so
one upstream report could cover both; the lead may group them.

**Who calls it, what the exception does, contract.** As F2: the same trigger-pool threads, the same lost trigger and
stuck log row; documented strategy `doc/XXL-JOB官方文档.md:1167`, "使用频率最低的机器优先被选举" (the least used machine is
chosen); thread-pool and parallel-scheduling quotes at 1588 and 1591; PR #1883. The comment "避免重复覆盖" at line 41
shows the author expected two concurrent first calls for one job. Narrower than F2: it needs the first two routings of
a job (a new job, or the first after the daily clear at 32-35) to overlap; later overlaps only lose count increments
(68), which skews the choice but throws nothing (not tested, not part of this finding).

**Checker artefacts.** Static state reset in the constructor (`resetLfuRouter`; the trace shows `jobLfuMap.get(2):
null` in the parallel part); sequentially every address is in the map after lines 45-49, so the copy at 64 is never
empty and no leftover state can throw. The agent's `jmm` failure (`NullPointerException` at 68) is not evidence: in its
graph thread 1 reads `Node#18.value` as 1 (`T1:65`, `rf: T0:537`) and later as `null` (`T1:465`, `rf: T0:120`), a
backwards pair of plain reads of one field (addendum B1.2: allowed by JAM21, by no hardware). The `classic`
interleaving is the evidence.

**Evidence.** Re-run `FindingRouteLfuTest.classic`: FAIL in 10.6 s, `route(): ok ‖ route(): IndexOutOfBoundsException`;
`route(): ok`, same interleaving as the agent's. The agent's `sc` timed out at 120 s — a classic failure suffices for an
interleaving bug.

**Upstream.** Not found (ExecutorRouteLFU, jobLfuMap, LFU, IndexOutOfBoundsException). Unchanged on `master`.

**Severity: high.** As F2: the routing operation throws, the trigger is lost, the log row stays "in progress".

`explanations/F3.md` corrected: only `classic` shows the interleaving (the `jmm` NPE is a different, spec-only
execution); line range 38-70. `stories/F3.json` checked (0 problems), unchanged.

## Runs made by the verifier

4 `hunt-*` calls of the 10 allowed, all `classic`, timeout 120 s, logs in `out/verify-logs/`; no compile (the agent's
`out/classes` was current), no jcstress, no herd (no relaxed-memory candidate).

| Test | Method | Result | Log |
|---|---|---|---|
| FindingTimeRingLostTriggerTest | classic | FAIL (8.6 s): `push(2) ‖ beat(10): [3]`, `beat(11): []` | `verify-logs/FindingTimeRingLostTriggerTest.classic.log` |
| TimeRingTest | classic | FAIL (49.8 s): `beat(11): error: ConcurrentModificationException ‖ push(2)` | `verify-logs/TimeRingTest.classic.log` |
| FindingRouteLruTest | classic | FAIL (8.4 s): one parallel `route(): ConcurrentModificationException` | `verify-logs/FindingRouteLruTest.classic.log` |
| FindingRouteLfuTest | classic | FAIL (10.6 s): one parallel `route(): IndexOutOfBoundsException` | `verify-logs/FindingRouteLfuTest.classic.log` |

The interleavings of the three finding tests are identical to the agent's logs (diffed).
