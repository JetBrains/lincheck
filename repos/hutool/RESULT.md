# chinabugotech/hutool — cn.hutool:hutool-all:5.8.48 (Maven Central)

The newest release (`maven-metadata.xml`: latest 5.8.48), fetched with `bin/hunt-fetch repos/hutool
cn.hutool:hutool-all:5.8.48` (`fetch-commands.txt`); `hutool-all` is the shaded jar of every module and has no runtime
dependencies. Its release tag `5.8.48` is commit `87ec11862baae72914df703e25939eb44a8a843c`, the commit pinned in the
brief (default branch `v5-master`). Line numbers are those of the sources jar in `sources/`; the four tested classes
are byte-identical to the pinned commit (`TaskTable.java`, `CacheableAnnotationAttribute.java`, `GroupedMap.java`,
`SimpleCache.java` downloaded into `upstream-dl/` and compared). **JDK 17.** No stubs, no copied sources.
The two `CacheableAnnotationAttribute` tests run with
`HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` (the method under test calls `Method.invoke`,
`GUIDE-RUN3.md` §6).

Budget: **17 `hunt-*` calls of 18**: 1 fetch, 4 compiles, 9 `hunt-run-class`, 3 `hunt-run` (classic only). No
jcstress (the relaxed-memory candidate is not store buffering and x86-TSO forbids it); herd7 for F3.

## Scope
`hutool-all` 5.8.48 has 1557 Java source files in 20 modules (`ai`, `aop`, `bloomfilter`, `cache`, `captcha`, `core`,
`cron`, `crypto`, `db`, `dfa`, `extra`, `http`, `json`, `jwt`, `log`, `poi`, `script`, `setting`, `socket`, `system`).
The survey grep of `GUIDE-RUN3.md` §2 matched 142 of them; the top ones are `SegmentLock` (36), `AbstractDb` (22),
`LockUtil` (19), `db.sql.Condition` (17, a false hit: SQL conditions), `MapUtil` (17), `ThreadUtil` (15),
`ExecutorBuilder` (13), `ConverterRegistry` (12), `CollUtil` (12), `SqlBuilder` (11), `ai.core.BaseConfig` (10),
`SafeConcurrentHashMap` (9). Most hits are
utility wrappers that create JDK locks, executors and concurrent maps for the caller. No file uses relaxed accesses
(`lazySet`, `putOrdered*`, `VarHandle`, `Unsafe`, field updaters: no match). I read the classes with their own
coordination: the `cache.impl` caches, `SimpleCache`, the lazy loaders, `Snowflake`, `SegmentLock`, the
reference maps, the cron task table and timing wheel, `GroupedMap`, `Range`, `PooledDataSource`, the annotation
synthesis caches and every `volatile` field and `synchronized` block of the library (the inventory below).

Chosen for testing (4 structures), in the order of `GUIDE-RUN3.md` §2.3:

- **`cn.hutool.core.annotation.CacheableAnnotationAttribute`** — category (c): hand-written double-checked lazy
  initialisation of the attribute value (two volatile fields under `synchronized`) and of the default value (two
  **plain** fields, no lock). Instances live in synthesized annotations, which `AnnotationUtil` shares between threads
  through a static cache.
- **`cn.hutool.cron.TaskTable`** — category (b)/(d): the cron scheduler's registry, three parallel `ArrayList`s behind
  a `ReentrantReadWriteLock`, "任务的添加、移除使用读写锁保证线程安全性" (TaskTable.java:16-19); the lookups by id
  read the lists outside the lock.
- **`cn.hutool.setting.GroupedMap`** — category (d): documented "此对象方法线程安全" (GroupedMap.java:16-18); a
  `ReentrantReadWriteLock` and a cached size field.
- **`cn.hutool.core.lang.SimpleCache`** — category (b)/(c): read-write lock plus one `ReentrantLock` per key for
  get-or-create (`get(key, supplier)`), with a double check; named in the brief.

All four are built directly (a `HashMap` for `SimpleCache` instead of the default weak map, so that no GC is involved;
`null` cron patterns, since `TaskTable` does not look at them; a real `@Tag` annotation for the default-value test and
a hand-written `Annotation` for the value test). `tests/HutoolSupport.kt` holds the helpers and a warm-up that runs
each class once outside the explored executions.

