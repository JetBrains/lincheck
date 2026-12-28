# penpot/penpot — github:penpot/penpot@31c139b49f349699cb838968c8504f0f6813a360 (upstream sources, JDK 17)

## Scope

Penpot publishes no JVM artifact. Its JVM code is the Clojure backend (`backend/src`) and the shared
Clojure/ClojureScript code (`common/src`, `.clj`/`.cljc`, the `:clj` branches), plus one Java class
(`common/src/app/common/UUIDv8.java`). `exporter/`, `frontend/` and `library/` are ClojureScript/JavaScript and out of
scope. The commit is the brief's; `develop` was still identical to it at the end of the work
(`gh api .../compare/31c139b4...develop`: `identical`).

Survey: the GUIDE-RUN3 §2 pattern, extended with the Clojure building blocks (`atom`/`swap!`/`reset!`, `volatile!`,
`locking`, `^:unsynchronized-mutable`/`^:volatile-mutable` deftype fields, promesa `px/`/`sp/` executors and channels),
over `backend/src` and `common/src`. Most hits are application plumbing: one-`swap!` registries (atomic by
construction), promesa CSP channels and executors, Caffeine, Redis, database-polling worker threads, and `volatile!`
used as a local accumulator inside one thread (`binfile/v1.clj`, `binfile/v3.clj`, `files/validate.cljc`).
The classes with their own coordination logic are in the inventory. Three were tested:

1. `app.jobs/should-write?` — the throttle gate of job heartbeats: a `swap!` whose update function reports its
   decision through a `volatile!`. **F1**.
2. `app.common.types.objects-map/ObjectsMap` (JVM deftype) — the map of shapes of a page: lazily decoded entries
   memoized into a `cache` read without a lock, `locking this` on a miss, a plain-field hash cache. **F2**.
3. `app.util.pointer-map/PointerMap` — a fragment of a file loaded on first access: plain `odata`/`loaded?` fields,
   no lock (hand-rolled lazy initialisation).

How the code is loaded (the harness, not penpot code):

- The namespaces are **unmodified copies** of the upstream files under `tests/resources/` (`app/common/**`,
  `app/util/pointer_map.clj`, `penpot-forms/app/jobs.clj`); `UUIDv8.java` is copied to `java-src/` and compiled by
  `hunt-javac` (it is required by `app.common.uuid`). The upstream Maven dependencies were fetched at the versions of
  `common/deps.edn` (`fetch-commands.txt`).
- **AOT compilation** (`tests/PenpotAot.kt` + `tests/resources/hunt/penpot_forms.clj`): classes that Clojure compiles
  at run time live in its `DynamicClassLoader`, which the checkers cannot see (G1), so the code under test is compiled
  ahead of time into `out/classes` before the runs.
- **Dead-code stripping** (`tests/PenpotAot.kt`): ASM, which the Clojure compiler uses with `COMPUTE_FRAMES`, leaves
  unreachable `nop … athrow` fillers that Lincheck's control-flow analysis rejects, leaving the whole class
  uninstrumented (G2). `PenpotAot` removes the unreachable instructions from penpot's own classes
  (`out/classes/app/**`, 108 classes, 1 to 11 instructions each; `out/logs/PenpotAot.aot.log`). No reachable
  instruction is changed. Clojure's own AOT classes in `clojure-1.12.7.jar` and other jars still have the fillers,
  so under `sc`/`jmm` 168 of them (mostly `clojure.core$…` functions) run uninstrumented.
- **`app.jobs` is loaded in part**: its `ns` form pulls in the database pool, Redis, the message bus and the worker.
  `penpot_forms.clj` compiles a source whose line 1 is `(ns app.jobs (:require [app.common.time :as ct]))`, followed
  by lines 822–872 of the unmodified `jobs.clj` at their original line numbers (heartbeat/progress throttle:
  `heartbeat-interval` … `should-write?`). It checks that exactly those eight top-level forms were read.
- **Stub**: `tests/resources/cljs/analyzer/api.clj` defines `cljs.analyzer.api/resolve` (throws). The real namespace
  is in `org.clojure/clojurescript`; `app.common.data.macros` requires it but calls it only in the ClojureScript branch
  of its `export` macro (`macros.cljc:61`), which JVM code never takes.
