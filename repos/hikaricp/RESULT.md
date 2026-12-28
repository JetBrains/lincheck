# brettwooldridge/HikariCP — com.zaxxer:HikariCP:7.1.0

Scout pass: 12 `hunt-*` calls (listed under Notes), JDK 17.
Everything called a finding below is a *candidate* for the lead to re-verify.

## Scope
HikariCP 7.1.0 uses no relaxed access mode at all
(no `lazySet`, `VarHandle`, `Unsafe`, `weakCompareAndSet`: `grep` over `sources/` finds nothing);
its concurrency is `volatile` fields, atomics, `synchronized` and `java.util.concurrent`.
Relaxed memory can therefore matter only where two threads share a plain field.
Chosen:

- `com.zaxxer.hikari.util.ConcurrentBag`, with the pool's own entry class `com.zaxxer.hikari.pool.PoolEntry`
  (state: a `volatile int` behind an `AtomicIntegerFieldUpdater`).
  Contract, class Javadoc: "a specialized concurrent bag … It uses ThreadLocal storage when possible to avoid locks,
  but resorts to scanning a common collection … It is a "lock-less" implementation";
  method Javadoc: borrow returns "a borrowed instance from the bag or null if a timeout occurs",
  remove "should only be called with objects obtained by `borrow(long, TimeUnit)` or `reserve(T)`".
  Every access is volatile or atomic (GUIDE §3a.4):
  one test class, including the `SynchronousQueue` hand-off the brief asked about.
- The statement tracking of a pooled connection: `PoolEntry.openStatements`,
  a `com.zaxxer.hikari.util.FastList` ("Fast list without range checking", no thread-safety promise of its own)
  that `ProxyConnection` guards with its own monitor.
  Reading the source showed that the list belongs to the pooled connection while the monitor belongs to the handle;
  tested through the public API only (`HikariConfig`, `HikariDataSource`, `java.sql`), one thread per handle.
- `com.zaxxer.hikari.pool.ProxyLeakTaskFactory`: the plain field `long leakDetectionThreshold`,
  written by the housekeeper thread and read twice by every `getConnection()` —
  the only shared plain field that can be driven without a running pool (GUIDE §3a.2).

Left out:
`FastList` on its own (not thread-safe by contract);
`SuspendResumeLock` (a thin wrapper around a fair `java.util.concurrent.Semaphore`, no state of its own);
`HikariPool` as a whole (three thread pools, wall-clock housekeeping) —
its plain shared fields are listed under Notes, untested;
`HikariConfig` / `HikariDataSource`
(volatile fields, an `AtomicReference`, double-checked locking on a `volatile` field);
`PoolStats` and the metrics trackers (statistics; they need third-party libraries);
`ConcurrentBag.values(...)`, `getCount`, `getStateCounts`, `getWaitingThreadCount` under concurrency
(snapshots and statistics).

## Results
All classes use custom scenarios only (`iterations(0)`).
"ERROR" = the event-structure checker stopped with an internal error (the script prints `status=FAIL`);
see "Tool gaps".

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| com.zaxxer.hikari.pool.ConcurrentBagTest | com.zaxxer.hikari.util.ConcurrentBag (entries: com.zaxxer.hikari.pool.PoolEntry) | add, borrow(0), borrow(1 ms, waits for the hand-off), requite, reserve, unreserve, remove; 9 scenarios, ≤ 600 executions each | not run | not run | PASS (169 s) | NO-FINDING |
| com.zaxxer.hikari.pool.ConcurrentBagTest, first version (bag built by the first actor; `notes/`) | same | the same 9 scenarios | PASS | ERROR (T3) | ERROR (T3) | TOOL-GAP |
| FindingStaleCloseStatementLeakTest | com.zaxxer.hikari.HikariDataSource → com.zaxxer.hikari.pool.ProxyConnection, PoolEntry.openStatements (com.zaxxer.hikari.util.FastList) | closeAgain ∥ session (statement left open) | FAIL | ERROR (T2) | ERROR (T2) | BUG-SC candidate (F1); TOOL-GAP for sc/jmm |
| FindingStaleCloseStatementLeakTest, first version of the stand-ins (`notes/`) | same | the same scenario; `singleThreaded` (plain JUnit, no checker): FAIL | FAIL | ERROR (T1) | ERROR (T1) | BUG-SC candidate (F1); TOOL-GAP for sc/jmm |
| FindingStaleCloseFastListTest | same | closeAgain ∥ session (statement closed explicitly) | FAIL | not run | not run | BUG-SC candidate (F1, second symptom) |
| com.zaxxer.hikari.pool.LeakThresholdEnableTest | com.zaxxer.hikari.pool.ProxyLeakTaskFactory | setThreshold(2000) ∥ schedule(), threshold initially 0 | not run | PASS | FAIL | BUG-JMM-WEAK candidate, cosmetic (F2) |
| com.zaxxer.hikari.pool.LeakThresholdDisableTest | com.zaxxer.hikari.pool.ProxyLeakTaskFactory | setThreshold(0) ∥ schedule(), threshold initially 2000 | not run | not run | not run | not run (call budget) |