Left out (details in the inventory): the `ReentrantCache` family (`LRUCache`, `FIFOCache`, `TimedCache`,
`WeakCache`), which takes one mutex around every map access; `LFUCache`, whose suspected race is described in the
inventory but not tested (budget of 4 structures); the deprecated `StampedCache`; GC-dependent structures
(`SegmentLock.lazyWeak*`, `WeakConcurrentMap` and the other reference maps); classes that start threads, need a
database or read the wall clock (`TimingWheel`/`SystemTimer`, `Scheduler`, `PooledDataSource`, `SystemClock`,
`SyncFinisher`); static singletons.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| cn.hutool.core.annotation.CacheableAnnotationAttribute | lazy init | value: `volatile` flag + `volatile` value, double-checked under `synchronized`; default value: plain flag + plain field, no lock | tests/FindingCacheableAttributeNullTest.kt, tests/FindingCacheableAttributeDefaultTest.kt |
| cn.hutool.cron.TaskTable | registry | `ReentrantReadWriteLock` over three `ArrayList`s (ids, patterns, tasks) and a plain `size`; `getTask(id)`/`getPattern(id)` call `ids.indexOf` outside the lock | tests/TaskTableTest.kt, tests/FindingTaskTableGetTaskTest.kt |
| cn.hutool.setting.GroupedMap | map | `ReentrantReadWriteLock` over a `LinkedHashMap` of `LinkedHashMap`s; cached plain `size` (-1 = unknown) | tests/GroupedMapTest.kt, tests/FindingGroupedMapSizeTest.kt |
| cn.hutool.core.lang.SimpleCache | cache | `ReentrantReadWriteLock` over the map + one `ReentrantLock` per key in a `SafeConcurrentHashMap`, removed after each use; double check | tests/SimpleCacheTest.kt, tests/FindingSimpleCacheOrphanLockTest.kt |
| cn.hutool.cache.impl.LFUCache | cache | `ReentrantLock` (ReentrantCache) + `AtomicLong accessCount` incremented after the lock is released (ReentrantCache.java:171, CacheObj.java:131) | no: budget (4 structures). Suspected race: a `get` that increments the least-used entry's count after `pruneCache` has read the minimum (LFUCache.java:80) and before it subtracts it from that entry (line 85) leaves the entry above zero, nothing is evicted and `put` exceeds the capacity (AbstractCache.java:97-100) |
| cn.hutool.cache.impl.ReentrantCache (LRUCache, FIFOCache, TimedCache, WeakCache) | cache | one `ReentrantLock` around every map access; `get(key, supplier)` under the same global lock (issue #4022) | no: one mutex around all shared state, correct by reading |
| cn.hutool.cache.impl.StampedCache | cache | `StampedLock` "optimistic read" that validates the stamp before reading the `HashMap`, not after (StampedCache.java:108-115) | no: `@Deprecated` ("Map使用StampedLock可能造成数据不一致…此缓存废弃"), no subclass in the library; a comment accepts dirty reads (line 112) |
| cn.hutool.cache.impl.AbstractCache | cache | `get(key, supplier)` with the same per-key lock removed after use as SimpleCache (AbstractCache.java:130-146) | no: overridden by ReentrantCache; reachable only through the deprecated StampedCache; same mechanism as F5 |
| cn.hutool.cache.impl.CacheObj | counter | `volatile lastAccess`, `AtomicLong accessCount` | no: entry fields, used by the caches above |
| cn.hutool.core.lang.loader.LazyLoader | lazy init | `volatile` field, double-checked under `synchronized` | no: textbook double-checked locking, correct by reading |
| cn.hutool.core.lang.loader.AtomicLoader | lazy init | `AtomicReference.compareAndSet`; documented that `init()` may run more than once | no: correct by reading |
| cn.hutool.core.lang.Snowflake | id generator | `synchronized nextId()` over plain fields | no: whole method synchronized; reads the wall clock |
| cn.hutool.core.thread.lock.SegmentLock | lock | strong: fixed array; lazy: `AtomicReferenceArray` CAS of `WeakReference`s or `ConcurrentHashMap.putIfAbsent` (port of Guava `Striped`) | no: verbatim Guava algorithm; the lazy variants depend on GC |
| cn.hutool.core.map.SafeConcurrentHashMap | map | `ConcurrentHashMap` with a JDK 8 `computeIfAbsent` workaround | no: delegates to `ConcurrentHashMap` on JDK 17 |
| cn.hutool.core.map.ReferenceConcurrentMap (WeakConcurrentMap, SoftConcurrentMap, WeakKeyValueConcurrentMap) | map | `ConcurrentHashMap` of weak/soft references, purged from a `ReferenceQueue` | no: GC-dependent |
| cn.hutool.core.collection.RingIndexUtil | counter | CAS retry loop on a caller's `AtomicInteger`/`AtomicLong` | no: correct by reading |
| cn.hutool.core.lang.Range | other | `ReentrantLock` around `hasNext`/`next`/`reset` ("此类使用…保证线程安全") | no: one lock around all state, correct by reading |
| cn.hutool.core.convert.ConverterRegistry | lazy init | `volatile` map created by double-checked locking | no: correct by reading |
| cn.hutool.core.annotation.CacheableSynthesizedAnnotationAttributeProcessor | cache | unsynchronized `RowKeyTable` read, recompute under `synchronized` | no: a racy miss falls through to the lock; budget |
| cn.hutool.core.annotation.AbstractAnnotationSynthesizer | cache | unsynchronized `HashMap` read, double-checked under `synchronized` (`synthesize`) | no: same pattern as the processor; budget |
| cn.hutool.cron.timingwheel.TimingWheel, TimerTaskList, SystemTimer | scheduler | `synchronized` bucket lists, `AtomicLong` expiration, plain `currentTime`, `DelayQueue`, own boss thread | no: port of Kafka's timing wheel without its read-write lock; needs the timer thread and the wall clock |
| cn.hutool.cron.Scheduler, TaskExecutorManager, TaskLauncherManager, TaskListenerManager | scheduler | `synchronized` lists, thread pools, `CronTimer` thread | no: start threads (their `TaskTable` is tested) |
| cn.hutool.db.ds.pooled.PooledDataSource | pool | `synchronized getConnection()`/`free()` over a `LinkedList`; the public `getConnection(long)` is not synchronized | no: needs a JDBC driver and database |
| cn.hutool.core.thread.SyncFinisher, RecyclableBatchThreadPoolExecutor, SemaphoreRunnable, ExecutorBuilder, GlobalThreadPool | scheduler | `CountDownLatch`, `Semaphore`, thread pools | no: thread pools |
| cn.hutool.core.text.Simhash | other | `StampedLock` read and write locks (no optimistic reads) over `HashMap`s | no: plain lock usage |
| cn.hutool.core.date.SystemClock | counter | `volatile now` updated by a scheduled thread | no: own thread, wall clock |
| cn.hutool.log.GlobalLogFactory, cn.hutool.db.ds.GlobalDSFactory, cn.hutool.core.bean.RecordUtil | lazy init | static `volatile` double-checked locking | no: static singletons |
| cn.hutool.core.lang.Singleton | registry | static `SafeConcurrentHashMap.computeIfAbsent` | no: static; delegates to `ConcurrentHashMap` |
| cn.hutool.core.lang.ObjectId | id generator | static `AtomicInteger` | no: static counter |
| cn.hutool.http.GlobalHeaders, GlobalInterceptor, HttpGlobalConfig | other | `synchronized` setters on static configuration | no: static state |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc`
does not pass. Finding tests: one custom scenario, 5000 invocations (20,000 for `FindingSimpleCacheOrphanLockTest`).
Random tests: 10 scenarios × 1000 invocations, 2 threads × 2 operations, 1 before (3 for `TaskTableTest`), 1 after.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| TaskTableTest | cn.hutool.cron.TaskTable | add, remove, getTask (ids 2..4) | PASS | TIMEOUT | TIMEOUT | NO-FINDING (the random scenarios never removed an earlier id during a lookup of a later one; F1 is found by the custom scenario) |
| FindingTaskTableGetTaskTest | cn.hutool.cron.TaskTable | add(2), add(3), add(4); getTask(3) ‖ remove(2); getTask(4) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingCacheableAttributeNullTest | cn.hutool.core.annotation.CacheableAnnotationAttribute | getValue() ‖ getValue(); getValue() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingCacheableAttributeDefaultTest | cn.hutool.core.annotation.CacheableAnnotationAttribute | getValue(); isDefault() ‖ isDefault(); isDefault() | PASS | PASS | FAIL | BUG-JMM-WEAK (F3) |
| GroupedMapTest | cn.hutool.setting.GroupedMap | put, get, remove, size (group "g", keys 2..3) | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F4) |
| FindingGroupedMapSizeTest | cn.hutool.setting.GroupedMap | put(2, 1); size() ‖ put(3, 1); size() | FAIL | FAIL | FAIL | BUG-SC (F4) |
| SimpleCacheTest | cn.hutool.core.lang.SimpleCache | get(key, supplier), peek, remove (keys 2..3) | PASS | not run | not run | NO-FINDING (two operations per thread cannot reach F5) |
| FindingSimpleCacheOrphanLockTest | cn.hutool.core.lang.SimpleCache | get(2), remove(2), get(2) ‖ get(2) | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F5) |
| ToolGapRecursiveTraceTest | (Lincheck report) | inc() ‖ inc() on a lost-update class | FAIL (expected) | not run | not run | TOOL-GAP (G1) |

`SimpleCacheTest` was run with `hunt-run … classic` only: its finding test had already timed out under both `sc` and
`jmm`, and the two-operation scenarios cannot contain the three-operation pattern of F5.
The `sc` pass of `FindingCacheableAttributeDefaultTest` explored the scenario exhaustively (16 invocations,
"exploration exhausted"); its `classic` pass ran 5000 invocations.

## Findings

### F1. `TaskTable.getTask(id)` returns another id's task while a task is removed — BUG-SC
- Test: `tests/FindingTaskTableGetTaskTest.kt`; logs: `out/logs/FindingTaskTableGetTaskTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* add(2): true, add(3): true, add(4): true | |
  | getTask(3): 4 | remove(2): true |
  | *after:* getTask(4): 4 | |

  Task 3 is in the table before and after the remove; every order gives `getTask(3)` = task 3.
- Explanation: `getTask(String id)` computes `ids.indexOf(id)` with no lock (TaskTable.java:199-205) and then calls
  `getTask(int)`, which takes the read lock only to read `tasks.get(index)` (lines 182-190). `remove` holds the write
  lock while it removes the index from `tasks`, `patterns` and `ids` (lines 134-150). In the classic trace thread 1
  reads `ids.indexOf("3") = 1` while thread 2 is inside `remove` (it has already shifted `tasks`, not yet `ids`),
  waits for the read lock, and then reads `tasks.get(1)` = task 4. With two tasks the same interleaving throws
  `IndexOutOfBoundsException`. `getPattern(String id)` is the same code (lines 251-257). The lookup also reads the
  `ArrayList` concurrently with its modification. Plain interleaving; no reordering needed.
- Contract: class Javadoc, TaskTable.java:16-19: "任务表将ID、表达式、任务一一对应 … 任务的添加、移除使用读写锁保证线程安全性"
  (the table maps each id to its pattern and task one to one; adding and removing tasks use a read-write lock to be
  thread-safe). `Scheduler.getTask(id)`/`getPattern(id)` (Scheduler.java:338-351) expose the lookups next to
  `deschedule(id)` (lines 292-306) on a scheduler whose launcher threads read the table on every tick
  (TaskLauncher.java:29).
- Hardware: not needed (interleaving).
- Upstream: not found (GitHub issue search for `TaskTable getTask`: none; Gitee issue search for `TaskTable`: one
  unrelated 2018 issue about `CronUtil.stop()`); unchanged at the pinned `v5-master` commit.
- Confidence: high.

### F2. `CacheableAnnotationAttribute.getValue()` returns `null` to a concurrent caller — BUG-SC
- Test: `tests/FindingCacheableAttributeNullTest.kt`; logs: `out/logs/FindingCacheableAttributeNullTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | getValue(): dflt | getValue(): null |
  | *after:* getValue(): dflt | |

- Explanation: `getValue()` (CacheableAnnotationAttribute.java:46-56) is double-checked locking over the volatile
  `valueInvoked` and `value` (lines 17-18), but it stores `valueInvoked = true` (line 50) *before*
  `value = ReflectUtil.invoke(annotation, attribute)` (line 51). The classic trace switches right after the reflective
  call returns, before the store: thread 2 reads `valueInvoked == true` (line 47), skips the block and returns `value`,
  still `null` (line 55). Both fields are volatile; this is a plain interleaving.
- Contract: `AnnotationAttribute` "表示注解的某个属性，等同于绑定的调用对象的{@link Method}方法"
  (AnnotationAttribute.java:8-9: represents one attribute of an annotation, equivalent to the attribute `Method` bound to
  the annotation object); `getValue()` "获取注解属性" (lines 59-66). An annotation attribute is never `null`; the
  `volatile` fields and the lock show that concurrent callers are intended. Synthesized annotations holding these
  attributes are shared through `AnnotationUtil`'s static `L2_SYNTHESIZED_ANNOTATION_CACHE` (AnnotationUtil.java:63,
  used by `getAnnotationAlias` and `getSynthesizedAnnotation`, lines 561 and 624). Reach within the library: attribute
  methods of a synthesized proxy go through `CacheableSynthesizedAnnotationAttributeProcessor`, whose first read of
  each attribute is under `synchronized (valueCaches)` (lines 49-62) and so serialized per aggregate;
  `SynthesizedAnnotation.getAttributeValue(String)` on the same proxy (SynthesizedAnnotationProxy.java:116 →
  GenericSynthesizedAnnotation.java:125-128) calls `getValue()` without that lock.
- Hardware: not needed (interleaving).
- Upstream: not found (GitHub and Gitee issue search for `CacheableAnnotationAttribute`: none); unchanged at the
  pinned commit.
- Confidence: high that the class is wrong; medium on how often the library's own paths run two first reads of one
  attribute concurrently (the main proxy path is serialized by the processor's lock).

### F3. `CacheableAnnotationAttribute.isValueEquivalentToDefaultValue()` returns `false` for a default value — BUG-JMM-WEAK
- Test: `tests/FindingCacheableAttributeDefaultTest.kt`; logs:
  `out/logs/FindingCacheableAttributeDefaultTest.{classic,sc,jmm}.log`. Plain-language write-up: `explanations/F3.md`,
  `stories/F3.json`.
- Scenario and results (`jmm` only; `classic` and `sc` pass):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* getValue(): dflt | |
  | isDefault(): true | isDefault(): false |
  | *after:* isDefault(): true | |

  `@Tag` leaves `name()` at its default `"dflt"`, so the method must return `true`. The value is computed in the
  initial part, so the SC race of F2 is excluded.
- Explanation: the default is cached in two plain fields (lines 20-21): `defaultValue = attribute.getDefaultValue();
  defaultValueInvoked = true;` (lines 60-62), and read back as `if (!defaultValueInvoked) …; return
  ObjectUtil.equals(getValue(), defaultValue);` (lines 60, 64). Graph: thread 2's plain read of `defaultValueInvoked`
  (T1:6) reads `true` from thread 1's plain store (T0:38), its volatile reads of `valueInvoked`/`value` read the
  initial part's stores (T0:14, T0:23), and its plain read of `defaultValue` (T1:12) reads the allocation's `null`
  (T0:3) although thread 1 stored `"dflt"` (T0:37) before the flag. Message passing over plain fields: no
  happens-before edge from thread 1's store of `defaultValue` to thread 2's read. Not relayed visibility (two threads)
  and not a JDK internal: the racing accesses are the library's own fields.
- Contract: `AnnotationAttribute.isValueEquivalentToDefaultValue()`: "该注解属性的值是否等于默认值" (whether the value of
  this attribute equals the default value; AnnotationAttribute.java:68-73). `AliasedAnnotationAttribute.getValue()`
  uses it on every read to pick the value (AliasedAnnotationAttribute.java:24), so a wrong `false` returns the linked
  attribute's default instead of the original's value. Thread-safety intent and sharing: as in F2.
- Herd: `herd/CacheableDefaultMp.java.litmus` (JAM21): **Sometimes**; `herd/CacheableDefaultMp.litmus` (AArch64,
  writer `STR; STR`, reader `LDR; CBZ; LDAR; LDAR; LDR`): **Sometimes**; control
  `herd/CacheableDefaultMp-writerordered.litmus` (writer stores ordered by `DMB ISHST`): **Sometimes** (the reader's
  loads alone can reorder); `herd/CacheableDefaultMp.x86-litmus` (x86-TSO, `herd7 -model x86tso-mixed.cat`):
  **Never**. No allocation sits between the two stores (`getDefaultValue()` returns before both), so HotSpot's
  allocation barrier does not order them.
- Hardware: needs store-store or load-load reordering: not observable on x86 (TSO forbids it, as herd confirms);
  allowed on Arm. No jcstress run (not store buffering).
- Upstream: not found; unchanged at the pinned commit.
- Confidence: high that the JMM and the Arm model allow it; medium on observing it on real Arm hardware (needs the
  two `isValueEquivalentToDefaultValue()` calls of one attribute to overlap on its first use).

### F4. `GroupedMap.size()` returns -1 — BUG-SC
- Test: `tests/FindingGroupedMapSizeTest.kt`; logs: `out/logs/FindingGroupedMapSizeTest.{classic,sc,jmm}.log`. The random
  `GroupedMapTest` found it first (`out/logs/GroupedMapTest.classic.log`, minimized to `size(): -1 ‖ put(2, 1): null`
  on an empty map). Plain-language write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* put(2, 1): null | |
  | size(): -1 | put(3, 1): null |
  | *after:* size(): 2 | |

- Explanation: `size()` recomputes the cached plain field `size` under the write lock but returns `this.size` after
  the `finally` block has unlocked (GroupedMap.java:67-80, return at line 79); `put` stores the marker
  `this.size = -1` under the same lock (line 95). The classic trace: thread 1 counts 1 pair, unlocks (line 77), thread 2
  runs its whole `put`, thread 1 reads -1 at line 79. Plain interleaving.
- Contract: class Javadoc, GroupedMap.java:16-18: "基于分组的Map<br> 此对象方法线程安全" (a grouped map; the methods of
  this object are thread-safe); `size()`: "总的键值对数" (the total number of key/value pairs, lines 61-65).
  `Setting.size()` returns it (Setting.java:269-270) while `autoLoad(true)` reloads the file through `put` on a watcher
  thread (SettingLoader.java:135).
- Hardware: not needed (interleaving).
- Upstream: not found (GitHub: only PR #586, unrelated, about `@Override` on `size()`; Gitee: one 2018 issue about `keySet()`); unchanged at the
  pinned commit.
- Confidence: high.

### F5. `SimpleCache.get(key, supplier)` lets two threads create the value of one key — BUG-SC
- Test: `tests/FindingSimpleCacheOrphanLockTest.kt`; logs: `out/logs/FindingSimpleCacheOrphanLockTest.{classic,sc,jmm}.log`
  (`sc`, `jmm`: TIMEOUT). The first version, with a lambda supplier, failed `classic` with the same results
  (`out/logs/v1-lambda-supplier/`). Plain-language write-up: `explanations/F5.md`, `stories/F5.json`.
- Scenario and results (`classic`; the supplier returns 1, 2, 3, … from an `AtomicInteger`):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(2): 1 | get(2): 2 |
  | remove(2): 1 | |
  | get(2): 3 | |

  Three supplier calls around one `remove`: in any order at most two calls happen, and the later of the two
  post-remove `get`s returns the earlier one's value.
- Explanation: `get(key, validPredicate, supplier)` (SimpleCache.java:98-125) takes a per-key lock from
  `keyLockMap.computeIfAbsent(key, k -> new ReentrantLock())` (line 105), double-checks under it (line 109), calls the
  supplier and `put`s (lines 112-116), and in `finally` unlocks and **removes the lock from the map** (lines 119-120).
  A thread already queued on that lock acquires it afterwards while it is no longer in the map, and the next caller
  creates a second lock for the same key. Two threads then hold "the" key lock at once; when the value is absent for
  both double checks (after a `remove`, or after a GC with the default weak map, lines 45-47), both call the supplier,
  and the later `put` overwrites the earlier value that the other thread returned. The order of steps in
  `explanations/F5.md` is derived from the code and the results: Lincheck's printed trace of this failure omits the
  events after the inner `get(key)` call (G1), so it shows a sequential order that cannot give these results.
- Contract: code comments only: "每个key单独获取一把锁，降低锁的粒度提高并发能力" (one lock per key, line 104) and
  "双重检查，防止在竞争锁的过程中已经有其它线程写入" (double check, so that a value another thread wrote while we competed
  for the lock is kept, line 108); the Javadoc says only "当对象不在缓存中或已经过期返回Func0回调产生的对象" (returns the
  object made by the callback when it is not in the cache, lines 89-97). The same author's `ReentrantCache` states the
  intent: "这样就保证每个key只创建一个value，且互斥" (ReentrantCache.java:62), and `AbstractCache` calls repeated overwriting
  of cached values under concurrency a bug it fixed (issue IDQGP2, AbstractCache.java:137-138). In-library user:
  `JschSessionPool` (JschSessionPool.java:26, 49, 64, 80, 103) caches SSH sessions with this method and replaces
  disconnected ones; a duplicate opens a second session that the pool no longer tracks.
- Hardware: not needed (interleaving).
- Upstream: known in part. PR #3391/#3392 (2023-11, closed unmerged) described the two-locks-for-one-key mechanism;
  the maintainer answered that the double check prevents a second supplier call unless the supplier returns `null`,
  agreed for the `null` case ("6.x修改此类逻辑，加入非null检查") and judged it "问题不大" for SimpleCache. The case shown
  here (non-null values, a removal or GC between the calls) was not discussed. Unchanged at the pinned commit.
- Confidence: high that the behaviour is real; medium that the maintainers treat it as a contract violation (no
  Javadoc promise; the comments and the sibling class state the intent).

## Tool gaps and limitations met
- **G1 (new, report): the classic trace drops the events of a folded chain of same-named calls.** Lincheck folds nested
  calls of methods with the same name into one line ("`[recursive call x 3 times]`"). When the innermost call has
  events, the trace shows them and then nothing of what the outer frames do after it returns, including the thread
  switches; the printed interleaving then does not produce the printed results. Met with `SimpleCache.get(key,
  supplier)` → `get(key, null, supplier)` → `get(key)` (`out/logs/FindingSimpleCacheOrphanLockTest.classic.log`: each
  `get` shows only the first locked map read, then its result; no switch anywhere). Reproducer
  `tests/ToolGapRecursiveTraceTest.kt` (`get()` → `get(Int)` → `get(Int, Boolean)` reads a field, the middle frame
  writes it after the inner call returns): the results are the lost update `inc(): 0 ‖ inc(): 0`, the trace shows both
  reads and neither write nor any switch (`out/logs/ToolGapRecursiveTraceTest.classic.log`). A first version with two
  levels and an innermost call without events printed a complete trace (`out/logs/v1-toolgap-two-levels/`). The
  failure verdict and the results are unaffected; only the trace is incomplete.
- **Lock-heavy scenarios time out under `sc`/`jmm`** (L26, partly fixed): `FindingSimpleCacheOrphanLockTest`
  (read-write lock + per-key `ReentrantLock` + `ConcurrentHashMap`, 4 operations) and the random `TaskTableTest` and
  `GroupedMapTest` (TIMEOUT in their first or second scenario, 120 s). The smaller custom scenarios of F1 and F4 finish
  (25-50 s).
- Warnings `Failed to get object field offset for field arg$1` appear when code under test touches the hidden class of a
  capturing `invokedynamic` lambda (the first `SimpleCache` finding test, `TaskTableTest.jmm`); they did not change any
  verdict (the named-class supplier gives the same `classic` failure).

## Notes
- `TaskTableTest` and `SimpleCacheTest` (random) are weak passes: their scenarios do not contain the patterns of F1 and
  F5; the custom finding tests do.
- Not tested, for the record (read only): `LFUCache` (see inventory) and `GroupedMap`'s other methods:
  `remove(group, key)` and the inherited `clear()` never reset the cached size, so `size()` stays stale even
  sequentially (GroupedMap.java:124-136), and `SettingLoader.load` calls the inherited, unlocked `LinkedHashMap.clear()`
  (SettingLoader.java:99). The default-spec tests reproduce the sequential staleness on both sides, so it does not
  affect F4.
- `upstream-dl/` holds the four tested files of the pinned commit (not committed).
