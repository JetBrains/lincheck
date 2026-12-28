# apache/commons-pool — org.apache.commons:commons-pool2:2.13.1

JDK 17. Lincheck 64b0c39d (kit build). 16 of the 18 `hunt-*` calls were used.

## Scope
The library has no relaxed-order accesses at all: the grep of `GUIDE.md` §3a (`lazySet`, `VarHandle`, `Unsafe`,
field updaters, …) over `sources/` finds nothing. Its shared state is `volatile` configuration fields, `Atomic*`
counters, `ConcurrentHashMap`s, `synchronized` blocks on the pooled objects and on `makeObjectCountLock`, a
`ReentrantReadWriteLock` around the keyed pool's key map, and a lock-based deque. The non-volatile fields are lock-guarded
(`// @GuardedBy` in the source); the only unguarded read of one is `makeObjectCount` in `getStatsString()` (statistics).
So `jmm` cannot differ from `sc` in this library except through checker defects, and the hunt is for interleaving bugs:
`classic` is the checker that matters here (addendum B2).

Chosen, in this order:
1. `GenericKeyedObjectPool` — per-key `ObjectDeque`s that are created and dropped by `register`/`deregister`, two
   counters (`createCount` per key, `numTotal`), and the object state machine; the brief and the changelog point to
   earlier races here (POOL-391, POOL-411).
2. `GenericObjectPool` — the same lifecycle with one deque; POOL-419 (2.13.0) fixed a `returnObject`/`invalidateObject`
   race there.
3. `LinkedBlockingDeque` (package-private) — the pool's own copy of the Harmony/JSR166 deque, one `ReentrantLock`.
4. `DefaultPooledObject` is exercised through both pools (its transitions are `synchronized` methods), not alone.

Configuration of every pool test: `blockWhenExhausted = false` (no `Condition.await`, no wall-clock timeouts),
`jmxEnabled = false` (the platform MBean server is a JVM-global registry), an explicit `DefaultEvictionPolicy` (the
default is loaded by reflection), no evictor, `collectDetailedStatistics = false`. Results are strings, never pooled
objects: the factory flags a borrowed object that it has already destroyed (`DESTROYED`) and more live objects than the
cap (`OVERFLOW`, counted as `makeObject` minus first `destroyObject` per object). `maxIdle`/`maxIdlePerKey` are unlimited
in the random tests: the check-then-act races on the idle count are known upstream (POOL-413, open; POOL-426, closed as
fixed, although `addObject` of 2.13.1 still checks and then adds).

Left out: `SoftReferenceObjectPool` (soft references and a `ReferenceQueue`, GC-driven); the `PoolUtils` wrappers
(one `ReentrantReadWriteLock` around a pool; the eroding wrappers are wall-clock driven); the `proxy` package
(`java.lang.reflect.Proxy`/cglib, addendum B3); the evictor, `EvictionTimer` and abandoned-object removal (timer threads,
static state, wall clock); blocking `borrowObject` (`takeFirst`/`pollFirst(timeout)` on conditions); `getNumActive()`
(two separate size reads, statistics); `close()`.

The first run tested no copy of these structures (`data/findings.json`, `data/rejected-candidates.json`).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingKeyedReturnInvalidateTest | org.apache.commons.pool2.impl.GenericKeyedObjectPool | custom: borrow; returnObject ∥ invalidateObject of that object; borrow, borrow | FAIL | FAIL (tool gap T1) | FAIL (tool gap T1) | BUG-SC (F1) |
| FindingKeyedReturnInvalidateTest.forcedInterleaving | GenericKeyedObjectPool, GenericObjectPool | plain JUnit, two real threads, interleaving forced through `deallocate()` | PASS (asserts the double destroy) | — | — | BUG-SC (F1) reproduced |
| ControlPoolReturnInvalidateTest | org.apache.commons.pool2.impl.GenericObjectPool | the F1 scenario on the non-keyed pool | PASS (10,000 invocations) | not run | FAIL (tool gap T1) | NO-FINDING |
| GenericObjectPoolTest | org.apache.commons.pool2.impl.GenericObjectPool | borrow, returnObject, invalidateObject, addObject, clear, getNumIdle; 8 random × 1000 | PASS | not run (T1) | not run (T1) | NO-FINDING (first version WRONG-TEST, fixed) |
| GenericKeyedObjectPoolTest | org.apache.commons.pool2.impl.GenericKeyedObjectPool | borrow, returnObject, invalidateObject, addObject, clear(key), getNumIdle(key); 4 random × 300 | PASS (first version 8 × 1000: TIMEOUT) | not run (T1) | not run (T1) | NO-FINDING |
| LinkedBlockingDequeTest | org.apache.commons.pool2.impl.LinkedBlockingDeque | offerFirst/Last, pollFirst/Last, peekFirst/Last, removeFirstOccurrence, size; capacity 2; 8 random × 1000, 3 operations per thread | PASS | TIMEOUT (120 s) | TIMEOUT (120 s) | NO-FINDING |

