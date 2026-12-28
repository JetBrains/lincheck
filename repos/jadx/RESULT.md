# skylot/jadx — io.github.skylot:jadx-core:1.5.6, io.github.skylot:jadx-gui:1.5.6

## Scope
JDK 17. Published artifacts of the newest release, 1.5.6 (tag `v1.5.6`, commit
`28ff15e4ae69950aebea110a13e5ab895d234dfc`, released 2026-07-10): `jadx-core` with its Maven dependencies
(`jadx-input-api`, `jadx-zip`, `gson`, `slf4j-api`), and the `jadx-gui` jar without its dependencies (only
`BufferCodeCache` is used from it, and it needs nothing outside jadx-core). The survey read the production sources of
the pinned commit `58ac0c97580c775dadfd21f2af844cf5659dc540` (sparse clone of every `src/main` tree: jadx-core,
jadx-gui, jadx-cli, jadx-commons, jadx-plugins, jadx-plugins-tools; 1,304 Java/Kotlin files). Every tested class is
byte-for-byte the same in the 1.5.6 sources jar and at the pinned commit (`InfoStorage`, `ClassInfo`, `AttrNode`,
`AttributeStorage`, `EmptyAttrStorage`, `InsnNode`, `InMemoryCodeCache`, `BufferCodeCache`, also `TaskExecutor` and
`CodeStringCache`); line numbers below are those of the 1.5.6 sources (`sources/`). 17 of the 18 `hunt-*` calls used
(three of them failed fetches, see Notes).

Survey: the grep of `GUIDE-RUN3.md` §2 with `Condition` replaced by `newCondition|\.await\(` and `notify` by
`notify\(|notifyAll` (a decompiler is full of `IfCondition`, `ConditionGen` and of code that *generates* `synchronized`
blocks), plus `ExecutorService|ThreadLocal`. jadx is a desktop application around a decompiler library. There is no
relaxed access mode anywhere (`lazySet`, `setRelease`, `VarHandle`, `Unsafe`, field updaters: none). Its concurrency is
parallel decompilation: `TaskExecutor` runs batches of classes on a thread pool, each class is processed under its own
lock (`ProcessClass.java:53`, `synchronized (cls.getClassInfo())`), and everything the classes share — the
`ClassInfo`/`MethodInfo` caches, the attributes of nodes that one class writes on another class's methods and fields,
the code cache — is protected piecemeal: a `synchronized` write next to an unsynchronized read, or a concurrent
collection inside a check-then-act. jadx-gui adds background tasks (rename refresh, search, unload) that run beside the
decompilation threads. The classes with their own coordination logic are listed in the inventory. Three were tested
at the class level, plus the field-publication side of a fourth:

- `jadx.core.dex.info.InfoStorage` through `ClassInfo.fromType` (jadx-core): the cache that keeps one `ClassInfo` per
  class type ("core: refactor info classes for store only one instance", commit `7844e554aa`). `getCls` reads a
  `HashMap` without the lock, `putCls` is `synchronized` and returns the instance registered first. Built on a
  fresh `RootNode(JadxArgs())` per invocation.
- `jadx.gui.cache.code.disk.BufferCodeCache` (jadx-gui): the in-memory buffer (`ConcurrentHashMap` +
  `ConcurrentLinkedDeque`) in front of the disk code cache; it is jadx-gui's default code cache
  (`JadxSettingsData.java:93` `codeCacheMode = CodeCacheMode.DISK` → `JadxWrapper.java:144`
  `setCodeCache(buildBufferedDiskCache(root))`, lines 152–153 `new BufferCodeCache(diskCache)`). The back cache is
  jadx-core's `InMemoryCodeCache` standing in for `DiskCodeCache` (files and its own thread pool); like the disk cache
  of a reopened project it holds the code of class 2 from an earlier session.
- `jadx.core.dex.attributes.AttrNode` (jadx-core), the base class of every jadx node (classes, methods, fields,
  instructions): it creates its `AttributeStorage` lazily (`initStorage`) and drops it when it becomes empty
  (`unloadIfEmpty`), both on a plain field without a lock. Tested through `InsnNode`, the node class with the least
  setup, which inherits these methods unchanged.