## Findings

### F1. A second `close()` on a returned connection handle clears the next borrower's statement tracking — BUG-SC (candidate)
- Tests: `tests/FindingStaleCloseStatementLeakTest.kt`
  (logs `out/logs/FindingStaleCloseStatementLeakTest.classic.log`, `…singleThreaded.v1-proxy-handlers.log`)
  and `tests/FindingStaleCloseFastListTest.kt` (log `out/logs/FindingStaleCloseFastListTest.classic.log`).
- Setting: a pool with one connection.
  Owner 1 has borrowed it, used it and closed it before the scenario starts, and keeps the handle.
  `closeAgain()` = owner 1 calls `close()` on that handle again.
  `session()` = owner 2: `getConnection()`, `createStatement()`, [`statement.close()`], `connection.close()`.
  No object is shared between the two threads at the API level: each uses only its own handle.
- Scenario and observed results (classic checker):

  | Thread 1 | Thread 2 |
  |---|---|
  | closeAgain(): void | session(): 1 |

  `session()` returns the number of statements still open on the physical connection after owner 2 returned it;
  sequentially it is 0 in both orders.

  | Thread 1 | Thread 2 |
  |---|---|
  | closeAgain(): void | session(): ArrayIndexOutOfBoundsException |

  `java.lang.ArrayIndexOutOfBoundsException: Index -1 out of bounds for length 16`
  `at FastList.remove(FastList.java:138)` ← `ProxyConnection.untrackStatement(ProxyConnection.java:190)`
  ← `ProxyStatement.close(ProxyStatement.java:73)`, thrown out of owner 2's `statement.close()`.
- The first symptom needs no interleaving inside a method.
  `singleThreaded` runs `c2 = getConnection(); c2.createStatement(); c1.close() /* again */; c2.close()`
  in one thread on a plain JVM and prints
  "control, no second close(): statements left open on the physical connection = 0",
  "with owner 1's second close(): statements left open on the physical connection = 1".
- Explanation (all accesses plain):
  - `PoolEntry` owns one list per pooled connection,
    `private final FastList<Statement> openStatements` (`PoolEntry.java:53`, created `:71`),
    and hands the same list to every handle it creates:
    `ProxyFactory.getProxyConnection(this, connection, openStatements, leakTask, …)` (`PoolEntry.java:101`).
  - `ProxyConnection.close()` calls `closeStatements()` first (`ProxyConnection.java:243`)
    and only then tests `if (delegate != ClosedConnection.CLOSED_CONNECTION)` (`:245`).
  - `closeStatements()` (`:213-232`):
    `final var size = openStatements.size(); if (size > 0) {`
    `for (int i = 0; i < size && delegate != ClosedConnection.CLOSED_CONNECTION; i++) {…}`
    `openStatements.clear(); }`.
    For an already closed handle the loop condition (`:217`) is false at once, the `clear()` (`:230`) still runs:
    it nulls the slots and sets `size = 0` (`FastList.java:152-156`)
    in the list that now tracks owner 2's statements.
    Owner 2's `close()` then finds nothing to close:
    its statement stays open on the physical connection until that connection is retired.
  - `trackStatement`, `untrackStatement` and `closeStatements` are `synchronized` on the handle
    (`ProxyConnection.java:205, 188, 213`), so two handles of one pooled connection do not exclude each other.
    When the stale `clear()` lands inside owner 2's `FastList.remove` —
    after the element was found (`FastList.java:132-133`), before `elementData[--size] = null` (`:138`) —
    `size` becomes -1 and the store throws (second table).
    `size` stays -1, so the next `trackStatement` on this pooled connection
    fails once in `FastList.add` (`:80`, index -1); that follow-up was not run.
