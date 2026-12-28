# Verification — chinabugotech/hutool (formerly dromara/hutool), cn.hutool:hutool-all:5.8.48

The verifier re-checked the testing agent's five candidates and two tool gaps (`RESULT.md`, `findings.json`, `tests/`,
`out/logs/`, `herd/`, `explanations/`, `stories/`).
Sources read: `sources/` (the 5.8.48 sources jar; release tag `5.8.48` = `v5-master` head `87ec118`, the pinned
commit; the four tested files in the agent's `upstream-dl/` are identical to `sources/`).
Upstream, by GET: the four files at `v5-dev` head `a25dbc6`, and `SimpleCache`, `TaskTable`, `GroupedMap` at `v6-dev`
head `f31c63d` and `v7-dev` head `4b96892` (plus `CacheableAnnotationAttribute` at `v7-dev`; it does not exist on
`v6-dev`); PRs #3391/#3392 with their comments; GitHub issue search; doc.hutool.cn (CronUtil, setting, cache,
AnnotationUtil pages). All downloads were deleted at the end (`upstream-dl/` included). No clone was made.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `TaskTable.getTask(id)` returns another id's task during a remove (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines and locks; classic re-run FAIL, same results and trace; contract (class Javadoc, `Scheduler` API, CronUtil docs); upstream 5.x/6.x/7.x and issues |
| F2 `CacheableAnnotationAttribute.getValue()` returns `null` to a concurrent caller (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source; classic re-run FAIL (inflation threshold set), same trace; contract (no Javadoc promise; evident from the class and its sharing); library reach; upstream |
| F3 the same class's `isValueEquivalentToDefaultValue()` returns `false` for a default value (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, medium) | source; jmm re-run FAIL, classic re-run PASS (5000 invocations), agent's sc PASS (exhausted); execution graph; addendum §B1 shapes; all four herd files re-run, plus a reader-ordered Arm control; allocation barrier |
| F4 `GroupedMap.size()` returns -1 (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source; classic re-run FAIL, same trace; contract ("此对象方法线程安全"); upstream |
| F5 `SimpleCache.get(key, supplier)` lets two threads create one key's value (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source; classic re-run FAIL; a second test through the three-argument entry point gives a complete trace (G1-free) with lock identities; step order corrected; contract (maintainer's statement in PR #3392, code comments); PRs #3391/#3392 read; 5.x/6.x/7.x |
| — `GroupedMap.size()` stale after `remove`/`clear` on one thread (agent's note in `RESULT.md`) | **REAL-BUG** (BUG-SINGLE-THREAD, medium), separate entry **F6** | new test, plain sequence and single-thread Lincheck scenario both FAIL; upstream |
| G1 the classic trace drops events after a folded chain of same-named calls | **genuine, new** Lincheck report defect | reproducer re-run (same incomplete trace); cause located in Lincheck's `foldRecursion`; condition (three or more levels) derived and matched to the agent's two-level log |
| G2 lock-heavy scenarios time out under `sc`/`jmm` | L26 (open part); not re-run | agent's logs read: TIMEOUT at 120 s, no report |

F2 and F3 are **two findings**: they share the class but not the field (`valueInvoked`/`value`, volatile, versus
`defaultValueInvoked`/`defaultValue`, plain), not the method, not the mechanism (an interleaving versus a missing
happens-before edge) and not the fix (swap lines 50 and 51 versus make lines 20-21 volatile or compute the default
under the lock); fixing either leaves the other. One upstream report could carry both.

The random tests `TaskTableTest`, `SimpleCacheTest` (classic PASS) and `GroupedMapTest` were not re-run; their logs
match `RESULT.md`.

## F1. `TaskTable.getTask(id)` and `getPattern(id)` return another id's task or pattern while a task is removed

**Source** (`sources/cn/hutool/cron/TaskTable.java`). Confirmed. `getTask(String id)` (lines 199-205) reads
`ids.indexOf(id)` (line 200) with no lock, then calls `getTask(int)` (lines 182-190), which takes the read lock only
around `tasks.get(index)` (line 186). `remove` (lines 134-150) holds the write lock while it removes the index from
`tasks`, `patterns` and `ids` (lines 142-144). An index read before a `remove` of an earlier id names the next task
afterwards. `getPattern(String id)` (lines 251-257) is the same code. The lookup also reads `ids` (a plain
`ArrayList`) while the remove modifies it. Plain interleaving.

**Contract.** Class Javadoc, `TaskTable.java:16-19`: "任务表将ID、表达式、任务一一对应 … 任务的添加、移除使用读写锁保证线程安全性"
(the table maps ids, patterns and tasks one to one; adding and removing tasks are made thread-safe with a read-write
lock). The literal promise names adding and removing; the lookup by index takes the read lock, so concurrent
lookups are evidently meant to be safe, and a lookup that returns another id's task breaks the one-to-one mapping.
`Scheduler.getTask(id)`/`getPattern(id)` (`Scheduler.java:338-351`) expose the lookups next to `deschedule(id)`
(lines 292-306) on a running scheduler (`TaskLauncher.java:29` reads the table on every tick), and the CronUtil page
of doc.hutool.cn documents adding tasks dynamically while the scheduler runs. Hutool 6.x and 7.x take the read lock
for the whole lookup (below), which confirms the intent.

**Checker artefacts.** None: classic fails; the table and its lists are created per invocation; no reflection, no
static state.

**Evidence.** Verifier re-run `verify-logs/FindingTaskTableGetTaskTest.classic.log`: FAIL, `getTask(3): 4 ‖
remove(2): true`, post `getTask(4): 4`; trace: thread 2's `remove("2")` has shifted `tasks` and is inside
`ids.remove(0)` when thread 1 reads `ids.indexOf("3"): 1`, waits for the read lock, then reads `tasks.get(1)`, task 4.
The agent's `sc` and `jmm` also FAIL with the same results.

**Upstream.** Not found (GitHub issue search for `TaskTable`: no related issue; the agent's Gitee search: one
unrelated 2018 issue). Unchanged on 5.x (`v5-master` 87ec118, `v5-dev` a25dbc6). Fixed by a rewrite on 6.x and 7.x:
`getTask(final String id)` reads a `TripleTable` under the read lock (`v6-dev` f31c63d `TaskTable.java:206-214`,
`v7-dev` 4b96892 `TaskTable.java:152-160`; `getPattern` likewise), not backported.

**Severity: high** — the scheduler's lookup by id returns another id's task (or throws `IndexOutOfBoundsException`
with two tasks, read from the code).

`explanations/F1.md`, `stories/F1.json`: checked against the source and the log; one sentence qualified (the
`IndexOutOfBoundsException` case is read from the code, not run). Story check: 0 problems.

## F2. `CacheableAnnotationAttribute.getValue()` returns `null` to a concurrent first caller

**Source** (`CacheableAnnotationAttribute.java`). Confirmed. Double-checked locking over the volatile fields
`valueInvoked` and `value` (lines 17-18, 46-56), but under the monitor the flag is stored first,
`valueInvoked = true` (line 50), and the value second, `value = ReflectUtil.invoke(annotation, attribute)` (line 51).
A caller that reads the flag at line 47 between the two stores skips the block and returns `value`, still `null`
(line 55). Both fields are volatile: an interleaving, not a memory-model effect.

**Contract.** There is no Javadoc thread-safety promise (class Javadoc: "{@link AnnotationAttribute}的基本实现").
The contract is evident: `AnnotationAttribute.java:9` "表示注解的某个属性，等同于绑定的调用对象的{@link Method}方法" (an
attribute of an annotation, equivalent to the attribute `Method` bound to the annotation object; an annotation
attribute is never `null`), `getValue()` "获取注解属性" (lines 59-66); the class itself implements thread-safe lazy
initialisation (volatile fields, `synchronized`), so concurrent callers are intended; and the library shares the
instances between threads: they live in synthesized annotations cached in `AnnotationUtil`'s static
`L2_SYNTHESIZED_ANNOTATION_CACHE` (`AnnotationUtil.java:63`, used by `getAnnotationAlias`, line 561, and
`getSynthesizedAnnotation`, line 624). The proxy's attribute methods go through
`CacheableSynthesizedAnnotationAttributeProcessor`, whose first read is under `synchronized (valueCaches)` (lines
48-63), but `SynthesizedAnnotation.getAttributeValue(String)` on the same proxy (`SynthesizedAnnotationProxy.java:116`
→ `GenericSynthesizedAnnotation.java:125-128`) calls `getValue()` without that lock. A class with no promise that is
merely used concurrently would be BY-DESIGN; this one is built and used for concurrent access.

**Checker artefacts.** The test calls the attribute method by reflection (`Method.invoke`, a read), with
`-Dsun.reflect.inflationThreshold=2147483647` as `GUIDE-RUN3.md` §6 requires; the race is on the library's own fields
of a per-invocation object. Classic fails, so the memory model plays no part.

**Evidence.** Verifier re-run `verify-logs/FindingCacheableAttributeNullTest.classic.log`: FAIL, `getValue(): dflt ‖
getValue(): null`, post `getValue(): dflt`; trace: thread 1 sets `valueInvoked = true`, invokes the method, switch;
thread 2 reads `valueInvoked → true`, `value → null`.

**Upstream.** Not found (GitHub issue search `CacheableAnnotationAttribute`: 0). Unchanged at `v5-dev` a25dbc6 and on
`v7-dev` 4b96892 (`cn.hutool.v7.core.annotation.attribute.CacheableAnnotationAttribute`, same `getValue`); the class
does not exist on `v6-dev`.

**Severity: high** — `getValue()`, the attribute's value accessor, returns `null`, a value no attribute has.

`explanations/F2.md`, `stories/F2.json`: line numbers and values checked; no change. Story check: 0 problems.

## F3. `CacheableAnnotationAttribute.isValueEquivalentToDefaultValue()` returns `false` for an attribute at its default value

**Source.** Confirmed. The default is cached in two plain fields (lines 20-21). Writer: `defaultValue =
attribute.getDefaultValue();` (line 61) then `defaultValueInvoked = true;` (line 62), no allocation between the two
stores (the allocations of `Method.getDefaultValue()` come before the store at line 61). Reader: plain read of the
flag (line 60), `getValue()`'s volatile reads (lines 47, 55), plain read of `defaultValue` (line 64). Message passing
over plain fields: nothing orders the writer's two stores, and nothing orders the reader's flag read before its
`defaultValue` read (the volatile reads in between are acquires: they order later accesses, not earlier ones).

**Contract.** `AnnotationAttribute.java:68-73`: "该注解属性的值是否等于默认值" (whether the value of this attribute equals
the default value). Thread-safety intent and sharing as in F2. `AliasedAnnotationAttribute.getValue()` uses it on
every read to choose the value (`AliasedAnnotationAttribute.java:23-25`); in `MirroredAnnotationAttribute.getValue()`
(lines 19-37) a wrong `false` can also turn two mirrored attributes into an `Assert.equals` failure.

**Checker artefacts (addendum §B1).** Two threads, so no relayed visibility; no read-back of an own write; no JDK
internal (the racing events are at `CacheableAnnotationAttribute.java:60/64` on the library's fields); no fence. The
reader's shape is §B1.3 (plain reads around volatile reads), but JAM21 does not order it here either (herd below),
and the writer's side alone already allows the outcome. B3: the attribute is created per invocation; the JDK caches
the `@Tag` proxy across invocations, but the scenario only reads it.

**Evidence.** Verifier re-runs: `verify-logs/FindingCacheableAttributeDefaultTest.jmm.log` FAIL, `isDefault(): true ‖
isDefault(): false` after `getValue(): dflt`; graph: `T1:6` reads `defaultValueInvoked = true` from `T0:38`, `T1:12`
reads `defaultValue = null` from the allocation `T0:3` although `T0:37` stored `"dflt"` before `T0:38`.
`verify-logs/FindingCacheableAttributeDefaultTest.classic.log` PASS (5000 invocations); the agent's `sc` PASS with
exploration exhausted (16 invocations). herd (re-run): `herd/CacheableDefaultMp.java.litmus` JAM21 **Sometimes**;
`herd/CacheableDefaultMp.litmus` AArch64 (writer `STR; STR`, reader `LDR; CBZ; LDAR; LDAR; LDR`, which matches
`herd/README.md`: plain `LDR`/`STR`, volatile read `LDAR`) **Sometimes**; `herd/CacheableDefaultMp-writerordered.litmus`
(`DMB ISHST` between the stores) **Sometimes**; new verifier control `herd/CacheableDefaultMp-readerordered.litmus`
(`DMB ISHLD` after the flag read) **Sometimes**; `herd/CacheableDefaultMp.x86-litmus` x86-TSO **Never**. The Arm file
needs no allocation barrier between the stores (none is emitted there) and the writer-ordered control shows that one
would not help.

**Upstream.** As F2: not found; unchanged at `v5-dev` and `v7-dev`.

**Severity: medium** — a query method returns a wrong `false`; the alias and mirror resolution built on it then picks
the wrong value, but that effect is not part of the reproducer. Arm (and compiler reordering) only.

`explanations/F3.md`: one sentence added about the two Arm controls. `stories/F3.json`: checked, no change. Story
check: 0 problems.

## F4. `GroupedMap.size()` (and `Setting.size()`) returns -1 while a `put` runs

**Source** (`sources/cn/hutool/setting/GroupedMap.java`). Confirmed. `size()` recomputes the plain cached field under
the write lock (lines 68-75) but returns `this.size` after `finally` has unlocked (unlock line 77, read line 79);
`put` stores the marker `this.size = -1` under the same lock (line 95). A `put` between lines 77 and 79 makes
`size()` return -1.

**Contract.** Class Javadoc, `GroupedMap.java:16-18`: "基于分组的Map<br> 此对象方法线程安全" (the methods of this
object are thread-safe); `size()`: "总的键值对数" (the total number of key/value pairs, lines 61-65). -1 is not an
approximate count but an internal marker, so the "sizes are approximate" rule (addendum §B4) does not apply.
`Setting.size()` returns it (`Setting.java:269-270`).

**Checker artefacts.** None; classic fails.

**Evidence.** Verifier re-run `verify-logs/FindingGroupedMapSizeTest.classic.log`: FAIL, `size(): -1 ‖ put(3, 1):
null` after `put(2, 1)`, post `size(): 2`; trace: `size()` counts, `writeLock.unlock()` → switch inside
`tryRelease` → thread 2's `put` → `size ➜ -1`. The agent's `sc`/`jmm` FAIL and random `GroupedMapTest.classic` FAIL
agree.

**Upstream.** Not found (GitHub search `GroupedMap`: #586, #1073, #3905, all unrelated). Unchanged at `v5-dev`,
`v6-dev` (`GroupedMap.java:83-96`, return at 95) and `v7-dev` (85-98).

**Severity: medium** — a query method returns an impossible value (-1) for a moment.

The sequential staleness noted by the agent is a different bug (F6) and does not belong in F4: another mechanism (a
missing invalidation, not a read after unlock), another fix, no concurrency needed; F4's scenario has no remove, and
its default specification would replicate the staleness anyway.

`explanations/F4.md`, `stories/F4.json`: checked; no change. Story check: 0 problems.

## F5. `SimpleCache.get(key, supplier)` removes the key's lock while another thread holds it, so after a remove or GC two threads create one key's value

**Source** (`sources/cn/hutool/core/lang/SimpleCache.java`). Confirmed. `get(key, validPredicate, supplier)` (lines
98-125): first check (line 99), per-key lock from `keyLockMap.computeIfAbsent` (line 105), lock (106), double check
(109), supplier (112), `put` (116), `finally`: unlock (119) and `keyLockMap.remove(key)` (120). A thread that got
the lock object from the map before the removal locks it afterwards although it is no longer in the map; the next
caller creates a second lock for the key. With the value gone at both double checks (after `remove`, `clear`, or a GC
of the default `WeakKeyValueConcurrentMap`, lines 45-47), both threads call the supplier and the later `put`
overwrites the value the other thread returned.

**Step order (G1).** The agent's trace cannot be used (G1 drops the body of the middle `get`). The verifier ran the
same scenario through the three-argument entry point, which the two-argument one only delegates to (line 86), leaving
a two-level chain that Lincheck prints completely: `tests/VerifySimpleCacheOrphanLockTraceTest.kt`,
`verify-logs/VerifySimpleCacheOrphanLockTraceTest.classic.log`, FAIL with the same results. The trace shows the
order, which differs from the agent's story: thread 2 creates `ReentrantLock#1` in `computeIfAbsent` and is paused
before locking it; thread 1's first `get` takes `#1` from the map, locks it, creates 1, unlocks and removes `#1`
(`keyLockMap.remove(2): ReentrantLock#1`); `remove(2)` returns 1; thread 1's second `get` creates `ReentrantLock#2`
and locks it; thread 2 locks `#1`, its double check finds nothing, supplier → 2, its `put` waits for the write lock;
thread 1's double check finds nothing, supplier → 3, `put(2, 3)`, returns 3; thread 2's `put` replaces 3
(`rawMap.put(…, 2): 3`), returns 2. `explanations/F5.md` and `stories/F5.json` were rewritten to this order; the
"Observed" sentence (the cache ends holding 2) now refers to this traced run.

**Contract.** No Javadoc promise ("当对象不在缓存中或已经过期返回Func0回调产生的对象", lines 89-97). The maintainer stated the
intent in PR #3392 (looly, 2023-11-20, https://github.com/chinabugotech/hutool/pull/3392): "keyLock获取后，已经加锁，
因此supplier创建对象是线程安全的。或者说，相同的key，不会重复创建对象，这个逻辑应该没有问题。" (once the key lock is taken, creating
the object is thread-safe; the same key never creates its object twice). Code comments: "写的时候每个key一把锁" (line 38),
"每个key单独获取一把锁，降低锁的粒度提高并发能力" (line 104), "双重检查，防止在竞争锁的过程中已经有其它线程写入" (line 108); the sibling
`AbstractCache` fixed "高并发下缓存值被重复覆盖" as a bug (issue IDQGP2, `AbstractCache.java:137-138`), and
`ReentrantCache.java:62` states "这样就保证每个key只创建一个value，且互斥". Concurrent use inside the library:
`JschSessionPool`, a global `enum` singleton used by `JschUtil.getSession`, caches SSH sessions with
`get(key, Session::isConnected, supplier)` (`JschSessionPool.java:49, 64, 80`) and removes them in `close` (line 103).

**Is it a duplicate of a rejected report?** Partly known, not a duplicate. PRs #3391 (to `v5-master`) and #3392 (to
`v5-dev`) by wlmwang, 2023-11-19, both closed unmerged, reported the mechanism: "一个正在被锁定的锁对象，可能会被从keyLockMap中
移除了，这会造成相同key，有多个锁对象的bug" (a lock being locked can be removed from keyLockMap, so one key gets several lock
objects). The maintainer answered that a thread holding the old lock, and a thread arriving later, always find the
first thread's value at the double check, so the supplier is not called twice; he then agreed only for a supplier that
returns `null`, judged it "对于SimpleCache来说问题不大", and announced "6.x修改此类逻辑，加入非null检查" (done: `v6-dev`
`SimpleCache.java:166`, `Assert.notNull(value, …)` in `put`). A removal or GC between the two calls, with non-null
values, was not discussed and refutes the maintainer's argument. The lead should present it as a counterexample to
that argument and expect "minor" as the answer.

**Upstream code.** The removal of the key lock is unchanged on `v5-master` 87ec118 and `v5-dev` a25dbc6
(identical file), `v6-dev` f31c63d (`org.dromara.hutool.core.cache.SimpleCache`, lines 140-151) and `v7-dev` 4b96892
(`cn.hutool.v7.core.cache.SimpleCache`, lines 142-153). `AbstractCache.get(key, isUpdateLastAccess, timeout,
supplier)` (`AbstractCache.java:126-149`) has the same removal, but `ReentrantCache` overrides it with a global lock;
only the deprecated `StampedCache` reaches it.

**Checker artefacts.** None: classic fails; the cache uses a `HashMap` (no GC); locks are created inside the
invocation; the supplier is a named class (the hidden-class warnings of the first version do not occur).

**Evidence.** Verifier re-runs: `verify-logs/FindingSimpleCacheOrphanLockTest.classic.log` FAIL, `get(2): 1,
remove(2): 1, get(2): 3 ‖ get(2): 2` (three supplier calls around one remove; every sequential order gives the last
`get` of thread 1 and thread 2's `get` the same value after the remove); `verify-logs/VerifySimpleCacheOrphanLockTraceTest.classic.log`
FAIL, same results, complete trace (above). The agent's `sc`/`jmm`: TIMEOUT (L26).

**Severity: high** — two overlapping `get(key, supplier)` calls create and return different values for one key and one
is dropped from the cache (in `JschSessionPool`, an SSH session the pool no longer tracks).

## F6. `GroupedMap.size()` and `isEmpty()` (and `Setting`'s) stay stale after `remove` or `clear`, on one thread (verifier-added)

The agent noted it in `RESULT.md` § Notes without a test. **Source.** Only `put` invalidates the cached count
(`this.size = -1`, line 95); `remove(group, key)` (lines 123-135), `clear(group)` (lines 215-227) and the inherited
`LinkedHashMap.clear()` change the pairs without touching it, and `size()` recounts only when it is negative (line
70). `isEmpty()` is `size() == 0` (lines 162-165). `Setting.remove(key)`/`clear()` delegate to `remove`/`clear(group)`
(`Setting.java:684-685`, `703-704`), `Setting.size()`/`isEmpty()` return the cached count (`269-270`, `628-629`), and
`SettingLoader.load` calls the inherited `clear()` (`SettingLoader.java:99`).

**Contract.** `size()`: "总的键值对数" (`GroupedMap.java:61-65`); `isEmpty()`: "是否为空，如果多个分组同时为空，也按照空处理"
(lines 157-161).

**Evidence.** `tests/VerifyGroupedMapStaleSizeTest.kt`, `verify-logs/VerifyGroupedMapStaleSizeTest.classic.log`: the
plain part (no Lincheck, one thread) prints `size()=1` after `remove(g,2)` (pairs left `{}`), after `clear(g)`, and
after `clear()` with `isEmpty()=false` (groups left `[]`); the single-thread Lincheck scenario against a plain map of
the pairs FAILS with `put(2, 1): null, size(): 1, remove(2): 1, size(): 1`.

**Upstream.** Not found; unchanged at `v5-dev`, `v6-dev` (`remove` at line 139 without invalidation) and `v7-dev`
(line 141).

**Severity: medium** — a query method (and `isEmpty()`) keeps returning the old count until the next `put`.

`explanations/F6.md`, `stories/F6.json`: written by the verifier. Story check: 0 problems.

## Tool gaps

### G1. The classic trace drops the events of the middle frames of a folded chain of same-named calls — genuine, new

Re-run of the agent's reproducer `tests/ToolGapRecursiveTraceTest.kt` (`get()` → `get(Int)` → `get(Int, Boolean)`;
the read in the innermost call, the write in the middle one after it returns):
`verify-logs/ToolGapRecursiveTraceTest.classic.log`, FAIL with the lost update `inc(): 0 ‖ inc(): 0` (correct), and
the trace shows `box.get(): 0 [recursive call x 3 times]` with only the read in each thread, no write and no switch.

What Lincheck does wrong: `foldRecursion` (`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/lincheck_trace/
Utils.kt:397-425`) detects a chain of nested calls with the same class and method name (`detectRecursionChain`,
lines 439-458; overloads count) and builds one `RecursionNode` from the head's children (except the next call in the
chain, line 413) and the tail's children (line 421). The children of every call in the middle of the chain are never
visited, so their events — including thread switches — vanish from the report. With two levels there is no middle
call: nothing is dropped, and the printer sorts all lines by event number (`TraceReporter.kt:44`), so the order is
right; that matches the agent's complete two-level log (`out/logs/v1-toolgap-two-levels/`). Three levels is therefore
the smallest reproducer, and the agent's test is it. The verdict and the results are unaffected; only the printed
interleaving is wrong (it cannot produce the printed results). Not in `data/lincheck-issues.json` (L27 is about
reports too, but covers access-mode labels, line numbers and statistics). Met in F5
(`SimpleCache.get(K, Func0)` → `get(K, Predicate, Func0)` → `get(K)`); calling the two-level entry point avoids it
(`VerifySimpleCacheOrphanLockTraceTest`).

### G2. `sc`/`jmm` time out on lock-heavy scenarios — L26, not re-run

The agent's logs show TIMEOUT at 120 s for `FindingSimpleCacheOrphanLockTest`, `TaskTableTest` and `GroupedMapTest`
under `sc` and `jmm`, with no report. Consistent with the open part of L26.

## Runs made by the verifier

Ten `hunt-*` calls (budget 10), no jcstress (F3 is not store buffering; x86-TSO forbids it). Logs in `out/verify-logs/`.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/hutool` (adds `VerifyGroupedMapStaleSizeTest.kt`, `VerifySimpleCacheOrphanLockTraceTest.kt`) | compiled 12 files |
| 2 | `hunt-run … VerifyGroupedMapStaleSizeTest classic 120` | FAIL (F6) |
| 3 | `hunt-run … VerifySimpleCacheOrphanLockTraceTest classic 150` | FAIL (F5, complete trace) |
| 4 | `hunt-run … ToolGapRecursiveTraceTest classic 120` | FAIL, trace incomplete (G1) |
| 5 | `hunt-run … FindingTaskTableGetTaskTest classic 120` | FAIL (F1) |
| 6 | `HUNT_JVM_ARGS=-Dsun.reflect.inflationThreshold=2147483647 hunt-run … FindingCacheableAttributeNullTest classic 120` | FAIL (F2) |
| 7 | same flag, `FindingCacheableAttributeDefaultTest jmm 120` | FAIL (F3) |
| 8 | `hunt-run … FindingGroupedMapSizeTest classic 120` | FAIL (F4) |
| 9 | `hunt-run … FindingSimpleCacheOrphanLockTest classic 150` | FAIL (F5) |
| 10 | same flag as 6, `FindingCacheableAttributeDefaultTest classic 120` | PASS, 5000 invocations (F3) |

Free: `hunt-herd` on the three agent litmus files and the new `herd/CacheableDefaultMp-readerordered.litmus`;
`herd7 -model x86tso-mixed.cat` on `herd/CacheableDefaultMp.x86-litmus`. No run log mentions `VerifyError` or a
failed retransformation.