- **Substitution**: `funcool/datoteka` is a git dependency upstream (tag `4.0.0`, sha `3372f3a`); the Clojars release
  `3.0.66` was used. The tested code uses it only in transit's `fs/path` read handler (`transit.cljc:175`), which no
  test calls. It brings `funcool:promesa:8.0.450` transitively (penpot pins 12.0.1); no tested namespace loads promesa.
- `tests/PenpotSupport.kt` loads the three namespaces, checks that the functions and deftypes come from the AOT
  classes (application class loader), binds the root of `pointer-map/*load-fn*` to a loader that returns
  `{:a 1, :b 2}`, and runs every operation once before the checkers start (to fill the protocol and keyword
  call-site caches).

Left out (details in the inventory): the backend's legacy `app.util.objects-map/ObjectsMap` (same hash-cache code as
F2, used only to convert old files), `PathData` and `Fills` (the same hash-cache code, not run), and everything that
needs Redis, the database, a websocket or promesa's executors and channels.

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `app.jobs/should-write?` with `heartbeats`/`progresses` (`jobs.clj:835-871`) | rate limiter | `swap!` (CAS loop of `clojure.lang.Atom`) on a map of last-write instants; decision passed out through a `volatile!` set inside the update function; pruning above 10000 entries | `tests/FindingJobsThrottleDoubleWriteTest.kt` |
| `app.common.types.objects-map.ObjectsMap` (`objects_map.cljc:338-459`) | cache | memoized decoded entries in `cache` (declared final, replaced with `set!`) read without a lock; `locking this` on a miss and in `compact`; plain mutable `data`/`modified`/`hash` | `tests/ObjectsMapTest.kt` |
| `app.util.pointer-map.PointerMap` (`pointer_map.clj:90-246`) | lazy init | plain mutable `odata`/`loaded?`; every accessor runs `(when-not loaded? (load! this))`, no lock, no volatile | `tests/PointerMapTest.kt` |
| `app.util.objects-map.ObjectsMap` (backend, `objects_map.clj:77-`) | cache | nine plain mutable fields (lazy `load!` of an encoded blob, cache, hash), no lock | no: legacy format, only detected and converted (`fdata.clj:39`, `scripts/decode_file_data.clj`); its `hasheq` (`objects_map.clj:92-95`) is F2's code (by reading); budget |
| `app.common.types.path.impl.PathData` (`path/impl.cljc:304-`) | other (value with a cached hash) | plain `hash` field read twice in `hasheq` (`path/impl.cljc:338-341`) | no: same code as F2 (by reading); budget |
| `app.common.types.fills.impl.Fills` (`fills/impl.cljc:277-`) | other (value with a cached hash) | plain `hash` field read twice in `hasheq` (`fills/impl.cljc:290-293`) | no: same code as F2 (by reading); budget |
| `app.rpc.climit` | rate limiter | Caffeine cache of promesa semaphore bulkheads per limit key; `ConcurrentHashMap` of `AtomicLong` waiting counters; a per-call `volatile!` flag that makes the waiting decrement happen once | no: the coordination is promesa's bulkhead and Caffeine (other libraries) and JDK atomics; the flag belongs to one call |
| `app.rpc.rlimit` | rate limiter | window and bucket limits as Redis Lua scripts; an `enabled` atom | no: needs Redis |
| `app.util.cache` | cache | thin wrapper over Caffeine | no: delegates to Caffeine |
| `app.util.locks` | lock | `ReentrantLock` and a `locking` macro (lock, try, finally unlock) | no: delegates to the JDK lock (used by `app.srepl`) |
| `app.http.websocket/state` | registry | one atom with `:connections` and the `:by-profile` index; every update is one `swap!` of a pure function | no: atomic by construction; readers deref once |
| `app.util.websocket` (connection) | state machine | promesa channels (input, output, sliding heartbeat buffer), `beats` and `state` atoms, an IO loop on a virtual thread | no: needs a live websocket channel and promesa's channels |
| `app.msgbus` | event bus | promesa channels with dropping buffers, Redis pub/sub on an IO thread | no: needs Redis |
| `app.util.events` | event bus | a channel sink drained by a `px/thread` | no: delegates to promesa channels |
| `app.graph.debug` sessions | registry | `defonce` atom of debug sessions; `locking` a per-session lock around graph updates | no: debug console over an embedded graph database (Ladybug) |
| `app.worker.executor` | scheduler | promesa/JDK executors (netty IO group, cached executor) | no: delegates to the JDK |
| `app.worker.cron` | scheduler | `px/schedule!` and an atom set of pending futures (one `swap!` per update) | no: needs the database and a scheduler |
| `app.worker.runner` | work queue | worker threads polling the database, `px/sleep` back-off, interrupt to stop | no: needs the database |
| `app.storage.tmp` | work queue | `defonce` channel (buffer 128) drained by an IO thread that schedules file deletions | no: needs the filesystem and promesa's scheduler |
| `app.loggers.database`, `app.loggers.audit.consumers` | work queue | sliding-buffer channel and a `px/thread`; database-polling consumer threads with thread-local `volatile!` totals | no: needs the database |
| `app.http.session/inmemory-manager` | cache | atom map, one `swap!` or deref per operation | no: atomic by construction (development manager) |
| `app.metrics/report-safe-failure!` | other (log de-duplication) | check-then-act on an atom set (`contains? @warned-hints`, then `swap! conj`) | no: the worst case is one duplicated warning line (by reading) |
| `app.common.transit` handler registry (`transit.cljc:29-32, 111-115`) | registry | two atoms updated with `swap!`, then the derived handler maps stored with `reset!` (two steps) | no: called from top-level `add-handlers!` forms at namespace load time |
| `app.common.UUIDv8` | id generator | all static plain fields read and written under one static `ReentrantLock`; spins while the clock is behind | no: correct by reading (one lock); reads the wall clock (`static final Clock.systemUTC()`) and `SecureRandom`, which a test cannot control |
| `app.common.logging/log-record` | other | atom replaced with `swap! (constantly …)` | no: one atomic write |