Random scenarios: 2 threads × 2 operations (3 for the deque), 1–2 before, 1 after. Every PASS above was checked for the
number of explored invocations (`-Dlincheck.logLevel=INFO`, "Iteration finished: N invocations run" in the logs), because
of the one-invocation false PASS of defect L24b. For the pool tests `sc`/`jmm` were run only where they show the tool gap
(T1): both fail in the single-threaded initial `borrowObject` already, so their result says nothing about the pools.

## Findings

### F1. `GenericKeyedObjectPool`: `returnObject` and `invalidateObject` of the same object both destroy it; the key then exceeds `maxTotalPerKey` — BUG-SC
- Test: `tests/FindingKeyedReturnInvalidateTest.kt`; logs: `out/logs/FindingKeyedReturnInvalidateTest.classic.log`
  (FAIL after 10 invocations), `out/logs/FindingKeyedReturnInvalidateTest.forcedInterleaving.log`.
  Explanation: `explanations/F1.md`; state diagram: `stories/F1.json`.
- Scenario and results (classic; `maxTotalPerKey = 1`, `maxIdlePerKey = 0`, `maxTotal = -1`; `ret`/`invalidate`
  swallow `IllegalStateException`, since which of the two reports the conflict is irrelevant):

  | Thread 1 | Thread 2 |
  |---|---|
  | borrow(): ok | |
  | ret(): void | invalidate(): void |
  | borrow(): ok | |
  | borrow(): OVERFLOW | |

  Sequentially, one of `returnObject`/`invalidateObject` finds the object gone, the key's count goes 1 → 0, the first
  final borrow creates an object and the second throws `NoSuchElementException` ("Pool exhausted"). Here the second
  final borrow creates a second live object for a key capped at one.
- Explanation (`GenericKeyedObjectPool.java`): `returnObject` does not hold the object's monitor across the return.
  After `deallocate()` (line 1628, object `IDLE`) it calls `destroy(key, p, true, …)` (line 1637) when
  `maxIdlePerKey <= idleObjects.size()` (line 1635). `invalidateObject` takes the monitor and destroys the object
  unless it is `INVALID` (lines 1447–1449). An invalidation between the return's `deallocate()` and its
  `toDestroy.invalidate()` (line 983) passes that check. `destroy` with `always = true` (lines 972–990) then runs a
  second time: `factory.destroyObject` twice, the key's `createCount` and `numTotal` decremented twice (lines 988, 990).
  With `createCount` at −1, `create` admits an extra object (lines 845–847), and `deregister` drops the key's deque
  while an object of it is still borrowed (lines 933–946), so that object is forgotten. All accesses are atomics,
  monitors and locks: a plain interleaving, no memory-model effect. The classic trace switches threads once, inside
  the return's `register` call of `destroy` (line 968).
- `GenericObjectPool` was fixed for the same race (POOL-419, 2.13.0): its `returnObject` runs inside
  `synchronized (p)` (`GenericObjectPool.java`, line 1028), so the invalidation waits and sees `INVALID`
  (lines 933–934). `ControlPoolReturnInvalidateTest` (same scenario, `maxTotal = 1`, `maxIdle = 0`) passes 10,000
  explored interleavings; the forced JUnit control destroys the object once.
- Real JVM: `forcedInterleaving` (plain JUnit, no checker) lets the pooled object's `deallocate()` start the invalidating
  thread and wait for it, i.e. the window above. Output: `destroyObject calls for one object=2, destroyedCount=2,
  createdCount=3, third borrow=returned an object, live objects above maxTotalPerKey=1: true`, and
  `returnObject(second) -> IllegalStateException: Returned object not currently part of this pool` for a borrowed
  object. The control on `GenericObjectPool`: `destroyObject calls=1, third borrow=NoSuchElementException`.
  (Forcing the window from a `PooledObject` subclass is a test device; the window itself is in the pool's code and is
  what the classic checker found without it.)
- Contract: "This class is intended to be thread-safe." (`GenericKeyedObjectPool.java:82`); `maxTotalPerKey` is "the
  limit on the number of object instances allocated by the pool (checked out or idle), per key" (lines 1243–1244);
  `returnObject` throws `IllegalStateException` "if an attempt is made to return an object to the pool that is in any
  state other than allocated (i.e. borrowed)" (`KeyedObjectPool.java:316–318`), yet a borrowed object is refused.
  Whether returning and invalidating one object at the same time is legal is not stated. For POOL-419 the maintainer
  (Phil Steitz) wrote: "having multiple client threads invoke pool lifecycle methods on the same pooled object
  concurrently could be viewed as violating the API contract. But we don't explicitly disallow this anywhere, so we
  need to address these kinds of issues when they are reported", and fixed it for `GenericObjectPool`.
