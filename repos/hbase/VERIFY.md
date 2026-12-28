# apache/hbase — verification (run 2)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `IdLock.isHeldByCurrentThread` returns `true` after the caller released the id (BUG-SC) | REAL-BUG (BUG-SC, critical) | `IdLock.java` 43, 77–113, 179–207 read; classic/sc/jmm re-run (all FAIL, same result); `ProcedureExecutor.java`, `RootProcedureState.java` at `rel/2.6.7` fetched and read; caller's pattern reproduced with the real `IdLock` (classic and sc FAIL: lost update); JIRA, GitHub, `master` checked |
| Tool gap: `KeyLockerTest` sc/jmm replay error (`WeakReference` enqueued by the GC) | not a finding (no key) | logs read; closest catalogued defect is L20, not L15 or L29 (below) |

## F1. `IdLock.isHeldByCurrentThread` returns `true` to a thread that has released the id while another thread waits for it; ProcedureExecutor's rollback then skips the execution lock

**Source** (`sources/org/apache/hadoop/hbase/util/IdLock.java`, 2.6.7). The agent's reading is right.
`Entry` has plain `numWaiters`, `locked`, `holder` (lines 51–53), all accessed under the entry's monitor.
`getLockEntry` creates `new Entry(id, currentThread)` with `locked = true` (lines 52, 77) and returns it when its
`putIfAbsent` wins (lines 79, 113); a loser waits under the monitor (lines 80–85) and on wake-up sets
`locked = true; holder = currentThread` (lines 103–105).
`releaseLockEntry` sets `locked = false` (line 186) and, if `numWaiters > 0`, only notifies (line 188); the entry stays
in the map and `holder` is not cleared.
`isHeldByCurrentThread` does `map.get(id)` (line 200) and returns `currentThread.equals(entry.holder)` under the monitor
(lines 204–205); `locked` is never read. Between the release and the waiter's re-acquisition of the monitor, the
releasing thread gets `true`. No memory-model component: every access is under the same monitor.

**Contract.** `IdLock.java:196`: "Test whether the given id is already locked by the current thread."
After the release the id is not locked by anybody (`locked == false`) and the waiter is about to take it.
`IdLock` is `@InterfaceAudience.Private` (line 43), so the finding stands through HBase's own caller.