## Results

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingJobsThrottleDoubleWriteTest | `app.jobs/should-write?` | `shouldWrite ‖ shouldWrite`, post `shouldWrite` (fresh registry, same job and instant) | FAIL | FAIL: hang (G3), with an OutOfMemoryError | FAIL: hang (G3), with an OutOfMemoryError | BUG-SC (F1); sc/jmm TOOL-GAP |
| ObjectsMapTest | `app.common.types.objects-map.ObjectsMap` | getPresent / getAbsent / containsAbsent / count / hash, 3 custom scenarios | PASS (30000 invocations, 10000 per scenario, exhausted in 0 of 3) | PASS, not evidence: 25 executions in all, 4 in the smallest scenario, "exhausted" in 3 of 3 after an OutOfMemoryError in the instrumentation (G4) | FAIL in scenario 3 (F2); scenario 1 hit an OutOfMemoryError (G4) | JMM-SPEC-ONLY (F2); no finding in scenarios 1–2 (classic only) |
| PointerMapTest | `app.util.pointer-map.PointerMap` | getA / count / loaded, 2 custom scenarios | PASS (20000 invocations, 10000 per scenario, exhausted in 0 of 2) | TIMEOUT (120 s; OutOfMemoryError in the instrumentation, G4) | TIMEOUT (same) | NO-FINDING (classic); TOOL-GAP (sc, jmm) |

The F1 `classic` log is the run on the stripped classes (`out/logs/FindingJobsThrottleDoubleWriteTest.classic.log`).
The F1 `sc`/`jmm` logs, and a first `classic` failure with the same result, come from the run before stripping
(`out/logs/unstripped/`), in which the update function's class `app.jobs$should_write_QMARK_$fn__11394` was left
uninstrumented (G2); `classic` sees the race in `Atom.swap` either way. `out/logs/unstripped/ObjectsMapTest.*.log`
are the false results that G2 produced (see Tool gaps).

herd7 (free, `out/logs/herd.log`): `herd/ObjectsMapHashCache.java.litmus` (JAM21) **Sometimes**,
`herd/ObjectsMapHashCacheArm.litmus` (AArch64) **Never**.

## Findings

### F1. Two concurrent heartbeats of the same job both pass the one-per-interval throttle (`app.jobs/should-write?`) — BUG-SC

- Test: `tests/FindingJobsThrottleDoubleWriteTest.kt`, log: `out/logs/FindingJobsThrottleDoubleWriteTest.classic.log`.
- Scenario and observed results (two calls with the same job id and instant on a fresh registry, one-second
  interval, as `heartbeat` passes them at `jobs.clj:988`):

  ```
  | shouldWrite(): true  | shouldWrite(): true |
  | ------------------------------------------ |
  | shouldWrite(): false |                     |
  ```

  Interleaving (abridged from the report): Thread 2 runs `swap!`'s first attempt — `deref(): {}`,
  `f.invoke({}) : {job now}` — then `switch`; Thread 1 runs `shouldWrite(): true` completely; Thread 2's
  `AtomicReference.compareAndSet({}, {job now}): false`, `<iteration 2>` re-runs the function on Thread 1's map,
  `compareAndSet(m, m): true`, `deref(Volatile): true`, `result: true`.