- Contract:
  - `java.sql.Connection.close()`, inherited by `ProxyConnection.close()` (`/** {@inheritDoc} */`):
    "Calling the method `close` on a `Connection` object that is already closed is a no-op."
  - HikariCP wiki, "Pool Analysis": "Tracks and closes abandoned *Statements* at `Connection.close()` time", and
    "The JDBC contract specifies that when a *Connection* is closed, any open *Statements* that have not been
    closed yet should automatically be closed, otherwise a resource leak on the database server-side could occur."
  - Issue #1299, "Is `Connection.close` guaranteed to be a **no-op** for all but the first invocation …?":
    the maintainer answered "Yes.";
    the follow-up there is exactly this scenario
    ("First owner closes the same connection again … Is second owner affected with this chain of events?")
    and was answered by another user: "Second owner will not be affected with this chain of events!"
  - Maintainer in #918:
    "If statements are *not* closed explicitly then they are closed when the connection is closed."
- Hardware: not a memory-model effect; the first symptom reproduces single-threaded on the JVM (see above).
- Upstream: `dev` (commit a4d93f4f85, 2026-06-14) is identical to 7.1.0
  in `ProxyConnection`, `ProxyStatement`, `PoolEntry`, `FastList`.
  No report of this cause found
  (issue and PR searches: FastList, closeStatements, openStatements, untrackStatement, double close).
  Related: #591 (2016, fixed in 2.4.5 by synchronizing the statement-tracking methods — which lock the handle);
  #634 (2016) and #955 (2017) report `ArrayIndexOutOfBoundsException: -1`
  at `FastList.remove ← untrackStatement ← ProxyStatement.close` and at `FastList.add ← trackStatement`,
  the stack traces of the second symptom, and were closed without this explanation
  (in #955 the reporter says the exceptions happen when two threads
  "are trying to close their current connection and get a new connection from the pool").
- Verified: the single-threaded run on a plain JVM (with the first version of the stand-ins);
  the classic checker (first symptom with both versions of the stand-ins, second symptom with the final ones);
  the explanation from the source lines above; the contract quotes; `dev` unchanged.
- Not verified: `sc` and `jmm` (the event-structure checker cannot run a `HikariDataSource`, tool gaps T1 and T2);
  `singleThreaded` was not re-run after the stand-ins were rewritten;
  no run against a real JDBC driver;
  the stale `Statement.close()` path was only read
  (a statement closed after its connection reaches the same shared list through `untrackStatement`).
- Confidence: high that the behaviour is real; medium on how often it hurts in production
  (it needs a handle closed twice while the pooled connection is already in other hands and has open statements).

### F2. `ProxyLeakTaskFactory.schedule` reads the plain `leakDetectionThreshold` twice: a leak task with delay 0 when leak detection is switched on — BUG-JMM-WEAK (candidate, cosmetic)
- Test: `tests/LeakThresholdEnableTest.kt`,
  log: `out/logs/com.zaxxer.hikari.pool.LeakThresholdEnableTest.jmm.log` (`sc`: `….sc.log`, PASS).
