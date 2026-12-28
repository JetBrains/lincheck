# metabase/metabase — `github:metabase/metabase@94ab3cde66ad79d3b88c544d2b00b8b0dc77ed8b` (JDK 17, 10 of 18 calls)

## Scope

Metabase's backend is Clojure only. At the pinned commit the repository has 4705 JVM source files
(`upstream-files.txt`: `src/`, `enterprise/backend/src/`, `modules/drivers/*/src/`, tests, dev), all `.clj`/`.cljc`:
there is **no Java, Kotlin or Scala file** (`git ls-tree`), so the lead's advice to prefer Java classes could not apply.
Metabase ships an uberjar, not Maven artifacts, so the code is the upstream commit of the brief (still `master`
on 2026-12-12).

Survey: the production namespaces were grepped for the Clojure and JDK building blocks
(`locking`, `ReentrantLock`, `ConcurrentHashMap`, `Atomic*`, `Semaphore`, `CountDownLatch`, `*BlockingQueue`,
`PriorityQueue`, `volatile!`, `promise`/`deliver`, `add-watch`, `compare-and-set!`, `swap-vals!`, `Condition`,
`.wait`/`notify`) and the top files were read. Most hits are thin uses of JDK executors and queues, `future`s
running real background threads, and atoms updated by one `swap!` of a pure function (atomic by construction).
The namespaces with their own coordination are in the inventory.

Four structures were tested, chosen for (c) check-then-act / lazy initialisation and (b) own lock-based
coordination, and for being loadable without a database:

1. `metabase.types.coercion-hierarchies`: double-checked lazy caches invalidated by watches (**F1**).
2. `metabase.util.log.throttle/allow?`: a lock-free fast path in front of `swap-vals!`, documented thread-safe.
3. `metabase.global-system.system` with `metabase.global-system.mutable-component`: the start-once / stop
   protocol of the global components (per-component monitors plus atoms).
4. `metabase.notification.send/DedupPriorityQueue`: a `PriorityQueue` and a `ConcurrentHashMap` under one
   `ReentrantLock` with a `Condition`, documented thread-safe.

