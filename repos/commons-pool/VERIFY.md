# Verification — apache/commons-pool (org.apache.commons:commons-pool2:2.13.1), run 2

Verifier's re-check of the testing agent's `RESULT.md`, `findings.json`, `tests/`, `out/logs/`, `explanations/F1.md`
and `stories/F1.json`. JDK 17. Four `hunt-run` calls, logs in `out/verify-logs/`. No herd7 or jcstress run:
F1 is an interleaving bug, and the library has no relaxed-order accesses.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `GenericKeyedObjectPool`: `returnObject` ∥ `invalidateObject` of one object both destroy it; the key's count goes to −1 and the key exceeds `maxTotalPerKey` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `returnObject`/`invalidateObject`/`destroy`/`create`/`deregister` in 2.13.1 and of the fixed `GenericObjectPool`; `classic` re-run FAIL with the same trace; real-JVM `forcedInterleaving` re-run with the same output; `GenericObjectPool` control re-run PASS; Javadoc of `KeyedObjectPool` and `GenericKeyedObjectPool`; POOL-419 (JIRA REST), its fix commit `078f7374` (GitHub), `POOL_2_X` and `master` sources, JIRA and GitHub PR searches |

Tool gaps of the agent (no verdict entries; names checked against `./LINCHECK-OPEN-DEFECTS.md`):

| Agent's tool gap | Defect | Re-check |
|---|---|---|
| T1: `sc`/`jmm` fail their replay on the `Instant` written by `DefaultPooledObject`'s constructor | **L15** — "Objects allocated in code the checker does not instrument change identity on replay" | Confirmed. My `sc` re-run fails the same way in the single-threaded initial `borrow`: `Expected to replay event with label [0, 316] Write(DefaultPooledObject@41::createInstant, 44) but got Write(DefaultPooledObject@41::createInstant, 113)` at `DefaultPooledObject.<init>(DefaultPooledObject.java:44)`, the field initialiser `createInstant = now()` → `systemClock.instant()` (lines 44, 276–277). Same shape as L15's `Duration.ofSeconds` and `ZonedDateTime.now()` cases. |
| T2: JDK class initialisation inside the first execution (worked around by `warmUpPools()`) | **L16** — "Objects the checker has not registered: … JDK class initialisers running in tested code" | Name matches. Not re-checked: the agent says the logs of those first runs were overwritten. |
| `LinkedBlockingDeque` `sc`/`jmm` TIMEOUT at 120 s | **L26** — "Lock-based code and CAS retry loops are slow under the experimental strategy" | Confirmed from the logs: both stop in scenario 1/8 with `status=TIMEOUT millis=120000`; `classic` ran 8 × 1000 invocations and passed. The deque is guarded by one `ReentrantLock`. Not re-run. |
| First `classic` run of F1 passed (before the raised loop settings) | possibly **L24** (b), loop bound | Not shown: that run logged no invocation count. Irrelevant to the verdict. |

## F1. `GenericKeyedObjectPool`: `returnObject` and `invalidateObject` of the same borrowed object both destroy it; the key then exceeds `maxTotalPerKey`

### Source (`sources/org/apache/commons/pool2/impl/GenericKeyedObjectPool.java`, 2.13.1)

- `returnObject` (lines 1586–1660) runs `markReturningState(p)` (line 1600; `BaseGenericObjectPool.java` 1353–1359:
  `synchronized (pooledObject)`, `ALLOCATED` → `RETURNING`), then `p.deallocate()` (line 1628; `DefaultPooledObject`
  lines 112–117, a `synchronized` method, `RETURNING` → `IDLE`). With `maxIdle > -1 && maxIdle <= idleObjects.size()`
  (line 1635; `maxIdlePerKey = 0`) it calls `destroy(key, p, true, NORMAL)` (line 1637). No monitor is held across
  these steps.
- `destroy` (lines 966–998) with `always = true` never checks whether the object is still the pool's: it takes the
  object's monitor only for the state read and the idle-deque removal (lines 972–980), then removes it from
  `allObjects` without looking at the result (line 982), sets it `INVALID` (line 983), calls
  `factory.destroyObject` (line 986) and decrements the key's `createCount`, increments `destroyedCount`, decrements
  `numTotal` (lines 988–990).
- `invalidateObject` (lines 1441–1453) looks the object up in `allObjects` (line 1443), takes its monitor and destroys
  it unless it is `INVALID` (lines 1447–1449).
- So an invalidation that looks the object up before line 982 and checks the state before line 983 of the return's
  `destroy` destroys it as well. `create` admits a new object while `createCount + 1 <= maxTotalPerKey`
  (lines 845–847), and `deregister` removes the key's deque when `numInterested == 0 && createCount == 0`
  (lines 933–946).