- Explanation: `should-write?` (`jobs.clj:845-871`) creates `decision` as `(volatile! false)` (line 852) and calls
  `(swap! state-ref (fn [m] …))` (line 853). The update function sets `(vreset! decision true)` on its "write"
  branch (line 869) and returns `m` untouched on its "skip" branch (line 867); nothing resets the flag. `swap!` is
  `Atom.swap` (`clojure/lang/Atom.java:33-45`), a loop of `deref` (line 36), `f.invoke` (line 37) and
  `compareAndSet` (line 39) that re-runs the function when the compare-and-set fails. A first attempt on the empty map
  takes the write branch and sets the flag; the other thread's write then makes the compare-and-set fail; the second
  attempt sees an entry 0 ms old (`(< (- (inst-ms now) (inst-ms last-inst)) (inst-ms interval))`, lines 864-866),
  takes the skip branch, and the stale `true` is returned (line 871). Sequentially consistent: no relaxed memory
  involved, the volatile is read by the thread that wrote it.
- Contract: the docstring of `should-write?` (`jobs.clj:846-847`): "Throttle gate: true when the last recorded write
  for `job-id` is older than `interval` (or when there is none)"; it adds (lines 848-850) "Uses a volatile inside
  swap! to communicate the decision — the volatile is dereferenced after the swap completes, which is safe."
  Clojure's `swap!` (`clojure/core.clj:2367-2369`): "Note that f may be called multiple times, and thus should be free
  of side effects." The comment on `heartbeat-interval` (lines 824-825) prices the throttle at "one `modified_at`
  touch per beating job per second".
- Impact: low. A double `true` makes `heartbeat` run `touch-job` (`UPDATE job SET modified_at = ? …`, lines 888-892,
  900-903) twice within the interval (line 988), and, for non-forced progress reports, insert two progress events
  within 200 ms (line 997). Concurrent calls for the same job happen when reports of an external worker arrive in
  parallel on the management route `report-job-progress` (`rpc/management/jobs.clj:79-96`, which calls
  `jobs/heartbeat` with the job id; the worker retries a report it was not sure about, lines 88-89). No state is
  corrupted: the registry ends with one entry, as it should.
- Hardware: not needed (an interleaving bug); no jcstress run.
- Upstream: not found (issue and PR search for "should-write", "heartbeat throttle", "swap! volatile"); `jobs.clj`
  last changed in 2b67de0e29 (2026-11-25) and `develop` is identical to the pinned commit.
- Verified: classic FAIL with a trace, explained from the source, contract quoted, upstream checked.
  `sc`/`jmm` could not run the scenario (G3).
- Confidence: high that the behaviour is real and contradicts the docstring; the impact is an extra write.

### F2. `ObjectsMap.hasheq` can throw a NullPointerException for a map whose hash it has just seen cached — JMM-SPEC-ONLY

- Test: `tests/ObjectsMapTest.kt` (third custom scenario, already minimal: `hash ‖ hash`, post `hash`), log:
  `out/logs/ObjectsMapTest.jmm.log`; `classic` passes it (`ObjectsMapTest.classic.log`), `sc` passes it with few
  executions (`ObjectsMapTest.sc.log`, see Results). Litmus: `herd/ObjectsMapHashCache*.litmus`.
  No separate `Finding…Test` class: the scenario was already the minimal one, and the 18-call budget left no
  compile-and-run pair for a copy of it.