- `jadx.core.dex.attributes.AttributeStorage`: attribute-map writes are `synchronized` since the fix of issue #2001
  (commit `95c07a4e76`, "fix: synchronize attributes map writes"), reads are not. Tested for the publication of its map
  (custom scenario, relaxed memory only).

Left out (details in the inventory): `ClassNode`, `ProcessClass`, `JavaClass` and `JadxDecompiler` (the brief's
starting points) need a `RootNode` with loaded class data, and every operation on them runs the whole decompiler
pipeline (up to 55 passes, 11 more for a class's pre-decompile stage) — far beyond what a model checker can
explore; their locking is per class and simple. `TaskExecutor` always creates its own thread pools (`Executors.newFixedThreadPool` in `execute()` and `runStages()`)
with no way to inject an executor, and the checker cannot run thread pools; a relaxed-memory weakness found by reading
is described under Notes. `InMemoryCodeCache` is a `ConcurrentHashMap` with single-call operations. `CodeStringCache`
has the same get-miss-then-put pattern as `BufferCodeCache` but starts an RxJava debounce timer in its constructor.
`DiskCodeCache` writes files from its own thread pool. The other jadx-gui classes are Swing, file-watcher or
thread-pool code. `ConstStorage` needs `ClassNode`/`FieldNode` instances of a loaded `RootNode`.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `jadx.core.dex.info.InfoStorage` (+ `ClassInfo.fromType`) | cache | unsynchronized `HashMap.get` + `synchronized` `HashMap.put` that returns the previous instance | `tests/ClassInfoCacheTest.kt`, `tests/FindingClassInfoDuplicateTest.kt`, `tests/ClassInfoPublishTest.kt` |
| `jadx.core.dex.info.MethodInfo` / `FieldInfo` (InfoStorage `putMethod`, `getField`, `getByUniqId`) | cache | get-then-put entirely under the map's monitor | no: correct by reading (the same storage as above, done right) |
| `jadx.core.dex.info.PackageInfo` (`fromFullPkg`, `fromShortName`) | cache | `static synchronized` (class monitor) over the plain `packages` map of InfoStorage | no: every access under one monitor |
| `jadx.core.dex.attributes.AttrNode` | lazy init | plain `storage` field: lazy creation (`initStorage`) and drop (`unloadIfEmpty`) without a lock | `tests/AttrNodeTest.kt`, `tests/FindingAttrNodeLostAttrTest.kt`, `tests/FindingAttrNodeUnloadIfEmptyTest.kt` |
| `jadx.core.dex.attributes.AttributeStorage` | map | `synchronized (this)` map writes, unsynchronized reads, plain `IdentityHashMap` field, plain `EnumSet` flags | `tests/AttributeStoragePublishTest.kt` (also exercised by the AttrNode tests) |
| `jadx.core.dex.nodes.ClassNode` | state machine | `volatile` state, `synchronized` decompile, `synchronized (clsInfo)` unload, static `DECOMPILE_WITH_MODE_SYNC` | no: needs a loaded `RootNode`; each operation runs the whole decompiler pipeline |
| `jadx.core.ProcessClass` | lock | `synchronized (cls.getClassInfo())` per class, `synchronized (modesMap)` | no: same (whole pipeline) |
| `jadx.api.JavaClass` | lazy init | `synchronized` load/reload, plain `listsLoaded` written by unsynchronized `unload()` | no: needs a decompiled `ClassNode` |
| `jadx.api.JadxDecompiler` | registry, lazy init | `synchronized` `getClasses`/`getResources`/`convert*Node` | no: needs loaded input; every access under the decompiler's monitor |
| `jadx.core.utils.tasks.TaskExecutor` | scheduler | `AtomicBoolean`/`AtomicInteger` flags, `synchronized (executorSync)`, plain `executor`, `terminateError`, `tasksCount` | no: creates its own thread pools, not injectable (see Notes) |
| `jadx.api.impl.InMemoryCodeCache` | cache | `ConcurrentHashMap` | no: delegates to a JDK concurrent map (used as the back cache in the BufferCodeCache tests) |
| `jadx.api.usage.impl.InMemoryUsageInfoCache` | cache | two plain fields (`data`, `rootNodeHash`) | no: set once per project load |
| `jadx.core.dex.info.ConstStorage` | map | `ConcurrentHashMap` values + plain `HashSet` duplicates + plain `HashMap` per class | no: needs `ClassNode`/`FieldNode` of a loaded `RootNode` |
| `jadx.core.utils.ErrorsCounter` | counter | `synchronized` add, plain count reads | no: statistics |
| `jadx.core.dex.nodes.FieldNode` (`addUseIn`) | registry | `synchronized` method over a plain list | no: one monitor |
| `jadx.core.plugins.events.JadxEventsManager` | event bus | `synchronized` `IdentityHashMap` of listeners, single-thread executor for delivery | no: every access under one monitor; delivery on its own thread |
| `jadx.core.xmlgen.BinaryXMLParser`, `jadx.plugins.input.aab.parsers.ResTableProtoParser` / `ResXmlProtoParser` | other (parser) | whole `parse` method `synchronized` | no: one monitor, file parsing |
| `jadx.api.ResourcesLoader` (`loadBinaryXmlParser`), `RootNode` (`initManifestAttributes`) | lazy init | `synchronized` method | no: correct by reading |
| `jadx.zip.parser.JadxZipParser` | other (I/O) | `synchronized` stream access | no: file I/O |
| `jadx.plugins.input.dex.DexFileLoader` | id generator | `static synchronized` counter | no: static state |
| `jadx.plugins.tools.JadxPluginsList` | cache | `synchronized` + `AtomicReference`, network fetch | no: network |
| `jadx.gui.cache.code.disk.BufferCodeCache` | cache | `ConcurrentHashMap` + `ConcurrentLinkedDeque` (FIFO of 20) in front of a back cache | `tests/BufferCodeCacheTest.kt`, `tests/FindingBufferCodeCacheResurrectTest.kt`, `tests/FindingBufferCodeCacheStaleTest.kt` |
| `jadx.gui.cache.code.CodeStringCache` | cache | `ConcurrentHashMap` over a back cache, RxJava `debounce` | no: constructor starts an RxJava timer (computation-scheduler threads); same get-miss-then-put pattern as BufferCodeCache |
| `jadx.gui.cache.code.disk.DiskCodeCache` | cache | per-class `CacheData` flags + own write thread pool + files | no: files and its own thread pool |
| `jadx.gui.jobs.BackgroundExecutor`, `InternalTask`, `ProgressUpdater` | scheduler | `synchronized`, `ConcurrentHashMap`, `AtomicLong`, `DelayQueue`, own threads | no: thread pools, timers, Swing |
| `jadx.gui.search.SearchTask` | future | `synchronized` + `Future`, `AtomicInteger` result count | no: runs on the background executor's thread pool |
| `jadx.gui.treemodel.JClass`, `JResource` | lazy init | `synchronized`, `volatile loaded` | no: Swing tree nodes over a decompiler |
| `jadx.gui.utils.JNodeCache` | cache | `ConcurrentHashMap` get-then-put | no: needs GUI node objects; a lost race rebuilds an equivalent node |
| `jadx.gui.utils.ObjectPool` | pool | `ConcurrentLinkedQueue` of `WeakReference` | no: depends on the garbage collector |
| `jadx.gui.utils.cache.ValueCache`, `jadx.gui.logs.LogCollector` | cache, listeners | `synchronized` methods | no: one monitor each |
| `jadx.gui.utils.fileswatcher.LiveReloadWorker` / `FilesWatcher`, `jadx.gui.cache.manager.CacheManager` | scheduler, registry | `synchronized`, `volatile`, `WatchService` thread, files | no: file system |
| `jadx.gui.JadxWrapper` | lazy init | `volatile` decompiler + static `DECOMPILER_UPDATE_SYNC` | no: needs an open project |

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after; `ClassInfoCacheTest` 6 scenarios × 500 invocations
(a `RootNode` is built per invocation), the others 8 × 1000. Custom-scenario tests: one scenario, up to 10,000
invocations. Checker timeout 120 s. `hunt-run-class` runs `jmm`, then `sc` if `jmm` fails, then `classic` if `sc`
fails; `classic` was run on its own (`hunt-run … classic`) for the two `jmm`-only tests.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ClassInfoCacheTest | jadx.core.dex.info.InfoStorage (via ClassInfo.fromType) | same (two lookups, identity), name (full name) | FAIL | FAIL | FAIL | BUG-SC (F1); the `jmm` run shows F5 |
| FindingClassInfoDuplicateTest | jadx.core.dex.info.InfoStorage | same(2) ‖ same(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ClassInfoPublishTest | jadx.core.dex.info.InfoStorage | name(2) ‖ name(2) | PASS | PASS | FAIL | JMM-SPEC-ONLY (F5) |
| BufferCodeCacheTest | jadx.gui.cache.code.disk.BufferCodeCache | add, get, remove, contains | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingBufferCodeCacheResurrectTest | jadx.gui.cache.code.disk.BufferCodeCache | get(2) ‖ remove(2); get(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingBufferCodeCacheStaleTest | jadx.gui.cache.code.disk.BufferCodeCache | get(2) ‖ add(2, 1); get(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| AttrNodeTest | jadx.core.dex.attributes.AttrNode | add, remove, has (attributes) | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingAttrNodeLostAttrTest | jadx.core.dex.attributes.AttrNode | add(2) ‖ add(3); has(2), has(3) | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingAttrNodeUnloadIfEmptyTest | jadx.core.dex.attributes.AttrNode | add(2); remove(2) ‖ add(3); has(3) | FAIL | FAIL | FAIL | BUG-SC (F3) |
| AttributeStoragePublishTest | jadx.core.dex.attributes.AttributeStorage | (node with a flag); add() ‖ has() | PASS | PASS | FAIL | BUG-JMM-WEAK (F4) |

## Findings

### F1. `ClassInfo.fromType` hands out two different `ClassInfo` instances for one class type — BUG-SC
- Test: `tests/FindingClassInfoDuplicateTest.kt`; logs: `out/logs/FindingClassInfoDuplicateTest.{classic,sc,jmm}.log`.
  The random test `ClassInfoCacheTest` found the same (`same(2): true ‖ same(2): false`, `sc` and `classic` logs).
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers; `same(c)` calls `ClassInfo.fromName(root, "C2")` twice and returns
  whether both calls returned the same object):

  | Thread 1 | Thread 2 |
  |---|---|
  | same(2): true | same(2): false |

  Sequentially every lookup of a type returns the one cached instance, so `same` is always `true`.
- Explanation: `ClassInfo.fromType` (`ClassInfo.java:31-40`) looks the type up with `InfoStorage.getCls`, a plain
  `HashMap.get` without the lock (`InfoStorage.java:21-23`); on a miss it builds a `ClassInfo` (line 38) and registers
  it with `putCls` (lines 25-30): `ClassInfo prev = classes.put(cls.getType(), cls); return prev == null ? cls : prev;`.
  `put` replaces the registered instance, so `putCls` returns the first instance to its caller but leaves the second
  one in the map. In the classic trace thread 2 misses (line 33), thread 1 runs its whole `same(2)` (miss, builds
  `ClassInfo#1`, registers it, finds it again), then thread 2 builds `ClassInfo#2`; `putCls` returns `#1` and stores
  `#2`, and thread 2's second lookup returns `#2`. From then on every lookup returns `#2`, while the callers that
  were already holding `#1` keep it. The sibling methods do it right: `putMethod` (lines 44-53) and `getField`
  (lines 55-64) check and insert under the monitor and keep the first instance. A second way into the same state, by
  reading (not tested): `getCls` reads the map while another thread's `putCls` resizes it, and `HashMap.resize`
  publishes the new, still empty table before it moves the entries; the lookup then misses a type that has long been
  registered, and `putCls` replaces that type's canonical instance — the one the `ClassNode` holds — with a fresh one.
- Contract: no Javadoc. The invariant is one instance per type: commit `7844e554aa` "core: refactor info classes for
  store only one instance"; the comment `// use only one MethodInfo instance` (`InfoStorage.java:14`); `putCls`'s own
  return value (`prev == null ? cls : prev`). Commit `459d133b5d` (2017) shows why it matters: renames are stored on the
  `ClassInfo` object (`changeShortName`/`changePkg` set its `alias`), and "renamed classes/methods referenced in a
  different dex file would not be renamed properly" when a reference held a different instance. `ClassInfo.fromType`
  runs concurrently during parallel decompilation (instruction decoding of classes processed by different threads).
- Hardware: not needed; an ordinary interleaving.
- Upstream: not found (searched issues for `InfoStorage`, `putCls`; the code is unchanged on master at
  `58ac0c97`). Issue #868 was a different `InfoStorage` failure (method info already added).
- Confidence: high that the behaviour is real. Medium for the impact: equality of `ClassInfo` is by type
  (`ClassInfo.java:304-317`), so maps keyed by `ClassInfo` are not affected; an alias set on one instance is not seen
  through the other.

### F2. `BufferCodeCache` serves code that a completed `remove` dropped, or an older version after `add` — BUG-SC
- Tests: `tests/FindingBufferCodeCacheResurrectTest.kt`, `tests/FindingBufferCodeCacheStaleTest.kt`; logs:
  `out/logs/FindingBufferCodeCacheResurrectTest.*.log`, `out/logs/FindingBufferCodeCacheStaleTest.*.log`. The random
  test `BufferCodeCacheTest` found the `remove` case (all three checkers). Write-up: `explanations/F2.md`,
  `stories/F2.json`.
- Scenarios and results (all three checkers; class 2 is in the back cache as `v0`, the front buffer is empty):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(2): v0 | remove(2): void |
  | *after:* get(2): v0 | |

  | Thread 1 | Thread 2 |
  |---|---|
  | get(2): v0 | add(2, 1): void |
  | *after:* get(2): v0 | |

  After a `remove` the next `get` must return `ICodeInfo.EMPTY` ("" here) whichever order the two calls take; after
  an `add` of `v1` it must return `v1`.
- Explanation: `get` (`BufferCodeCache.java:51-61`) misses the front map (line 52), reads the back cache (line 56) and
  copies what it read into the front map with `addInternal` (line 58 → `cache.put`, line 28). It does not check that
  the value is still current when it copies it. `remove` (lines 73-76) clears the front map and then the back cache;
  `add` (lines 45-48) writes both. A `remove` or `add` that runs between lines 56 and 58 is undone in the front map: the
  old code stays there and every later `get` returns it from line 52-54, until 20 other classes push it out of the
  FIFO (lines 29-33). The classic traces switch exactly there (inside `remove`'s back-cache removal, and inside
  `cache.put` of `addInternal` while `add` runs).
  In jadx-gui the `remove` case is reachable from jadx's own code: `ClassNode.unloadFromCache()` (`ClassNode.java:373-379`,
  called by `unloadCode()`, line 356) takes no lock, while `ClassNode.decompile(true)` (lines 381-391, `synchronized`
  on the node) calls `codeCache.get`. The rename refresh unloads classes in a background task (`RenameService`
  `refreshClasses` → `JClass.unload` → `JavaClass.unload` → `ClassNode.unloadCode`, `JavaClass.java:89-92`) while
  other threads decompile. With the real back cache, `DiskCodeCache.get` reads a file between lines 56 and 58, which
  makes the window long. The `add` case needs a reader outside the node's monitor, such as the public
  `ClassNode.getCodeFromCache()` (lines 448-451, unsynchronized), because `add` happens in `decompile(false)` under the
  same monitor as `decompile(true)`.
- Contract: no Javadoc on `ICodeCache`. Evident: a cache must not return an entry after its `remove` completed
  (`unloadFromCache()` exists so that the next `decompile()` regenerates the code); `BufferCodeCache` is built from
  concurrent collections for use by the decompilation threads and is jadx-gui's default code cache.
- Hardware: not needed; an ordinary interleaving.
- Upstream: not found (issue search for `BufferCodeCache`, "code cache"; unchanged on master). `CodeStringCache.getCode`
  (`CodeStringCache.java:50-61`, `DISK_WITH_CACHE` mode) has the same get-miss-then-put shape for code strings (by
  reading, not tested).
- Confidence: high that the behaviour is real; medium for the contract (no documentation).

### F3. Attributes added to a jadx node at the same time are lost — BUG-SC
- Tests: `tests/FindingAttrNodeLostAttrTest.kt`, `tests/FindingAttrNodeUnloadIfEmptyTest.kt`; logs:
  `out/logs/FindingAttrNodeLostAttrTest.*.log`, `out/logs/FindingAttrNodeUnloadIfEmptyTest.*.log`. The random test
  `AttrNodeTest` found the first one under `sc` and `classic`. Write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenarios and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(2): void | add(3): void |
  | *after:* has(2): false | |
  | *after:* has(3): true | |

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* add(2): void | |
  | remove(2): void | add(3): void |
  | *after:* has(3): false | |

  `add(a)` is `node.addAttr(new TestAttr(type a))`, `remove(a)` is `node.remove(type a)`, `has(a)` is
  `node.contains(type a)`. Two different attribute types; every sequential order keeps attribute 3 (and 2 in the first
  scenario).
- Explanation: `AttrNode.initStorage` (`AttrNode.java:81-88`) reads the plain field `storage`; if it is the shared
  empty storage, it creates a new `AttributeStorage` and stores it (lines 84-85). Two threads that add the first
  attributes of a node both create a storage; the second store overwrites the first, with the other thread's attribute
  in it (classic trace: thread 2 creates `AttributeStorage#1`, thread 1 runs its whole `add(2)`, thread 2 stores `#1`).
  `remove` (lines 128-131) removes from the storage and calls `unloadIfEmpty` (lines 90-94), which replaces an empty
  storage by the shared empty one; a thread that took the old storage from `initStorage` adds its attribute to it
  after the check (classic trace: thread 2's `add(3)` holds the storage, thread 1's whole `remove(2)` empties it and
  detaches it, thread 2 adds 3 to the detached storage). The `synchronized` block in
  `AttributeStorage.writeAttributes` (`AttributeStorage.java:141-151`) guards only the map inside one storage, not the
  choice of the storage. Under `jmm` the random test also shows `add(2)` throwing `UnsupportedOperationException`:
  the second thread takes the new storage through the plain `storage` field, reads its `attributes` field as `null`
  (line 143) and then as `EMPTY_ATTRIBUTES` (line 146) and calls `put` on `Collections.emptyMap()`. That variant is a
  publication of a constructor's stores; `AttributeStorage` has a final field (`flags`, line 44), so HotSpot orders
  the constructor's stores before the publication (the shape of F5): `JMM-SPEC-ONLY`, not counted separately.
- Contract: no Javadoc on `AttrNode`/`AttributeStorage`. Concurrent attribute writes are anticipated by the code: the
  writes were made `synchronized` to fix issue #2001 (a jadx-gui crash, NPE in `AttributeStorage.unloadAttributes`
  while a background unload raced with another thread's attribute writes; commit `95c07a4e76`). jadx writes
  attributes on nodes of other classes from the decompilation threads, outside those classes' locks, e.g.
  `InsnGen.java:224` (`fieldNode.add(AFlag.DONT_GENERATE)` on a field of another, anonymous class during code
  generation) and `OverrideMethodVisitor.java:218, 232` (flags and `MethodOverrideAttr` on the related methods of
  super- and subclasses, re-run per class by `ProcessClass` for unloaded classes).
- Hardware: not needed; an ordinary interleaving.
- Upstream: not found (searched `initStorage`, `unloadIfEmpty`, `AttributeStorage`; #2001 and #2433 are the
  related, fixed issues). Open issue #1089 "[core] Non-deterministic results in many aspects" may or may not be
  related; not checked further.
- Confidence: high that the behaviour is real; medium-low for the contract (thread safety is implied by the #2001
  fix, never documented).

### F4. A reader of a node's attributes throws `NullPointerException` while another thread adds the first attribute — BUG-JMM-WEAK
- Test: `tests/AttributeStoragePublishTest.kt`; logs: `out/logs/AttributeStoragePublishTest.{jmm,sc,classic}.log`.
  Write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (`jmm` FAIL, `sc` PASS, `classic` PASS). The node already has a flag, so its storage exists and
  only its attribute map is new:

  | Thread 1 | Thread 2 |
  |---|---|
  | add(): void | has(): NullPointerException |

  `NullPointerException: Cannot read the array length because "tab" is null` at
  `IdentityHashMap.containsKey(IdentityHashMap.java:356)` ← `AttributeStorage.contains(AttributeStorage.java:94)` ←
  `AttrNode.contains(AttrNode.java:103)`. Under sequential consistency `has()` returns `true` or `false`.
- Explanation: the first attribute of a storage makes `writeAttributes` replace `EMPTY_ATTRIBUTES` by
  `new IdentityHashMap<>(2)` and store it into the plain field `attributes` (`AttributeStorage.java:143-144`), inside
  `synchronized (this)`. `contains` (line 94) and `get` (line 99) read `attributes` and the map without the monitor.
  In the graph, thread 2 reads `attributes` = the new map (T1:10, rf T0:97, the plain write at line 144) and then the
  map's `table` = `null` (T1:12, rf T0:94, the allocation), although thread 1 wrote `table` (T0:96,
  `IdentityHashMap.init`, line 259) before line 144. Message passing through two plain stores and two plain loads;
  the reader's loads are address-dependent, so the outcome needs the writer's two stores to become visible out of
  order.
- Model: `herd/AttributeStoragePublish.java.litmus` JAM21 Sometimes. `herd/AttributeStoragePublish.litmus` (AArch64, the
  stores as C1/C2 emit them: the allocation barriers come before both stores, `IdentityHashMap` has no final field so
  no constructor-exit barrier) Sometimes. `herd/AttributeStoragePublish-interpreter.litmus` Never: the template
  interpreter issues `DMB ISHST` at the `return` of every void method, so only JIT-compiled `writeAttributes` (a hot
  method in jadx) can show it.
- Contract: as F3 — none documented; concurrent attribute access is anticipated by the #2001 fix, whose crash was the
  same kind of failure (an NPE inside an attribute map touched by two threads).
- Hardware: not reproducible on x86 (TSO keeps the two stores in order); needs Arm/POWER and a C1/C2-compiled writer.
  No jcstress run (not store buffering).
- Upstream: not found.
- Confidence: medium that it can happen on Arm hardware (herd says yes for the instructions modelled; the shape rests
  on C2 not folding the `table` store into the allocation, see the litmus comment); low-medium for the contract.

### F5. `ClassInfo.fromType` can return a `ClassInfo` whose full name is still `null` — JMM-SPEC-ONLY
- Test: `tests/ClassInfoPublishTest.kt`; logs: `out/logs/ClassInfoPublishTest.{jmm,sc,classic}.log` (`jmm` FAIL,
  `sc` PASS, `classic` PASS). The random test `ClassInfoCacheTest` showed it first under `jmm`
  (`name(3): C3 ‖ name(3): null`).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | name(2): C2 | name(2): null |

- Explanation: thread 1 builds the `ClassInfo` (plain stores of `pkg`, `name`, `fullName`, `ClassInfo.java:179-183`;
  final `type`, line 27) and registers it under the map's monitor (`InfoStorage.java:26-27`: `HashMap.Node`
  allocation, plain stores of the node's value and of the table slot). Thread 2's `getCls` (line 22) reads the table
  slot, the node and the `ClassInfo` without the monitor and gets `fullName` = `null` from the allocation (graph: T1:34
  value = `ClassInfo#297` rf T0:357; T1:36 `fullName` = `null` rf T0:316). Unsafe publication of non-final fields:
  allowed by JLS §17.4 (final-field semantics cover only `type`). On HotSpot the constructor of a class with a final
  field ends with a StoreStore barrier in every tier, the `Node` allocation adds another, and the reader's loads are
  address-dependent.
- Model: `herd/ClassInfoPublish.java.litmus` JAM21 Sometimes; `herd/ClassInfoPublish.litmus` (AArch64 with the
  constructor-exit barrier) Never; `herd/ClassInfoPublish-nobarrier.litmus` Sometimes (shows that the barrier is what
  forbids it).
- Contract: as F1 (no Javadoc). Not a bug in practice.
- Upstream: not checked (not a bug in practice).
- Confidence: high for the classification.

## Tool gaps and limitations met
None that affected a result. Every log carries repeated warnings `[WARN] Failed to get object field offset for field
arg$1` (lambdas with captured arguments: `AttributeStorage.writeAttributes` consumers, `TestAttr` construction, …);
the reported executions read and write the captured values correctly, so the warning had no visible effect.
No regression of a fixed defect (`GUIDE-RUN3.md` §1) was met: the test classes build a `RootNode`, `JadxArgs` and
attribute types in their constructors, use `EnumSet` (through `AttributeStorage`'s constructor), `IdentityHashMap`,
String `switch` and lambdas, and all of them ran under the three checkers.

## Notes
- **Fetch**: `HUNT_INTRANSITIVE=1 bin/hunt-fetch` makes coursier intransitive only for the *first* coordinate
  (`cs fetch --intransitive <dep>` takes the next argument as its dependency). The first three fetch calls listed
  jadx-core first and failed silently (the script hides coursier's stderr): jadx-gui's dependency closure needs
  artifacts from Google Maven (`aapt2-proto`, `smali`). I ran `tools/cs fetch` directly three times (the native
  coursier binary, no JVM) to see the error, then fetched `jadx-gui` first (intransitive) and `jadx-core` second
  (transitive): `fetch-commands.txt`. These three failed calls count against the budget.
- **Stubs**: none. Test-side code: `TestAttr` (a minimal `IJadxAttribute`, `Support.kt`) and the attribute types from
  `IJadxAttrType.create()`, which is how jadx plugins define attributes.
- **`InsnNode` as the node**: the shared nodes in jadx are `MethodNode`, `FieldNode` and `ClassNode`, which need a
  loaded `RootNode`; all of them inherit `AttrNode`'s attribute methods unchanged, as `InsnNode` does.
- **`TaskExecutor`, by reading only** (not a candidate: no test). `awaitTermination()` reads the plain field
  `executor` (`TaskExecutor.java:127`). When it sees `null` (written at line 120 by the executor thread in
  `stopExecution`, under a monitor the caller never takes), it skips the volatile `running.get()` and reads the plain
  `terminateError` (line 131): no happens-before edge to the tasks then exists, so under the JMM an `Error` thrown by a
  task (stored at line 147) may not be rethrown, and the tasks' writes are not guaranteed visible to the caller.
  Needs load-load reordering on the caller's side (Arm), not testable here because the class creates its own pools.
- **Other unsynchronized spots seen while reading, not tested**: `AttributeStorage.add(AFlag)` (line 52-54) updates a
  plain `RegularEnumSet` (`elements |= bit`, a lost update between two flags); `AttributeStorage.add(type, obj)`
  (`AttrList`) is a get-then-put outside the monitor; `ConstStorage.ValueStorage.put` mixes a `ConcurrentHashMap` with a
  plain `HashSet`.
- `upstream/` (the sparse clone of the pinned commit used for the survey) was deleted at the end;
  `upstream-files.txt` lists its Java/Kotlin files.