**The caller can reach the window.** GitHub code search finds one production caller of `IdLock.isHeldByCurrentThread`:
`ProcedureExecutor.getLockEntryForRollback` (`hbase-procedure`, `rel/2.6.7`, `ProcedureExecutor.java:1511-1529`;
`WALProcedureStore`'s hit is `ReentrantLock.isHeldByCurrentThread`). It takes the procedure's lock only if
`isHeldByCurrentThread` answers `false`: "Returning null means we have already held the execution lock" (line 1511),
"the lock here is necessary to prevent race between us and the force update thread" (lines 1518–1519).
It is *not* always called before the first release or only after an acquire:
- `executeNormalRollback` (lines 1577–1628) calls it once per entry of the rollback stack and releases in `finally`
  (lines 1623–1626) before the next entry. `RootProcedureState.addRollbackStep` adds one entry per executed step
  (`RootProcedureState.java:179-181`, called from `ProcedureExecutor.java:1857`), and a state-machine procedure's
  steps are consecutive (the `do … while (reExecute)` loop, lines 1780–1888, adds a step at line 1857 on every
  pass that needs persistence, line 1852; a procedure that returns itself is re-executed at once, lines 1812–1817). So for a procedure whose lock the worker does not hold
  (the root, or a sibling of the failed procedure: the worker holds only its own procedure's lock, line 2108, and the
  rollback runs in `executeProcedure`'s `while (procStack.isFailed())` loop, lines 1414–1419, 1489), the worker
  releases the id and immediately asks `isHeldByCurrentThread` for the same id.
- `executeRollback` does it again for the root after the loop (line 1663), right after the loop's last entry, which is
  the root's first step.

If the force update thread is blocked in `forceUpdateProcedure` → `getLockEntry(procId)` (line 281) at that release,
the entry stays in the map with the worker as `holder`, and the worker's next `isHeldByCurrentThread` answers `true`
whenever it enters the monitor before the notified thread has been woken and re-entered it. The worker then runs
the rollback step without the lock while the force update thread takes it and calls `store.update(proc)` (line 306).
That is exactly the race of HBASE-21351 (fixed 2.0.3/2.1.2/2.2.0, commit 62fe365934, which added `holder`,
`isHeldByCurrentThread` and the check in the rollback path, later moved into `getLockEntryForRollback`): "So we may change the state of a procedure without holding its
procExecutionLock when rolling back. This means we may persist an intermediate state of a procedure and cause
corruption when loading procedures."

**Evidence without Lincheck's memory model.** `classic` fails (re-run). The verifier's
`tests/FindingIdLockRollbackPatternTest.kt` copies `getLockEntryForRollback`, a two-step rollback loop and
`forceUpdateProcedure` around the real `IdLock`, each critical section incrementing a plain counter:
`rollbackTwoSteps() || forceUpdate()`, then `state()` returns 2 instead of 3 under `classic` and `sc`. The classic
trace: worker step 1 locks id 2; the force update thread waits; the worker releases; `getLockEntryForRollback(2)`
returns `null`; the worker reads the counter (1); the force update thread wakes, holds id 2, writes 2; the worker writes 2.

**Checker artefacts.** None. All objects are created inside the scenario; the static slf4j logger is initialised in the
companion `init` and is not used on this path (`LOG.warn` runs only when the releaser is not the holder, line 182);
no JDK-internal read is involved; the interleaving is reproduced by the classic checker and explained from the source.

**Upstream.** Not found. HBase JIRA (REST, JQL `text ~`): `isHeldByCurrentThread` (2 unrelated hits, HBASE-3845,
HBASE-2964), `getLockEntryForRollback` (0), `IdLock` + `holder` (0), `procExecutionLock` (HBASE-21291, HBASE-21351,
HBASE-21254: none about a stale holder), summary `IdLock` (HBASE-7160, -13903, -21292, -22706: other defects).
GitHub pull requests (`IdLock isHeldByCurrentThread`, `IdLock holder`): 0. `master` has the same
`IdLock.releaseLockEntry`/`isHeldByCurrentThread` (lines 170–215 identical to 2.6.7) and the same
`getLockEntryForRollback` (`ProcedureExecutor.java:1554-1561` on `master`).

**Severity: critical.** By itself the wrong answer is a status query (medium), but `IdLock` is internal and its one
caller turns the wrong `true` into a rollback step that runs without the procedure's execution lock while the force
update thread holds it: mutual exclusion broken, shown by the caller-pattern test, with the corruption HBASE-21351
describes as the consequence. It needs a concurrent force update of a procedure being rolled back (rare in
practice); the full `ProcedureExecutor` was not run.

**Explanation and story.** `explanations/F1.md`: line numbers checked against `sources/` and the fetched
`rel/2.6.7` files; brief updated (internal class, caller effect); the unverified "it was not run" paragraph replaced by
a section on the procedure executor with the caller code, the HBASE-21351 quote and the verifier's reproducer.
`stories/F1.json`: values match the classic log; outcome reworded ("three operations"); `--check-story`: 7 steps,
0 problems.

## Tool gap: `KeyLockerTest` under `sc`/`jmm` (no verdict key)

The logs (`out/logs/KeyLockerTest.{sc,jmm}.log`) show `Expected to replay event with label [0, 25]
Read^req(WeakObjectPool@6::purgeLock) but got Read^req(WeakObjectPool@6::referenceCache)` at `ObjectPool.purge`
(`ObjectPool.java:124`; the recorded execution went to `purgeLock.unlock()`, line 127, because `staleRefQueue.poll()`
returned `null`, line 120–122), then the cascade and "Wow! You've caught a bug in Lincheck". `classic` passes.
Nothing was being reported before the error (no "Invalid execution results", no "Non-determinism found"), so it
happened while the exploration replayed a prefix.

Catalogued defect that fits: **L20** ("Static state survives from one explored execution to the next"):
"State that one execution leaves behind, and that the checker does not restore, is seen by the next execution. The
replayed events then differ from the recorded ones", root cause "Nothing restores … State that uninstrumented code
changes", and later executions run on the first invocation's objects through cached initial values. The
`ReferenceQueue` of the pool is `java.lang.ref` state (not instrumented, L21) that the GC's reference handler fills
with the discarded `WeakReference`; L21's "Clearing by the GC is not modelled at all" is why it is outside the model.
Not **L15**: no object changes identity (the same `WeakObjectPool@6`); the replay takes another branch. Not **L29**:
L29 is the extra replay that collects the trace of an already found failure. The L20 entry does not name GC/weak
references as a source; the lead may want to add this case to it.

## Runs made by the verifier

All with `HUNT_LOG_DIR=repos/hbase/out/verify-logs`; 6 `hunt-*` calls, no jcstress, no herd.

| Call | Result |
|---|---|
| `bin/hunt-compile repos/hbase` (adds `tests/FindingIdLockRollbackPatternTest.kt`) | compiled 7 files |
| `hunt-run FindingIdLockRollbackPatternTest classic 120` | FAIL, `state(): 2` (63 s) — `verify-logs/FindingIdLockRollbackPatternTest.classic.log` |
| `hunt-run FindingIdLockStaleHolderTest classic 120` | FAIL, `held(): true` (9 s) — `verify-logs/FindingIdLockStaleHolderTest.classic.log` |
| `hunt-run FindingIdLockStaleHolderTest sc 120` | FAIL, `held(): true` (17 s) — `verify-logs/FindingIdLockStaleHolderTest.sc.log` |
| `hunt-run FindingIdLockStaleHolderTest jmm 120` | FAIL, `held(): true` (23 s) — `verify-logs/FindingIdLockStaleHolderTest.jmm.log` |
| `hunt-run FindingIdLockRollbackPatternTest sc 120` | FAIL, `state(): 2` (29 s) — `verify-logs/FindingIdLockRollbackPatternTest.sc.log` |

Upstream files fetched with GET (kept in `upstream-dl/`): `ProcedureExecutor.java`, `RootProcedureState.java`,
`Procedure.java` at `rel/2.6.7`; `IdLock.java`, `ProcedureExecutor.java`, `WALProcedureStore.java` at `master`;
JIRA search results in `upstream-dl/jira/`.