How the Clojure code is loaded (penpot's tool gap G1 avoided up front):

- The namespaces are copied **unmodified** under `tests/resources/metabase-src/`
  (`types/coercion_hierarchies.cljc`, `util/performance.cljc`, `util/log/throttle.cljc`,
  `global_system/mutable_component.clj`, `global_system/system.clj`, `notification/send.clj`).
- `tests/MetabaseAot.kt` (one run) compiles them ahead of time into `out/classes` through
  `tests/resources/hunt/metabase_forms.clj` (1171 classes). The tests then load these classes from the system class
  loader; `MetabaseSupport.kt` checks this.
- `coercion_hierarchies.cljc` (F1), `performance.cljc`, `throttle.cljc` and `mutable_component.clj` are compiled
  **whole**.
- `system.clj` and `send.clj` require dozens of Metabase namespaces (settings, the application database,
  analytics, …). They are compiled as **sections**:
  - a minimal `ns` form on line 1 that requires only what the section uses;
  - then the original lines **verbatim, at their original line numbers**: `system.clj` 25–294 and
    `send.clj` 316–455.
  - The lines left out are other functions of those files. No line of the sections was changed.
- No stubs. `send.clj` takes deadlines from `java-time`; its clock (`java-time.clock/*clock*`) is bound to a fixed
  `Clock` (2026-12-12T00:00:00Z) so that the queue order does not depend on when an operation runs.
- The global `defonce` registries are reset by every test instance to the state of a freshly loaded namespace.
- Dependencies (`coordinates.txt`) come from Clojars and Maven Central: Clojure 1.12.7, macrovich, clojure.java-time
  and Quartz (for `CronExpression`, referenced by `send.clj`).

Left out: everything bound to the application database, real threads (`future`, executors), Quartz job stores, the
token server or the network; see the inventory.

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `metabase.types.coercion-hierarchies` (`base-type-hierarchy`, `effective-type-hierarchy`) | cache | `atom` caches rebuilt by double-checked `locking`; invalidated by `add-watch` fns that `reset!` them to nil without the lock | `tests/CoercionHierarchiesTest.kt`, `tests/FindingCoercionHierarchyStaleTest.kt`, `tests/FindingCoercionHierarchyNilTest.kt` |
| `metabase.util.log.throttle/allow?` | rate limiter | lock-free read of a `defonce` atom on the fast path, then `swap-vals!` repeating the check | `tests/LogThrottleTest.kt` |
| `metabase.global-system.system` + `metabase.global-system.mutable-component` | state machine | per-component monitor from a `ConcurrentHashMap` (`computeIfAbsent`); double-checked start; atoms `roots`, `started-components`, `start-order`, `stopping`, `admissions` | `tests/GlobalSystemTest.kt` |
| `metabase.notification.send/DedupPriorityQueue` | queue | `PriorityQueue` + `ConcurrentHashMap` guarded by one `ReentrantLock` + `Condition` | `tests/DedupPriorityQueueTest.kt` |
| `metabase.notification.send` (dispatchers, `BlockingQueue` deftype) | scheduler | fixed thread pool draining the queue; `ArrayBlockingQueue` wrapper | no: real threads; the queue it drains is tested |
| `metabase.util.queue` (`ArrayTransferQueue`, `delay-queue`) | queue | delegates to `ArrayBlockingQueue` offer/poll with timeouts and to `DelayQueue`; `AtomicLong` sequence | no: delegates to JDK queues |
| `metabase.mq.polling` (`start-polling!`, `stop-polling!`, `notify!`) | scheduler | `compare-and-set!` on a `running?` atom, a `future` loop, `locking` + `Object.wait(timeout)` / `notifyAll` | no: the loop is a real thread (`future`) |
| `metabase.mq.memory` (`take-pending!`, `clear-stale-claims!`, `retry!`) | queue | one atom; every operation is one `swap-vals!`, the claim derived from the before/after states | no: atomic by construction (one `swap-vals!` of a pure function per operation) |
| `metabase.mq.queue.concurrency` (`*in-flight*`) | counter | atom of per-channel counts, `swap!` of pure functions, floor at zero | no: atomic updates; the capacity check and the take run on the poll thread |
| `metabase.mq.queue.polling` (worker pool) | pool | `compare-and-set!` installs a `ThreadPoolExecutor` once | no: delegates to the JDK executor |
| `metabase.mq.queue.quartz` (`ensure-queue-job!`, `nudge-job-ensured?`) | registry | atom of ensured job keys; check-then-act on the Quartz scheduler (sticky exclusive upgrade) | no: needs a Quartz scheduler with its JDBC job store |
| `metabase.settings.models.setting.cache` | cache | atom with a watch, `AtomicLong` last check, `ReentrantLock` restore lock | no: restores from the application database |
| `metabase.driver.sql-jdbc.connection` (pool cache) | pool | `mc/swap!` of the pools component; `locking pool-lock/monitor` around c3p0 pools | no: needs databases; its global-system coordination is structure 3 |
| `metabase.app-db.connection` (handle, commit callbacks) | other | `locking` on cells, `compare-and-set!` of the `mariadb?` flag, `swap-vals!` callback lists | no: needs a JDBC data source |
| `metabase.premium-features.token-check` (in-flight checks) | cache | `swap-vals!` on a box holding a map of in-flight promises (single flight); `locking` around the active-user count | no: needs the token service or a DB-backed fake; budget (4 structures) |
| `metabase.util.memoize` (`fast-memo` variants) | cache | `ConcurrentHashMap.computeIfAbsent` | no: delegates to `ConcurrentHashMap` |
| `metabase.util.malli.registry.validator-cache/memoized-validator` | cache | `AtomicLongArray` of packed (identity hash, tick) entries, no CAS, "not safe from data races" by its docstring | no: racy by design, consistent by construction; keyed by `System/identityHashCode`, which Lincheck makes constant during a run (L31 fix), so every lookup would collide |
| `metabase.lib.schema.mbql-clause` (`tag-registry` watch) | registry | watch re-registers the `::clause` schema from `@tag-registry` on the updating thread | no: same lost-update shape as F1 (by reading); definitions run at namespace load; budget |
| `metabase.metabot.reactions` (`hierarchy` watch) | registry | var watch re-registers the reaction schema | no: same shape (by reading); load time; budget |
| `metabase.mcp.v2.registry` (`manifest-cache`) | cache | `(or @manifest-cache (reset! manifest-cache (generate-manifest)))` (lines 326–327); `(reset! manifest-cache nil)` on registration (line 152) | no: same lost-invalidation shape as F1 (a) (by reading); large namespace closure; budget |
| `metabase-enterprise.search.entity-retrieval.core` (reconcile runs) | scheduler | `run-lock` monitor, current/next atoms of `future`s, a dirty-entity set | no: real threads against the application database |
| `metabase.transforms.jobs` (`active-runs`) | registry | `defonce` atom of promises; runs in `future`s; heartbeats | no: real threads and the application database |
| `metabase.sql-parsing.shadow` | rate limiter | `ThreadPoolExecutor`, `AtomicLong` in-flight count checked under `locking`, `swap-vals!` log throttle | no: executor threads and an external parser backend |
| `metabase.util.jvm` (`do-with-us-locale`, `deref-with-timeout`) | lock | `locking` a global object around `Locale/setDefault`; futures with timeouts | no: delegates to a monitor and to futures |

## Results

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingCoercionHierarchyStaleTest` | `metabase.types.coercion-hierarchies` | `coercibleFromX ‖ defineX`, post `coercibleFromX` (10000 invocations) | FAIL (stale cache kept: false, false) | FAIL (NPE) | FAIL (NPE) | BUG-SC (F1) |
| `FindingCoercionHierarchyNilTest` | `metabase.types.coercion-hierarchies` | initial `coercibleFromX`; `coercibleFromX ‖ defineX`; post `coercibleFromX` | FAIL (NPE) | FAIL (NPE) | FAIL (NPE) | BUG-SC (F1) |
| `CoercionHierarchiesTest` | `metabase.types.coercion-hierarchies` | `defineX/defineY/coercibleFromX/coercibleFromY/coercibleToX`, 8 × 1000 random | FAIL (minimized: `coercibleFromY ‖ defineY` → NPE) | TIMEOUT ("Invalid interleaving found" in scenario 1, timed out while minimizing) | TIMEOUT (scenario 1) | BUG-SC (F1) |
| `LogThrottleTest` | `metabase.util.log.throttle/allow?` | `allowA/allowB`, 8 × 1000 random + `allowA ‖ allowA` | PASS (9 scenarios, 9000 invocations, fewest 1000, none exhausted) | TIMEOUT (2 scenarios done) | TIMEOUT (3 scenarios done) | NO-FINDING |
| `GlobalSystemTest` | `metabase.global-system.system` | `ensureStarted/value/reset/stop`, 4 custom scenarios × 5000 | FAIL: hang in scenario 1 (tool) | FAIL: internal NPE, then hang (tool) | TIMEOUT (scenario 1; OutOfMemoryError in the instrumentation) | TOOL-GAP |
| `DedupPriorityQueueTest` | `metabase.notification.send/DedupPriorityQueue` | `put(id,version)/take/size`, 8 × 1000 random + 1 custom | PASS (9 scenarios, 9000 invocations, fewest 1000, none exhausted) | FAIL: internal NPE, then hang (tool) | TIMEOUT (scenario 1) | NO-FINDING |

Logs: `out/logs/<Test>.<checker>.log`; the AOT run is `out/logs/MetabaseAot.aot.log`.

## Findings

### F1. `base-type-hierarchy` can return nil (callers throw a NullPointerException) or keep a stale hierarchy for good when a coercion strategy or a global `derive` races with it (`metabase.types.coercion-hierarchies`) — BUG-SC

- Tests: `tests/FindingCoercionHierarchyNilTest.kt` and `tests/FindingCoercionHierarchyStaleTest.kt` (random:
  `tests/CoercionHierarchiesTest.kt`). Logs: `out/logs/FindingCoercionHierarchyNilTest.classic.log`,
  `out/logs/FindingCoercionHierarchyStaleTest.classic.log` (and `.sc`/`.jmm`).
- Scenario and observed results. Nil symptom (the cache is already built; all three checkers):

  ```
  | coercibleFromX(): false                   |                 |
  | coercibleFromX(): NullPointerException #1 | defineX(): void |
  | coercibleFromX(): true                    |                 |
  #1: java.lang.NullPointerException: Cannot invoke "clojure.lang.IFn.invoke(Object)"
      at clojure.core$isa_QMARK_.invokeStatic(core.clj:5633)
  ```

  Stale symptom (empty cache; classic):

  ```
  | coercibleFromX(): false | defineX(): void |
  | coercibleFromX(): false |                 |
  ```

  In every sequential order the call after `defineX` returns true, and no call throws. `coercibleFromX` is
  `(isa? (base-type-hierarchy) :type/HuntText :Coercion/HuntX->Date)`, the expression of `types/is-coercible-from?`
  (`src/metabase/types/core.cljc:509`). `defineX` is
  `(define-types! :Coercion/HuntX->Date :type/HuntText :type/HuntDate)`.
- Explanation (`src/metabase/types/coercion_hierarchies.cljc`):
  - `base-type-hierarchy` (lines 71–80) checks the cache atom (line 74), rebuilds it under
    `(locking base-type-hierarchy*)` (lines 75–79), and returns a **second** read of the atom (line 80).
  - The writers do not take that lock. `define-types!` (lines 43–48) `swap!`s `strategy->allowed-base-types`.
    The atom's watch (lines 106–111) then runs `(reset! base-type-hierarchy* nil)` on the writer's thread. A change of
    the global hierarchy (any `derive` without an explicit hierarchy) does the same through the var watch
    (lines 95–102).
  - (a) **Nil**: the reader finds the cache built (line 74), or stores it itself (line 77). The invalidation lands
    before the read of line 80, so `base-type-hierarchy` returns nil. `(isa? nil …)` throws the NPE above. Classic
    trace: T1's deref at line 74 returns the map, then a switch; T2 runs all of `defineX`, its watch resets the atom;
    T1's final deref returns null.
  - (b) **Stale**: the rebuild reads `@strategy->allowed-base-types` (line 77) before the writer's `swap!` and stores
    its hierarchy after the watch's reset. The new strategy is then missing from the cache until some later change of
    the strategy map or of the global hierarchy. Classic trace: T1 reads `Atom#2` (still `{}`) at line 77, then a
    switch; T2's `defineX` swaps the map and resets the cache to nil; T1's `reset!` stores the hierarchy built from
    `{}`, and the post call reads it.
  - `effective-type-hierarchy` (lines 85–92, watch at lines 113–118) has the same code; it was not run separately.
  - Pure interleavings on `clojure.lang.Atom` (atomic accesses), no relaxed-memory behaviour needed: the classic
    checker shows both on real memory, and `sc`/`jmm` show the nil symptom.
- Contract:
  - line 66: ";; atom is nil => rebuild the hierarchy";
  - line 72, docstring of `base-type-hierarchy`: "The global hierarchy, with coercion strategies added as
    ancestors of their allowed base type(s).";
  - line 94: ";; rebuild coercion hierarchies if the global hierarchy changes";
  - line 104: ";; rebuild coercion hierarchies if the type map atoms change".

  The double-checked `locking` shows that concurrent callers are expected. Nil is the "rebuild" marker, never a
  hierarchy.
- Production reach:
  - Readers: `types/is-coercible-from?` and `is-coercible?`, called from field validation
    (`warehouse_schema/models/field.clj:198`), sync (`warehouse_schema/db.clj:76`) and the field API
    (`warehouse_schema_rest/api/field.clj:155`). `types/coercion-strategies` (`core.cljc:528–532`) reads both caches;
    with nil it silently returns no strategies instead of throwing.
  - Writers at run time: any first `derive` into the global hierarchy. 74 top-level `(derive :model/…)` forms in 34
    namespaces are run when a model namespace is first loaded. `models/resolution.clj` (lines 205–220) loads model
    namespaces lazily from `t2.model/resolve-model`, so this can happen while requests and sync run.
  - The window is a few instructions wide. The effect is a failed request or sync step (nil), or a coercion strategy
    rejected until the next hierarchy change (stale).
- Hardware: not run (no jcstress). This is a plain interleaving, already shown by the classic checker on real memory;
  a jcstress harness would need the Clojure runtime and the AOT namespace.
- Herd: not run (plain interleaving).
- Upstream: not found. Issues and PRs were searched for `base-type-hierarchy`, `coercion-hierarchies`, coercion with
  race/NullPointerException. The file was last changed in 0be7ef31cf (2025-10-17), before that in c27b676921 and
  df321754c7, and is unchanged on `master` at the pinned commit.
- Confidence: high that the behaviour is real; the failing interleavings are short and the code is unmodified. Low to
  medium for how often it happens in production: that needs a model namespace loaded for the first time while a
  coercion check runs. Making the watches take the lock does not help. A rebuild that returns its own result (not a
  second read), with a version or generation check before storing, would close both windows.

## Tool gaps and limitations met

- **CFG check of Clojure classes (penpot G2)**: "Jump edge must be produced by the last opcode of the source block".
  The affected classes run uninstrumented: Clojure-compiled classes of the tests' namespaces and `clojure.core$…`
  jar classes.
  - Classic runs: 0–2 classes per run. `sc`/`jmm` runs: 149–213 classes per run, because they transform many more
    classes.
  - Penpot's workaround (stripping unreachable code) was not applied.
  - In the classic F1 runs only two classes are affected:
    - `clojure.core$isa_QMARK_`;
    - `coercion_hierarchies$base_type_hierarchy$fn__480$fn__483`, the inner `for` that builds the pairs.
  - The racing accesses are in `clojure.lang.Atom` (Java, instrumented), called from instrumented functions. The
    classic evidence runs on real memory either way.
- **MethodTooLargeException**: `clojure.lang.AFn.applyToHelper` runs uninstrumented in every run (18 of 18).
- **OutOfMemoryError ("Java heap space") in `LincheckClassFileTransformer.doTransform`** (penpot G4): in all 12
  `sc`/`jmm` runs and in no classic run. `clojure.lang.RestFn` then runs uninstrumented (11 runs).
- **`sc` internal NullPointerException at thread start**: `ExecutionImpl.add` (`Execution.kt:198`) from
  `EventStructure.addThreadStartEvent` (`EventStructure.kt:1369`). After it, the execution "has hung", with one test
  thread inside `Injections.beforeReadField`:
  - `GlobalSystemTest.sc`: a `ConcurrentHashMap` lookup at `system.clj:103`;
  - `DedupPriorityQueueTest.sc`: a `HashMap` lookup in the protocol function at `send.clj:392`, perhaps penpot's G3
    (protocol cache under constant identity hashes).
  - Not reduced further (budget). Both `sc` FAILs are tool failures, not evidence.
- **Classic hang at a Clojure `locking`** (`GlobalSystemTest.classic`, scenario 1, `ensureStarted ‖ ensureStarted`):
  - T0 is blocked at `system$start_BANG_` (`system.clj:221`, the monitor of `mc/with-slot-lock`) with **no Lincheck
    frame** on its stack.
  - T1, which holds that monitor, is parked by the checker in `Injections.beforeReadField` inside the locked region
    (`system.clj:240`).
  - So the monitor acquisition was not intercepted, and the real monitor deadlocks with the checker's scheduler.
  - The real code cannot deadlock there: one reentrant monitor, no waits.
  - Not diagnosed further (budget): `start!` itself reported no transformation error.
- **`sc`/`jmm` too slow for Clojure code** (L26-like, maybe made worse by G4): TIMEOUT at 120 s with 0–3 scenarios
  done:
  - `LogThrottleTest`: `sc` 2, `jmm` 3;
  - `CoercionHierarchiesTest`: `sc` and `jmm` 0 (`sc` had found an invalid interleaving and was minimizing it);
  - `GlobalSystemTest` and `DedupPriorityQueueTest`: `jmm` 0.
- **Constant identity hash codes** (L31 fix) make `validator-cache` untestable: it is keyed by
  `System/identityHashCode`.

## Notes

- **Sections**: `system.clj` (lines 25–294) and `send.clj` (lines 316–455) were compiled as verbatim sections under a
  minimal `ns` form (`tests/resources/hunt/metabase_forms.clj`). Only F1's namespace matters for the finding, and it
  was compiled whole and unmodified.
- `hunt-compile` without arguments empties `out/classes`. After the AOT run, the tests were compiled one file at a
  time so that the 1171 AOT classes stayed.
- `DedupPriorityQueueTest` takes with a timeout of 0. The blocking `take` (`Condition.await`) was not exercised.
- The `GlobalSystemTest` scenarios are those its contract allows: `ensure-started!` during a running stop function
  throws by contract, so `stop` is only mixed with `ensureStarted` where nothing is running yet. With the classic
  hang in scenario 1, none of its four scenarios is a verdict.
- `metabase.util.log.throttle` reads `System/nanoTime`. With a one-hour interval, the outcome does not depend on the
  clock.
- By reading, without running:
  - `validator-cache` returns a cached success for any object that shares its 32-bit identity hash with a validated
    one. This is a sequential approximation, not a concurrency issue.
  - `mq.polling/periodically!` is documented for one thread.
- Proposal for the lead (not applied): the AOT-plus-sections loader (`tests/resources/hunt/metabase_forms.clj`,
  `tests/MetabaseAot.kt`) could go into `GUIDE-RUN3.md` §3 as the way to test single namespaces of large Clojure
  applications, together with penpot's stripping step.