- Scenario and observed results (the map holds one assoc'ed entry, `hash` is still `nil`):

  ```
  | hash(): -1234344236 | hash(): NullPointerException #1 |
  | --------------------------------------------------- |
  | hash(): -1234344236 |                                 |
  #1: java.lang.NullPointerException: Cannot invoke "java.lang.Number.intValue()" because "<local19>" is null
  	at app.common.types.objects_map.ObjectsMap.hasheq(objects_map.cljc:381)
  ```

- Explanation: `hash` is a plain field (`^:unsynchronized-mutable hash`, `objects_map.cljc:342`), and `hasheq`
  (lines 379-382) is `(when-not hash (set! hash (Murmur3/hashUnordered this))) hash`: a plain read (line 380), a
  plain write (line 381) and a second plain read (line 382, which the Clojure compiler gives no line entry of its own,
  so the trace shows it at 381). In the execution graph, thread 2's first read takes thread 1's write
  (`T1:6 Read^rsp Plain ObjectsMap#2.hash read=Integer#25(-1234344236)`, `rf: T0:137`), so it skips the computation;
  its second read takes the constructor's `nil` (`T1:10 … read=null`, `rf: T0:3`). The field holds a boxed
  `Integer`, so the `nil` fails to unbox to the `int` result. Nothing orders two plain reads of one field against a
  racing plain write: read-read incoherence, allowed by JLS §17.4 and by JAM21. It is the idiom of the clojure run's
  F2 (`ASeq.hashCode`, `repos/clojure`), with an exception instead of a 0. The same three accesses are in the
  backend's `app.util.objects-map` (`objects_map.clj:92-95`), `PathData` (`path/impl.cljc:338-341`) and `Fills`
  (`fills/impl.cljc:290-293`), not run.
- Contract: `java.lang.Object.hashCode` ("must consistently return the same integer"; `ObjectsMap.hashCode` is
  `hasheq`, lines 345-346); the namespace docstring says "the hash-code is calculated properly from each value"
  (lines 15-16). The `locking` in `valAt` and `compact` shows that instances are shared by threads. No penpot
  document promises thread safety in so many words.
- Hardware: herd7 **Sometimes** under JAM21 for the Java pattern, **Never** on AArch64 for two plain loads racing
  with a plain store (coherence of one location). Needs a compiler that reorders two loads of the same field, which
  HotSpot does not do. No jcstress run.
- Upstream: not found (issue and PR search for "hasheq", "ObjectsMap hash"); unchanged on `develop`.
- Verified: jmm FAIL with sc PASS (weak, few executions) and classic PASS; explained from the graph and the source;
  herd7 cross-check. Not verified: any real JVM producing it (none is expected to).
- Confidence: high that the JMM allows it; high that no current hardware or JIT shows it.

## Tool gaps and limitations met

- **G1. Classes compiled by Clojure at run time are invisible to the checkers** (crash). Clojure defines them in its
  `DynamicClassLoader`; the model checker looks up the declaring class of every static field by name in the
  application class loader, which fails on the first static read (the `Var` constants of every Clojure function):

  ```
  [ERROR] app.jobs$should_write_QMARK_
  	java.lang.ClassNotFoundException: app.jobs$should_write_QMARK_
  		at java.base/java.lang.Class.forName(Class.java:377)
  		at org.jetbrains.lincheck.util.ClassCache.forName(Reflection.kt:33)
  		at org.jetbrains.lincheck.strategy.managed.SnapshotTracker.getDeclaringClass(SnapshotTracker.kt:280)
  		at org.jetbrains.lincheck.strategy.managed.SnapshotTracker.trackField(SnapshotTracker.kt:71)
  		at org.jetbrains.lincheck.strategy.managed.ManagedStrategy.updateSnapshotOnFieldAccess(ManagedStrategy.kt:1682)
  		at org.jetbrains.lincheck.strategy.managed.ManagedStrategy.beforeReadField(ManagedStrategy.kt:1309)
  		at sun.nio.ch.lincheck.Injections.beforeReadField(Injections.java:698)
  		at app.jobs$should_write_QMARK_.invokeStatic(jobs.clj:845)
  ```

  The log of that run was overwritten by the next run of the same test; the stack above is copied from the
  session. Workaround: AOT compilation (`tests/PenpotAot.kt`). Every Clojure project tested from sources needs it.
- **G2. Clojure-compiled classes fail Lincheck's control-flow analysis and run uninstrumented** (false failures,
  hangs). ASM's `COMPUTE_FRAMES` replaces dead code by a `nop … athrow` filler (e.g. `ObjectsMap.valAt`:
  `goto` then `athrow`), and the transformer rejects the method with `IllegalArgumentException: Jump edge must be
  produced by the last opcode of the source block`, then leaves the whole class uninstrumented. Before stripping:
  `ObjectsMapTest` `classic` hung, `sc` failed with `getAbsent(): null | getPresent(): NullPointerException` and `jmm`
  with `getPresent(): 42 | getAbsent(): NullPointerException` — impossible results, since `ObjectsMap`'s fields and
  monitor were invisible (`out/logs/unstripped/ObjectsMapTest.*.log`). Workaround: `PenpotAot` strips the unreachable
  instructions of penpot's classes; the jars' Clojure classes (`clojure.core$…`, `linked.*`) keep the problem (168
  classes per `sc`/`jmm` run here). Fix suggestion: ignore unreachable blocks in the CFG builder.