- Twin: `GenericObjectPool.returnObject` runs everything after the lookup inside `synchronized (p)`
  (`GenericObjectPool.java` line 1028), and its `invalidateObject` has the same `synchronized (p)` /
  `!= INVALID` check (lines 933–936), so it waits and then skips. Its `destroy` (lines 593–603) is just as
  unconditional as the keyed one; the monitor is the whole protection. The keyed `invalidateObject` has the same shape
  as the twin's, but the keyed `returnObject` did not get the monitor.

The agent's explanation matches the source line by line. The verifier's re-run trace
(`out/verify-logs/FindingKeyedReturnInvalidateTest.classic.log`, detailed trace) shows exactly these steps:
thread 1 is switched inside `register` of the return's `destroy` (line 968); thread 2 reads `IDLE` at line 1448 and
again at 974, calls `destroyObject`, `createCount` 1 → 0 at line 988, `numTotal` → 0; thread 1 reads `INVALID` at
line 974, calls `destroyObject` again, `createCount` 0 → −1, `destroyedCount` 2, `numTotal` −1 (lines 988–990). The
first final borrow raises `createCount` −1 → 0 (line 845), makes an object and `deregister` removes the deque
(`poolMap.remove`, line 946); the second final borrow creates a new deque (line 1511), `createCount` 0 → 1, and makes a
second live object: `borrow(): OVERFLOW`.

Sequentially, either order makes one of the two calls throw `IllegalStateException` (return first: the deque is gone,
`invalidateObject` throws "Object not currently part of this pool", line 1445; invalidate first: `returnObject` throws
"No keyed pool found under the given key.", line 1591), and the second final borrow throws `NoSuchElementException`.
`OVERFLOW` has no sequential explanation.

### Contract

- `GenericKeyedObjectPool.java:82`: "This class is intended to be thread-safe."
- `GenericKeyedObjectPool.java:1243–1245`: `maxTotalPerKey` is "the limit on the number of object instances allocated
  by the pool (checked out or idle), per key. When the limit is reached, the sub-pool is said to be exhausted."
- `KeyedObjectPool.java:316–321` (`returnObject`): "@throws IllegalStateException if an attempt is made to return an
  object to the pool that is in any state other than allocated (i.e. borrowed). Attempting to return an object more
  than once or attempting to return an object that was never borrowed from the pool will trigger this exception."
  In the forced run a borrowed object is refused with this exception, and the pool's own misuse detection
  is what the race defeats.
- What the interface says about the client: `KeyedObjectPool.java:149–154` "By contract, clients **must** return the
  borrowed object using `returnObject`, `invalidateObject`, or a related method …", and the class example
  (`KeyedObjectPool.java:41–44`) says "do not return the object to the pool twice" after invalidating. So calling both
  on one object is outside the documented usage pattern, but it is not forbidden, and `invalidateObject`
  (`KeyedObjectPool.java:262–280`) says nothing either way. `ObjectPool` has the same wording
  (`ObjectPool.java:37`, `102–104`).
- Maintainers' position on exactly this race in the twin class: POOL-419 ("GenericObjectPoolConfig getNumActive return
  negative value"; "Calling returnObject and invalidateObject on the same pooled object from two different threads is
  causing getNumActive to return negative value"), status Resolved, resolution **Fixed**, fix version **2.13.0**,
  affects 2.12.0. Phil Steitz, 2025-05-22: "In 078f737490805b38b8993287c6b3bcfbd27332da, I committed a fix for this in
  the 2_X branch. … My fix was to fully synchronize returnObject on the pooled object's monitor. … I thought about
  recommending WONT_FIX for this issue because having multiple client threads invoke pool lifecycle methods on the
  same pooled object concurrently could be viewed as violating the API contract. But we don't explicitly disallow this
  anywhere, so we need to address these kinds of issues when they are reported."
  Earlier precedent: POOL-231 ("GOP, GKOP invalidateObject is not threadsafe", fixed in 2.0) added the
  `synchronized (p)` / `!= INVALID` guard to both pools for concurrent invalidations of one object; Phil Steitz:
  "I will try to get a similar fix for GKOP, which I am sure has the same problem."
- Conclusion: the maintainers accept concurrent lifecycle calls on one object as something the pools must survive,
  and fixed this race in the twin class with the same Javadoc. The keyed pool's copy is a bug by the same standard.
  Its effect is worse than POOL-419's negative `getNumActive`: the per-key cap is exceeded and a borrowed object is
  lost.

### Evidence independent of Lincheck's memory model

- `classic` (interleavings only, all accesses are monitors, locks and atomics): FAIL. Agent's log
  `out/logs/FindingKeyedReturnInvalidateTest.classic.log` (after 10 invocations) and my re-run
  `out/verify-logs/FindingKeyedReturnInvalidateTest.classic.log` (`status=FAIL millis=18204`, same results table and
  trace).
