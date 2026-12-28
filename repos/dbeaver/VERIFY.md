# Verification — dbeaver/dbeaver @ aec078132e7c71b0e418f5cf448165eb40e22764

Verifier's re-check of the testing agent's four candidates.
JDK 21 on every call (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`), as the agent ran them.
`devel` is still at the pinned commit (`gh api repos/dbeaver/dbeaver/commits/devel`: `aec07813`, 2026-12-11).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ShareableSession.removePortForward` unsynchronized: a concurrent connect reuses a forward being torn down (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 445-506 against the copy (identical to upstream), classic re-run FAIL, trace, stubs, fake vs `JSCHSession`, upstream |
| F2 `createDirectSession` lookup/registration not atomic: two SSH sessions, failed connect, leaked session (BUG-SC) | **REAL-BUG** (BUG-SC, high) | lines 53-84, 195-217, 445-463, `SSHTunnelImpl.initTunnel` upstream, classic re-run FAIL, sc/jmm logs, upstream |
| F3 `getCachedObjects` returns the live `ArrayList`: iteration throws `ConcurrentModificationException` (BUG-SC) | **REAL-BUG** (BUG-SC, high), re-framed | contract was missing for the test as written; the verifier's new `FindingCacheTypedObjectsTest` shows the CME inside the library's own `getTypedObjects` (line 81), the same frame as a user report in #17175; maintainer acknowledgement in #21150 |
| F4 `mergeCache` installs the merged list after releasing `cacheSync`: a concurrently cached object is dropped (BUG-SC) | **REAL-BUG** (BUG-SC, high) | lines 181-226, Javadoc 202-206, `JDBCObjectCache.loadObjects` upstream, classic re-run FAIL, trace |

## Stubs

The nine stubs (`java-src/**`, each marked `HUNT STUB`) were compared with the upstream files at the pinned commit
(fetched with `curl` into `upstream/`, deleted afterwards).
The tested upstream files (`AbstractSessionController`, `SSHSessionController`, `AbstractObjectCache`,
`SimpleObjectCache`, `DBSObjectCache`) are byte-identical to upstream (`cmp`).
None of the stubs changes behaviour that a finding depends on:

| Stub | Upstream | Effect on the findings |
|---|---|---|
| `Log` (no-op) | `Log.debug` calls a handler and takes `synchronized (Log.class)` briefly (Log.java:271-282, 288-290) | none: the global log lock is held only inside a log call, so it cannot order the racing steps (F1: decrement at 502 vs. increment at 488; F2: `get` at 213 vs. `put` at 197; F3/F4 log only on paths the scenarios do not take) |
| `DBUtils.getObjectFullName` | DBUtils.java:1985-1993 returns `object.getName()` for a non-qualified object without data source | only a debug message in `checkDuplicateName`; not reached (`objectMap` stays `null` in the F3/F4 scenarios) |
| `DBPDataSource`, `SQLDialect` | full interfaces | `detectCaseSensitivity` stops at `getDataSource() == null` (line 262); the test objects return `null` |
| `DBPDataSourceContainer` (empty) | `DataSourceDescriptor` | used only as a map key in `ShareableSession.dataSources`; X and Y are distinct either way |
| `DBConstants.HOST_LOCALHOST_IP` | `"127.0.0.1"`, DBConstants.java:155 | identical; used only by `JumpSession` (not exercised) |
| `RuntimeUtils.isWindows` | | only `createAgentIdentityRepository` (line 152), not on the tested paths |
| `SSHUtils.DISABLE_SESSION_SHARING` | same initializer, SSHUtils.java:59 | identical (`false`) |
| `DBWHandlerConfiguration` | `getDataSource` (line 109), `getBooleanProperty` (188-194), `getProperty`, `setProperty` | method bodies identical; `canShareSessionForConfiguration` (lines 219-224) gives the same answer |

The fake SSH session (`tests/SshFakes.kt`) follows `JSCHSession` (JSCHSession.java:62-93): `setupPortForward` binds
the local port, `removePortForward` is a no-op on a closed session and unbinds otherwise; a second bind of a port
fails, as a second `ServerSocket` on the same port does. The controller is one shared instance per SSH implementation
(`SSHSessionControllerDescriptor.getInstance`, double-checked singleton), and the only lock around tunnel
initialisation is per data source (`DataSourceDescriptor.java:1224-1225`, `exclusiveLock` is an instance field,
line 192), so different data sources do reach the controller concurrently.

## F1. Closing one data source tears down the shared SSH port forward that another data source's concurrent connect has just reused

- **Source.** `ShareableSession.setupPortForward` is `synchronized` (AbstractSessionController.java:484): it looks the
  forward up (485) and, if present, increments its usage count (488) and returns it (489).
  `removePortForward` is not `synchronized` (498): lookup (499), `decrementAndGet() == 0` (502), removal from the
  SSH connection (503), removal from the plain `HashMap` (504). Between 502 and 504 the entry with count 0 is still
  in the map, and a `setupPortForward` holding the session's monitor finds it. Confirmed as the agent wrote it.
- **Run.** `classic`: FAIL (`out/verify-logs/org.jkiss.dbeaver.model.net.ssh.FindingSshForwardTeardownTest.classic.log`):
  `openX(): open`; `closeX(): closed ‖ openY(): open`; `tunnelY(): Y: ssh#1 up=true, port 5433 owner=null`.
  The trace: X's `removePortForward` reads the entry (499), decrements to 0 (502), unbinds port 5433 inside line 503,
  switch; Y finds session 1 (213), `connect` sees `dataSources` non-empty (450), `setupPortForward` reads the entry
  (485) and increments 0 → 1 (488), `openY` returns `open`; X then removes the map entry (504), and its
  `disconnect` leaves `ssh#1` up for Y (476). The agent's `sc` and `jmm` logs show the same result. Plain
  interleaving, no checker artefact (no third thread, no relaxed read; the classic checker is the reference).
- **Contract.** Evident: "A shared session is a session that can be used for multiple connections"
  (SSHSessionController.java:91); the usage count exists to keep a shared forward until its last user leaves
  (lines 486-489, 502-504); `connect`, `disconnect` and `setupPortForward` are `synchronized`, `sessions` is a
  `ConcurrentHashMap`. Sequentially Y's tunnel works in both orders.
- **Upstream.** Not found (issue searches: "cannot be bound", "share tunnels", shared session port forwarding,
  `AbstractSessionController`). Unchanged on `devel`.
- **Severity.** High: `acquireSession` reports success but the tunnel forwards nothing.
- Trigger needs two data sources with the same SSH host and the same *fixed* local port; with local port 0,
  `SSHTunnelImpl.loadPortForwardConfiguration` picks a free port per data source (SSHTunnelImpl.java:231-234, via
  `SSHUtils.findFreePort`, not `IOUtils` as `RESULT.md` says).
- `explanations/F1.md` and `stories/F1.json`: steps 4-7 reordered to match the log (the port is released before Y's
  reuse; the map entry is removed after); line numbers checked.

## F2. Two data sources connecting at once through the same SSH host open two SSH sessions; with a fixed local port one connect fails and leaves its SSH session open

- **Source.** `createDirectSession` (72-84): `getSharedSession` → `sessions.get` (213); if absent, a new
  `ShareableSession` ("Session will be registered during connect", line 80). Registration happens in
  `ShareableSession.connect` (450-454) after the SSH connect (452): `registerSession` → `sessions.put` (197). The two
  `ShareableSession` objects have different monitors, so nothing serialises the two first connects.
  `acquireSession` (53-70) does not undo `connect` when `setupPortForward` throws; upstream
  `SSHTunnelImpl.initTunnel` assigns its `session` field only after every `acquireSession` returned
  (SSHTunnelImpl.java:201-212, comment at 202), so `closeTunnel` (161-177) releases nothing.
- **Run.** `classic`: FAIL (`out/verify-logs/org.jkiss.dbeaver.model.net.ssh.FindingSshDoubleSessionTest.classic.log`):
  `openX(): error: local port 5433 cannot be bound ‖ openY(): open`; `connections(): 2`. The trace switches inside
  X's `sessions.put` (it returns `ShareableSession#2`, i.e. X's put replaced Y's registered session); X's failing
  `setupPortForward` comes after X was added to session 1 (458). The agent's `sc`/`jmm` logs show the mirror image.
- **Contract.** Evident, as F1 (SSHSessionController.java:91; line 80). Sequentially the second data source finds
  the registered session and reuses the forward (485-489), and both connects succeed over one SSH connection.
- **Upstream.** Not found; #23238 (open, "Cannot connect multiple DB configured with SSH tunnel") is a sequential
  authentication failure. Unchanged on `devel`.
- **Severity.** High: a connect throws, and the SSH connection it opened stays up and registered for a data source
  that has no tunnel (`connections(): 2`). By the code (not run): when Y disconnects, `unregisterSession` removes the
  map entry by destination (203), which is session 1's, and session 1 is then unreachable and never closed.
- `explanations/F2.md`, `stories/F2.json`: checked, no change needed.

## F3. AbstractObjectCache hands out its internal ArrayList: getTypedObjects throws ConcurrentModificationException when another thread caches an object

- **Source.** `getCachedObjects` (AbstractObjectCache.java:70-76) returns `objectList` itself from inside
  `synchronized (cacheSync)`; `SimpleObjectCache.getAllObjects` (line 35) and `JDBCObjectCache.getAllObjects`
  (line 78) return it. `getTypedObjects` (78-87) walks it with a `for` loop at line 81 and no lock. `cacheObject`
  adds under `cacheSync` (106-120, `add` at 112).
- **Contract — the agent's test alone was not enough.** `FindingCacheIterationTest` iterates `getCachedObjects()` in
  the test; no Javadoc says the returned list may be walked concurrently (DBSObjectCache.java:39), `getCacheSync()` is
  public, and the newest upstream caller copies the list under it (PostgreSchema.java:907-909). Iterating a live list
  without the cache's public monitor is a usage question, so the verifier looked for the library's own iteration.
  `getTypedObjects` is the cache's own read method, and it walks the live list without the lock.
  Upstream: a user's stack trace in #17175 (open; DBeaver 24.2.3) is
  `ArrayList$Itr.next` ← `AbstractObjectCache.getTypedObjects(AbstractObjectCache.java:81)` ←
  `MySQLCatalog.getTables` (https://github.com/dbeaver/dbeaver/issues/17175#issuecomment-2424968160); in #21150
  (open, CME in `KeepAlivePingJob` over the PostgreSQL databases cache) a DBeaver MEMBER wrote: "I believe
  `databaseCache` for `PostgreDataSource` is not well synchronized. According to the code, it's possible that
  `clearCache` or `setCache` and reading are executed at the same time"
  (https://github.com/dbeaver/dbeaver/issues/21150#issuecomment-1716126968). With every method locking `cacheSync`,
  that makes the contract evident and acknowledged.
- **Runs.** New `tests/FindingCacheTypedObjectsTest.kt` (same scenario, `typed()` = `getTypedObjects(monitor, null,
  Obj.class)`): `classic` FAIL (`out/verify-logs/FindingCacheTypedObjectsTest.classic.log`):
  `typed(): ConcurrentModificationException ‖ put(3, 1)`, stack `ArrayList$Itr.next(ArrayList.java:1049)` ←
  `AbstractObjectCache.getTypedObjects(AbstractObjectCache.java:81)`; the switch falls inside `hasNext()` before it
  reads `size`. The agent's `FindingCacheIterationTest` `classic`: FAIL (`out/verify-logs/FindingCacheIterationTest.classic.log`);
  its `sc`/`jmm` logs FAIL too. `sc`/`jmm` were not run for the new test.
- **Upstream.** Known, open (#17175, #21150); a contributor offered a caller-side snapshot fix for #21150 on
  2026-11-08. Unchanged on `devel`.
- **Severity.** High: a core read of the cache throws ("Can't read tables" in #17175).
- `explanations/F3.md` and `stories/F3.json` rewritten around `getTypedObjects` and the upstream reports. The agent's
  "23 production `for` loops over `getAllObjects`" was not re-counted and is no longer cited.

## F4. AbstractObjectCache.mergeCache installs the merged list after releasing its lock, so an object cached during a refresh is dropped

- **Source.** `mergeCache` (207-226): the merge runs inside `synchronized (cacheSync)` (208-224), keeping cached
  instances by name (218); `setCache(objects)` (225) runs after the block and relocks (181-187), replacing
  `objectList`. A `cacheObject` (106-120) between 224 and 225 adds to the old list, which is then discarded.
  Confirmed.
- **Run.** `classic`: FAIL (`out/verify-logs/FindingCacheMergeLostTest.classic.log`): `put(2, 1)`;
  `reload() ‖ put(3, 1)`; `list(): t2=1,t3=9`; sequential results are `t2=1,t3=1` and `t2=1,t3=9,t3=1`. The trace
  shows `MONITOREXIT`, then the switch at the entry of `setCache`, `put(3, 1)`, then `objectList = ArrayList#3`.
  The agent's `sc`/`jmm` logs show the same result.
- **Contract.** AbstractObjectCache.java:202-206: "Merges new cache with existing. If objects with the same name
  were already cached - leave them in cache (because they might be referenced somewhere)." `t3=1` was in the cache
  when the merged list was installed and is replaced by another instance with the same name.
- **Reachability.** Upstream `JDBCObjectCache.loadObjects` is `synchronized` on the cache object (JDBCObjectCache.java:91),
  not on `cacheSync`, and calls `mergeCache` (164); the create-object command caches new objects through
  `AbstractObjectManager.AbstractObjectReflector.cacheModelObject` → `cacheObject` (AbstractObjectManager.java:54).
- **Upstream.** Not found (issue search `mergeCache`: 0). Unchanged on `devel`.
- **Severity.** High: an object added by a completed `cacheObject` is lost from the cache.
- `explanations/F4.md`: one sentence corrected ("object editors cache every object a DDL command creates" → the
  create command of the object managers); story checked, no change.

## Tool gaps

Both entries of the agent's `tool_gaps` are attributed to the catalogued performance defect L26 (open; partly fixed
per `GUIDE-RUN3.md` §1), not presented as new defects or regressions of fixed ones, so they were not reduced further.
The logs agree: `ToolGapPublisherTimeoutTest` passes 20 invocations in 17.8 s (`sc`) and 19.4 s (`jmm`), slow but
not hung; `SessionControllerTest` `sc`/`jmm` report "Invalid interleaving found, trying to minimize" and time out
during the minimization. Both genuine (L26).
Not a tool gap but worth recording: every run prints `[WARN] Failed to get object field offset for field …` for the
components of the records `SSHHostConfiguration`, `SSHPortForwardConfiguration` and `PortForwardInfo` (record
fields, cf. L09, fixed). It had no effect here: the findings fail under `classic` too and follow from the source.

## Runs made by the verifier

Six `hunt-*` calls of ten, no jcstress, no herd (all candidates are plain interleavings).

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-run … org.jkiss.dbeaver.model.net.ssh.FindingSshForwardTeardownTest classic 120` | FAIL (21.3 s) | `out/verify-logs/org.jkiss.dbeaver.model.net.ssh.FindingSshForwardTeardownTest.classic.log` |
| 2 | `hunt-run … org.jkiss.dbeaver.model.net.ssh.FindingSshDoubleSessionTest classic 120` | FAIL (27.1 s) | `out/verify-logs/org.jkiss.dbeaver.model.net.ssh.FindingSshDoubleSessionTest.classic.log` |
| 3 | `hunt-run … FindingCacheMergeLostTest classic 120` | FAIL (13.4 s) | `out/verify-logs/FindingCacheMergeLostTest.classic.log` |
| 4 | `hunt-run … FindingCacheIterationTest classic 120` | FAIL (15.0 s) | `out/verify-logs/FindingCacheIterationTest.classic.log` |
| 5 | `hunt-compile repos/dbeaver` (adds `tests/FindingCacheTypedObjectsTest.kt`) | 12 files compiled | — |
| 6 | `hunt-run … FindingCacheTypedObjectsTest classic 120` | FAIL (19.4 s) | `out/verify-logs/FindingCacheTypedObjectsTest.classic.log` |

No `VerifyError` in any log.