- **G3. Constant identity hash codes defeat Clojure's protocol dispatch caches** (hang under `sc`/`jmm`). The
  model-checking profile replaces identity hash codes with constants (`interceptIdentityHashCodes`). Protocol calls
  find their implementation in a `MethodImplCache` indexed by the class's hash code, so lookups inside the analysed
  code miss and rebuild the cache; the thread dump of the F1 `sc`/`jmm` hang shows
  `clojure.core$_cache_protocol_fn` → `expand_method_impl_cache` (`core_deftype.clj:514`) → `maybe_min_hash`
  (`core.clj:6689-6691`), which searches shift/mask pairs for hashes that all collide, with OutOfMemoryErrors in the
  log (`out/logs/unstripped/FindingJobsThrottleDoubleWriteTest.{sc,jmm}.log`). `should-write?` calls the `Inst`
  protocol (`inst-ms`) on every comparison. The cause is inferred from the thread dump, not reduced to a separate test.
- **G4. OutOfMemoryError while retransforming classes inside an execution** (timeout under `sc`/`jmm`).
  `EventStructureMemoryTracker.interceptReadResult` (`EventStructureStrategy.kt:974`) calls
  `LincheckInstrumentation.ensureObjectIsTransformed` (`LincheckInstrumentation.kt:762`) for the value of a field
  read, which retransforms classes (`retransformClasses`, `LincheckClassFileTransformer.doTransform:331`) until the
  heap is exhausted; then hundreds of classes are reported "Unable to transform" (526 in `PointerMapTest.sc.log`).
  Seen at `PointerMap.load!` (`pointer_map.clj:105`, the read of `*load-fn*`), in `ObjectsMapTest` scenario 1 under
  `sc` and `jmm`, and in F1's `sc`/`jmm` runs. Possibly related to L33 (a class instrumented inside an execution).
- **G5. `clojure.lang.AFn` cannot be instrumented**: `MethodTooLargeException: Method too large:
  clojure/lang/AFn.applyToHelper` (in every log; the clojure run's G3). Calls through `apply` are invisible.
- Also in the logs: `[WARN] Failed to get object field offset for field arg$1` (lambda fields), not analysed.

## Notes

- Budget: all 18 `hunt-*` calls were used (1 `hunt-fetch`, 1 `hunt-javac`, 6 `hunt-compile`, 2 `hunt-run PenpotAot aot`,
  6 `hunt-run-class`, 2 `hunt-run`); no jcstress run. In order: fetch; javac; compile ×3 (two failed on Kotlin
  syntax); run-class F1 (crash: an error in the harness's loader); compile, run-class F1 (G1); compile, PenpotAot,
  run-class F1 (AOT, not stripped); run-class ObjectsMap (G2 results); compile, PenpotAot (with stripping),
  run-class ObjectsMap; `hunt-run ObjectsMapTest classic`; run-class PointerMap; `hunt-run` F1 `classic` (stripped).
- Reproduction order: `bin/hunt-compile repos/penpot` (it empties `out/classes`), then
  `bin/hunt-run repos/penpot PenpotAot aot 300` (AOT and stripping), then the tests. `PenpotSupport` refuses to run
  when the AOT classes are missing.
- `PointerMap`'s accessors read `loaded?` and then `odata`, and `load!` writes `odata` and then `loaded?`, all plain
  (`pointer_map.clj:91-93, 114-117, 197-199`): message passing without ordering, so under the JMM a thread that sees
  `loaded?` true could read the initial empty `odata` (a lookup answering `nil`). `sc`/`jmm` could not run it (G4).
  The contract is weak: the backend binds `*load-fn*` per request (`fdata.clj:353, 379`), so pointers are normally
  used by the thread that decoded them. Not a candidate; a test for it was not kept.
- `ObjectsMap.valAt` writes the final field `cache` after construction (`(set! (.-cache this) …)`,
  `objects_map.cljc:428, 431`). JLS §17.5.3 lets a compiler keep using an old value of a final field; here that
  only costs a locked re-lookup, so it is not a finding (by reading).
- `upstream/` was deleted at the end; the copies under `tests/resources/` and `java-src/` are byte-identical to the
  commit (checked with `cmp`). `upstream-files.txt` lists the repository's JVM-language files.