- Real JVM, no checker: `forcedInterleaving` (plain JUnit; a `DefaultPooledObject` subclass, returned by the
  factory's `wrap`, runs the invalidation in a second thread right after `super.deallocate()` and joins it; the
  override is not `synchronized`, so the window is the pool's own window between lines 1628 and 983). My re-run
  (`out/verify-logs/FindingKeyedReturnInvalidateTest.forcedInterleaving.log`, `status=PASS`, the method asserts the
  bug) prints, as in the agent's log:
  `FORCED keyed: destroyObject calls for one object=2, destroyedCount=2, createdCount=3, third borrow=returned an object, live objects above maxTotalPerKey=1: true`
  and `FORCED keyed: returnObject(second) -> IllegalStateException: Returned object not currently part of this pool`.
  The same hook on `GenericObjectPool`: `destroyObject calls=1, destroyedCount=1, third borrow=NoSuchElementException,
  overflow=false`. The hook is a test device to hit the window deterministically; it does not change the pool's code
  path (the classic checker found the same window without it).
- Control: `ControlPoolReturnInvalidateTest.classic` (same scenario on `GenericObjectPool`): my re-run PASS in 85 s
  (`out/verify-logs/ControlPoolReturnInvalidateTest.classic.log`; no invocation count printed because I did not set
  `-Dlincheck.logLevel=INFO`; the agent's run logged "Iteration finished: 10000 invocations run").
- Checker artefacts (§B1/§B3): none. No relaxed accesses are involved; the `sc`/`jmm` failures of this test are
  L15 in the initial borrow and are not used as evidence.

### Upstream

- Not reported for `GenericKeyedObjectPool`. JIRA searches (`project = POOL`, `invalidateObject` /
  `GenericKeyedObjectPool` since 2024; `returnObject` + `invalidate`, keyed + negative/`maxTotalPerKey`,
  `createCount`) list POOL-419, POOL-424, POOL-420, POOL-431 (open, `GenericObjectPool` replenishment), POOL-411,
  POOL-391, POOL-231, POOL-213 — none about the keyed `returnObject`/`invalidateObject` race. GitHub PR search:
  only #385 ("[POOL-419] Add failing tests for POOL-419.", closed) and #454 (POOL-431, `GenericObjectPool`).
- Fix commit `078f737490805b38b8993287c6b3bcfbd27332da` (2025-05-22, "JIRA: POOL-419. Add sync on pooled object in GOP
  returnObject to handle concurrent return/invalidate by client threads.") touches only `GenericObjectPool.java` and
  `TestGenericObjectPool.java`.
- `GenericKeyedObjectPool.returnObject` on `POOL_2_X` (lines 1588–1662) and on `master` (pool3,
  `org/apache/commons/pool3/impl/GenericKeyedObjectPool.java`) has no `synchronized (p)`; `destroy` is unchanged
  (fetched 2026-12-08). 2.13.1 is the newest release on Maven Central.

### Severity: high

`borrowObject` hands out an object for a key that is at its `maxTotalPerKey` cap instead of throwing
`NoSuchElementException`, the factory's `destroyObject` runs twice on one object, the per-key and total counts stay
one too low, and the pool drops the deque of a borrowed object, so its `returnObject` throws and the object is never
tracked or destroyed by the pool again (a leaked resource). Resource limit exceeded and lost accounting, not lost or
corrupted user data.

### Explanation and story

`explanations/F1.md` and `stories/F1.json` checked against the sources and the logs: every line number is correct
and every value (counts 1 → 0 → −1 → 0 → 1, two `destroyObject` calls, three created objects) matches the trace and
the forced run. Edits: the POOL-419 fix commit and the unchanged `POOL_2_X`/`master` code added; the window sentence
corrected (the return holds the monitor in the short block of lines 972–980); one sentence on the interface's
usage pattern added to the contract paragraph. `--check-story`: 10 steps, 0 problems.

Not tested, by reading only (same root cause): with `maxIdlePerKey > 0` the same window lets `returnObject` add the
object the invalidation has just destroyed to the idle deque (lines 1641–1646); a later borrow skips it because
`allocate()` fails on an `INVALID` object.

## Runs made by the verifier

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-run repos/commons-pool FindingKeyedReturnInvalidateTest classic 120` | FAIL, 18204 ms (`borrow(): OVERFLOW`) | `out/verify-logs/FindingKeyedReturnInvalidateTest.classic.log` |
| 2 | `hunt-run repos/commons-pool FindingKeyedReturnInvalidateTest forcedInterleaving 120` | PASS (asserts the double destroy), 931 ms | `out/verify-logs/FindingKeyedReturnInvalidateTest.forcedInterleaving.log` |
| 3 | `hunt-run repos/commons-pool FindingKeyedReturnInvalidateTest sc 120` | FAIL, 35578 ms — L15 replay error in the initial `borrow`, not the bug | `out/verify-logs/FindingKeyedReturnInvalidateTest.sc.log` |
| 4 | `hunt-run repos/commons-pool ControlPoolReturnInvalidateTest classic 150` | PASS, 85189 ms | `out/verify-logs/ControlPoolReturnInvalidateTest.classic.log` |