- Hardware: not needed (interleaving bug); reproduced on this JVM by the forced test.
- Upstream: not found. POOL-419 (https://issues.apache.org/jira/browse/POOL-419, fixed in 2.13.0) covers only
  `GenericObjectPool`. `GenericKeyedObjectPool.returnObject` is unchanged on the `POOL_2_X` branch and on `master`
  (pool3) as of 2026-12-08. A JIRA search for `invalidateObject` / `GenericKeyedObjectPool` issues found no report of
  this race (closest: POOL-391 and POOL-411, other keyed-pool races, both fixed).
- Confidence: high that the behaviour is real (classic trace, deterministic two-thread reproduction, source reading
  agree). Medium that the maintainers treat it as a bug: the trigger is a client calling two lifecycle methods on one
  object at once, but the POOL-419 precedent says they do.

## Tool gaps and limitations met
- **T1 (sc/jmm): `java.time.Instant` objects change identity on replay** (defect L15). `DefaultPooledObject` writes
  `createInstant = systemClock.instant()` in its constructor, and both pools call `Instant.now()` in `borrowObject` and
  `create`. The event-structure checker fails its replay in the single-threaded initial `borrowObject`: "Expected to
  replay event … Write(DefaultPooledObject@41::createInstant, 44) but got Write(DefaultPooledObject@41::createInstant,
  113)" (`out/logs/FindingKeyedReturnInvalidateTest.sc.log:17`, `.jmm.log:17`;
  `out/logs/ControlPoolReturnInvalidateTest.jmm.log:17`). No `Alloc` event of an `Instant` appears in the graphs: the
  instants are allocated in code the checker does not track. Lincheck makes only `System.nanoTime` and
  `System.currentTimeMillis` deterministic (`DeterministicTimeMethodDescriptor.kt`, line 20), not `Instant.now()`. Every
  pool test is therefore unusable under `sc`/`jmm`; the pools were tested with `classic`, where real time does not change
  the control flow of the tested configuration (no blocking, no evictor, no statistics).
- **T2 (sc/jmm): JDK class initialisation inside the first execution** (defect L16). Before the warm-up, the first
  `sc`/`jmm` runs of `FindingKeyedReturnInvalidateTest` failed with "Expected to replay event … Alloc(KeyValueHolder@43)
  but got Write(DefaultPooledObject@41::systemClock, 150)": `Clock.systemUTC()` initialised `java.time.ZoneId`'s tables
  in the first execution only. `warmUpPools()` (`tests/PoolFixtures.kt`) now runs every pool path once before the
  checker starts; T1 remained. Those first logs were overwritten by the re-run.
- **classic, first run of the finding test: PASS.** With the default loop settings (and before the warm-up) `classic`
  passed the scenario in 17 s; with `loopIterationsBeforeThreadSwitch = 300`, `loopBound = 300` and the warm-up it fails
  after 10 invocations. The likely cause is defect L24b (a loop of 10 or more iterations outside the parallel part ends
  the classic exploration after one invocation), but that first run logged no invocation count, so this is not shown.
  All pool tests use the raised settings.
- `LinkedBlockingDequeTest`: `sc` and `jmm` TIMEOUT at 120 s in the first random scenario (lock-heavy code with three
  operations per thread, addendum B3); `classic` explored 8 × 1000 invocations.
- `GenericKeyedObjectPoolTest`, first version (8 × 1000, 2 operations before): `classic` TIMEOUT at 240 s in the second
  scenario (`out/logs/timeout-first/GenericKeyedObjectPoolTest.classic.log`). The rerun (4 × 300, no minimization)
  passed in 179 s, about 150 ms per invocation, so the timeout was cost, not a hang.

## Notes
- WRONG-TEST, fixed: the first `GenericObjectPoolTest.borrow` published the object to its slot before checking
  whether the factory had destroyed it, so the other thread's `invalidate` of that slot could run in between and the
  borrow reported `DESTROYED` (`out/logs/wrong-test/GenericObjectPoolTest.classic.log`). The check now runs before the
  object is published.
- The random pool tests use correct client usage only (each borrowed object goes to exactly one return or invalidate,
  taken atomically from its slot). The same-object race of F1 is tested only in the custom scenarios.
- `GenericKeyedObjectPoolTest` explored 4 random scenarios only (cost); its coverage of parallel return/invalidate is
  thin.
- Not tested, by reading only: with `maxIdlePerKey > 0`, the same window lets `returnObject` put the object that the
  invalidation has just destroyed back into the idle deque (lines 1641–1646), with the counters already decremented.
- Kit pitfall for libraries using `java.time`: see T1; a test cannot inject a clock into `DefaultPooledObject` or the
  pools.