- Scenario and observed result
  (threshold initially 0 = off; `schedule()` returns -1 for "no leak task", else the task's delay in ms):

  | Thread 1 | Thread 2 |
  |---|---|
  | setThreshold(2000): void | schedule(): 0 |

  Sequentially `schedule()` returns -1 or 2000.
- Explanation: `private long leakDetectionThreshold` (`ProxyLeakTaskFactory.java:30`) is plain.
  The housekeeper writes it, `this.leakDetectionThreshold = leakDetectionThreshold`
  (`:45`, called from `HikariPool.java:806` every 30 s with the value set through `HikariConfigMXBean`);
  `getConnection()` (`HikariPool.java:179`) reads it in
  `return (leakDetectionThreshold == 0) ? ProxyLeakTask.NO_LEAK : scheduleNewTask(poolEntry);` (`:40`)
  and again in `task.schedule(executorService, leakDetectionThreshold);` (`:50`).
  In the reported graph the first read takes 2000 from the write (`T1:11`, `rf: T0:7`)
  and the second, later read takes 0 from the initial state (`T1:38`, `rf: T-1:0`):
  read-read incoherence on a plain field.
  The task is scheduled with delay 0 (`ProxyLeakTask.java:70`)
  and would log "Connection leak detection triggered …" at once (`:85`).
- Contract: `HikariConfigMXBean.setLeakDetectionThreshold`:
  "This property controls the amount of time that a connection can be out of the pool before a message is
  logged indicating a possible connection leak. A value of 0 means leak detection is disabled."
- Model check: `herd/LeakThresholdCorr.java.litmus` under JAM21: `Sometimes` (allowed).
- Hardware: `herd/LeakThresholdCorrArm.litmus`
  (a plain store against two plain loads of one location) under the Arm model: `Never`; x86 cannot either.
  The outcome needs the JIT to reorder the two loads. jcstress not run (scout mode).
- Upstream: not found (searches: leakDetectionThreshold volatile, ProxyLeakTaskFactory); `dev` identical.
- Verified: `sc` PASS, `jmm` FAIL with the graph above, source lines, contract quote, herd.
- Not verified: `classic` (not needed after `sc` passed).
  The opposite direction, switching leak detection *off* (2000 → 0),
  gives the same delay 0 under a plain interleaving (the write `:45` between the reads `:40` and `:50`);
  `tests/LeakThresholdDisableTest.kt` is written and compiled but was **not run**.
- Confidence: high that the JMM allows it;
  the practical effect is at most one spurious leak warning when the setting changes.

## Tool gaps and limitations met
All three stop `sc` and `jmm` alike with an internal error, while the classic checker runs the same class.

- **T1 — an object that reaches instrumented code only through a non-instrumented caller is unknown to the checker.**
  `java.lang.NullPointerException at MemoryLocationKt.getFieldAccessMemoryLocation(MemoryLocation.kt:61)`
  (`get(obj)!!`) `← ManagedStrategy.beforeReadField ← hunt.RawJdbc.connection$lambda$1`
  `← hunt.Stub.invoke ← jdk.proxy2.$Proxy12.createStatement`.
  The object was captured by the invocation handler of a `java.lang.reflect.Proxy`;
  the checker registers an object only when a tracked read returns it or when instrumented code allocates it.
  First invocation, single thread.
  The repository's `memory/eventstructure-litmus-parameter-capture.md` describes the same failure
  for a test instance captured by a lambda of the litmus runner.
  Logs `out/logs/FindingStaleCloseStatementLeakTest.{jmm,sc}.v1-proxy-handlers.log`,
  source `notes/HuntStubs.v1-proxy-handlers.kt.txt`.
  Worked around by stand-ins that are ordinary classes reached through fields (`tests/HuntStubs.kt`).
- **T2 — objects built in the test-class constructor are shared by all invocations,
  and their state outside instrumented memory survives.**
  Observed: in the second invocation `ConcurrentBag.borrow` gets from `threadLocalList.get()`
  (`ConcurrentBag.java:164`) the list that the same test thread created in the first invocation;
  the checker has forgotten that list:
  the same `NullPointerException`, now at `FastList.size(FastList.java:167)`, followed by
  "Expected to replay event with label [1, 25] Read^req(ConcurrentBag@13::useWeakThreadLocals) but got …".
  Logs `out/logs/FindingStaleCloseStatementLeakTest.{jmm,sc}.log`.
  Explanation from reading `EventLabel.kt` and `EventStructureObjectTracker.kt`, not from a reproducer:
  the replayed allocation event of the test instance keeps the field values of the first invocation,
  so every invocation works on the first instance's object graph;
  its tracked memory is virtual, its `ThreadLocal` values are real.
  Workaround that works for a bag built in the constructor:
  a first actor per thread that removes the thread's value of the bag's `ThreadLocal`,
  excluded from the analysis with `addGuarantee(forClasses(…).allMethods().ignore())`
  (`enter()` in `tests/ConcurrentBagTest.kt`).
  A `HikariDataSource` was not rescued this way: F1 has no `sc`/`jmm` verdict.
- **T3 — an object allocated inside non-instrumented code during the execution
  gets a new identity in every invocation.**
  "Expected to replay event with label [0, 28] Write(ConcurrentBag@6::threadLocalList, 15)
  but got Write(ConcurrentBag@6::threadLocalList, 44)" at `ConcurrentBag.<init>(ConcurrentBag.java:147)`,
  `this.threadLocalList = ThreadLocal.withInitial(…)`, in the single-threaded initial part.
  Logs `out/logs/com.zaxxer.hikari.pool.ConcurrentBagTest.{jmm,sc}.v1-bag-built-in-scenario.log`,
  description `notes/ConcurrentBagTest.v1-bag-built-in-scenario.txt`.
  Together with T2: a class that owns a `ThreadLocal` can be built
  neither inside nor outside the checked execution without a workaround.
- Handled: `java.util.concurrent.SynchronousQueue` (fair mode, `offer` against a timed `poll` that parks) —
  scenarios 7-9 of `ConcurrentBagTest` pass under `jmm`.
  `System.nanoTime()` is a constant under the checkers, so a timed wait never expires there;
  the scenarios are built so that the waiter always gets an entry.
- Cost: `ConcurrentBagTest.jmm` needed 169 s of its 180 s for 9 scenarios with at most 600 executions each.
  It printed two warnings in scenario 7,
  "Failed to get object field offset for field arg$1" / "arg$2"; the run passed.

## Notes
- The 12 calls:
  (1) `hunt-fetch`;
  (2) `hunt-compile`;
  (3) `hunt-run FindingStaleCloseStatementLeakTest singleThreaded`: FAIL, as predicted from the source;
  (4) `hunt-run-class FindingStaleCloseStatementLeakTest`: jmm ERROR, sc ERROR (T1), classic FAIL;
  (5) `hunt-compile` (stand-ins rewritten as classes);
  (6) `hunt-run-class FindingStaleCloseStatementLeakTest`: jmm ERROR, sc ERROR (T2), classic FAIL;
  (7) `hunt-compile` (one `ConcurrentBagTest`, bag built by the first actor);
  (8) `hunt-run-class …ConcurrentBagTest`: jmm ERROR, sc ERROR (T3), classic PASS;
  (9) `hunt-compile` (`ConcurrentBagTest` with `enter()`);
  (10) `hunt-run-class …ConcurrentBagTest`: jmm PASS;
  (11) `hunt-run FindingStaleCloseFastListTest classic`: FAIL;
  (12) `hunt-run-class …LeakThresholdEnableTest`: jmm FAIL, sc PASS.
  `hunt-herd` twice (no JVM slot).
- Logs of superseded versions are kept with a suffix
  (`*.v1-proxy-handlers.log`, `*.v1-bag-built-in-scenario.log`); the superseded sources are in `notes/`.
  The sources in `tests/` are exactly what the last run of each class used,
  except `singleThreaded`, which ran with the first stand-ins.
- Wrong test avoided, not run: a linearizability test of `borrow(0)` against "returns an entry if one is free"
  with three threads would fail by design
  (the scan of the shared list is not atomic, and the documentation promises only "null if a timeout occurs").
  The scenarios use two threads, where a requite/unreserve/add spins until concurrent borrowers have left.
- `ConcurrentBagTest` respects ownership: a thread requites, unreserves or removes only what it holds.
  `enter()` uses reflection on the private field `threadLocalList` only to undo T2; on a fresh bag it is a no-op.
- Plain shared fields seen while reading, **not tested** (they need a running pool: thread pools and a clock):
  - `PoolBase.connectionTimeout` / `validationTimeout` (`PoolBase.java:67-68`),
    rewritten by the housekeeper (`HikariPool.java:804-805`), read by `getConnection()`;
  - `PoolEntry.lastAccessed` (`PoolEntry.java:43`):
    the housekeeper reads it and then reserves the entry in one condition (`HikariPool.java:835`),
    so a connection borrowed and returned in between is retired as idle right after use, against the README's
    "A connection will never be retired as idle *before* this timeout" —
    a check-then-act under plain interleavings, from reading only;
  - `ProxyLeakTask.isLeaked` (`ProxyLeakTask.java:41`),
    written by the scheduler thread (`:77`), read by the closing thread (`:91`); only a log line depends on it.
- Rule deviations, for the record:
  one direct `java -version` call
  (a sub-second JVM start outside the `hunt-*` scripts, made by mistake while looking for the JDK sources);
  a scratch directory in `/tmp` with four files unpacked from the JDK's `src.zip` (read for quoting, removed).
- `upstream/` holds what was fetched read-only from GitHub for quoting and diffing
  (README, wiki "Pool Analysis", seven `dev` sources).
- Possible `memory/` entries, proposed and not written: T2 with its `enter()` workaround, and T3.
