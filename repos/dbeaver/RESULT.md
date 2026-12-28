# dbeaver/dbeaver — github:dbeaver/dbeaver@aec078132e7c71b0e418f5cf448165eb40e22764 (net.ssh, model, model.ai)

Not published as a library: the upstream sources at the pinned commit, which is also the head of `devel` on 2026-12-12
(`git rev-parse HEAD` of the sparse clone; `gh api repos/dbeaver/dbeaver/commits/devel`). The `org.jkiss.utils` and
`org.jkiss.code` classes live in the separate repository dbeaver/dbeaver-common, which DBeaver builds as a sibling
checkout (no submodule pin): its `devel` head at the time, `3705a50aea29a3e2c76e7245e3321c207e482cf6`.

**JDK 21** (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` on every call): the sources use `List.getFirst()`,
`Thread.threadId()` and pattern-matching `switch` over records; the upstream manifests ask for JavaSE-25, but every
tested file compiles with javac 21.

The 37 tested upstream files are copied unmodified into `java-src/` (`java-src-files.txt` lists their upstream paths;
`cmp` against the clone: 0 differences) and compiled with `hunt-javac` against `com.github.mwiede:jsch:2.28.9` and
`org.eclipse.platform:org.eclipse.equinox.common:3.21.100` (`coordinates.txt`; `org.eclipse.osgi` came with it).
`scripts/closure.py` estimated the source closure of each candidate class.

**Stubs** (each file starts with `HUNT STUB, not upstream code`; none is a lock, thread, clock or executor):

| Stub | What it provides | Why the behaviour does not matter |
|---|---|---|
| `org.jkiss.dbeaver.Log` | no-op logger (`getLog`, `debug`, `warn`, `error`, `isDebugEnabled`) | logging only |
| `org.jkiss.dbeaver.model.DBUtils` | only `getObjectFullName(object, context)`, returns `object.getName()` | used in a debug message of `AbstractObjectCache` |
| `org.jkiss.dbeaver.model.DBPDataSource` | interface with `getSQLDialect()` | `AbstractObjectCache.detectCaseSensitivity` asks it; the test objects return `null` |
| `org.jkiss.dbeaver.model.sql.SQLDialect` | interface with `storesUnquotedCase()` | as above, never reached |
| `org.jkiss.dbeaver.model.DBPDataSourceContainer` | empty interface | the controller only uses it as a map key |
| `org.jkiss.dbeaver.model.DBConstants` | `HOST_LOCALHOST_IP = "127.0.0.1"` (upstream DBConstants.java:155) | constant |
| `org.jkiss.dbeaver.utils.RuntimeUtils` | `isWindows()` from `os.name` | used only by `AbstractSessionController.createAgentIdentityRepository` (line 152), not on the tested paths |
| `org.jkiss.dbeaver.model.net.ssh.SSHUtils` | `DISABLE_SESSION_SHARING = Boolean.getBoolean("dbeaver.ssh.disableSessionSharing")` (upstream SSHUtils.java:59) | constant, `false` in the tests as by default |
| `org.jkiss.dbeaver.model.net.DBWHandlerConfiguration` | constructor `(DBPDataSourceContainer)`, `getDataSource`/`setDataSource`, `getProperty`/`setProperty`, `getBooleanProperty` written as upstream (DBWHandlerConfiguration.java:108-115, 166-202) | a property bag; the full class imports the driver model, `JSONUtils`, `DBWorkbench` and the variable resolver |

Budget: **14 `hunt-*` calls of 18**: 1 fetch, 1 `hunt-javac`, 3 compiles, 7 `hunt-run-class`, 2 `hunt-run`.
No jcstress run, no herd (every candidate is a plain interleaving).

## Scope
DBeaver is an Eclipse RCP desktop application: 7118 production Java/Kotlin files under `plugins/` (7598 source files
in the repository, `upstream-files.txt`). The survey grep of `GUIDE-RUN3.md` §2 matched 712 production files in
`plugins/` and 15 in dbeaver-common. Most hits are UI and platform code (themes, editors, result set viewer, Eclipse
jobs) or one `synchronized` method around a plain collection. I read the top-ranked files and every class whose name
suggests its own coordination (caches, locks, sessions, registries, publishers) and kept the classes in the
inventory below.

Chosen for testing (3 structures), in the order of `GUIDE-RUN3.md` §2.3:

- **`org.jkiss.dbeaver.model.net.ssh.AbstractSessionController`** — the SSH session sharing ("Share tunnels", on by
  default) of the `net.ssh` plugin: a `ConcurrentHashMap` of shared sessions, per-session `synchronized` methods and
  `AtomicInteger` reference counts for data sources and port forwards. Category (b)/(c): own lock-based
  coordination, check-then-act on a concurrent map, reference counting. Data sources connect and disconnect in
  background jobs, so the controller is used from several threads. Tested at the class level with a fake SSH session
  (`tests/SshFakes.kt`) modelled on `JSCHSession`: `connect`, `disconnect`, and a machine-wide table of local ports in
  which a second bind of the same port fails ("local port … cannot be bound", as JSch). Two data sources X and Y have
  the same SSH host, user and authentication and the same forward of the **fixed** local port 5433. A fixed port is
  what makes the two port-forward configurations equal: with the default local port 0 DBeaver picks a random free
  port per data source (`SSHTunnelImpl.java:231-234`, `IOUtils.findFreePort`).
- **`org.jkiss.dbeaver.model.struct.cache.AbstractObjectCache`** (through `SimpleObjectCache`) — the base of every
  metadata cache (tables, columns, schemas, data types); every method locks a private monitor, `cacheSync`
  ("Use this monitor to void entire cache object locking", AbstractObjectCache.java:48). Category (d): built to be
  thread-safe.
- **`org.jkiss.dbeaver.model.ai.utils.IterablePublisher`** — a `Flow.Publisher` with a lock-free drain loop
  (`AtomicLong requested`, `AtomicInteger wip`). Category (a). It has no caller in the repository at the pinned commit.

Left out (details in the inventory): everything that needs the Eclipse platform, the job manager, a workspace, a JDBC
connection, the SQL editor, the AI settings or the unpublished DataDam API, and the SSH implementations themselves
(`JSCHSession`, sshj), which wrap a real network connection.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.jkiss.dbeaver.model.net.ssh.AbstractSessionController` (+ nested `ShareableSession`, `DirectSession`, `JumpSession`) | registry | `ConcurrentHashMap` destination → shared session; `synchronized` `connect`/`disconnect`/`setupPortForward` per session; `AtomicInteger` counters in plain `HashMap`s; `removePortForward` not synchronized | `tests/SessionControllerTest.kt`, `tests/FindingSshForwardTeardownTest.kt`, `tests/FindingSshDoubleSessionTest.kt` |
| `org.jkiss.dbeaver.model.struct.cache.AbstractObjectCache` / `SimpleObjectCache` | cache | `synchronized (cacheSync)` around a plain `ArrayList` and a lazily built `HashMap`; `volatile` flags `fullCache`, `caseSensitive` | `tests/ObjectCacheTest.kt`, `tests/FindingCacheIterationTest.kt`, `tests/FindingCacheMergeLostTest.kt` |
| `org.jkiss.dbeaver.model.ai.utils.IterablePublisher` | other (reactive publisher) | CAS loop on `AtomicLong requested`, `AtomicInteger wip` drain guard, `AtomicBoolean` done/cancelled, `synchronized` around the iterator | `tests/IterablePublisherTest.kt`, `tests/IterablePublisherSmallTest.kt`, `tests/ToolGapPublisherTimeoutTest.kt` |
| `org.jkiss.dbeaver.model.impl.jdbc.cache.JDBCObjectCache` | cache | `synchronized loadObjects` on the cache instance (line 91), then `mergeCache` (line 164); `AbstractObjectCache` underneath | no: needs a JDBC session and `DBWorkbench`; its cache part is `AbstractObjectCache` (tested), and its `loadObjects` → `mergeCache` path is the F4 scenario |
| `org.jkiss.dbeaver.model.impl.jdbc.cache.JDBCCompositeCache`, `JDBCStructCache`, `JDBCObjectWithParentCache` | cache | `synchronized` blocks on a `LinkedHashMap` plus `AbstractObjectCache`'s `cacheSync` (two locks); `JDBCCompositeCache.clearObjectCache` (line 228) touches the `LinkedHashMap` without a lock | no: need JDBC sessions; same pattern family as F3/F4, not tested |
| `org.jkiss.dbeaver.model.impl.SimpleExclusiveLock` | lock | `synchronized (this)` + `volatile` owner thread + reentrancy count; waiters poll with `RuntimeUtils.pause(50)` or UI event dispatch | no: polls through `DBWorkbench.getPlatformUI()` with real sleeps; correct by reading (every state change under the monitor) |
| `org.jkiss.dbeaver.runtime.qm.QMMCollectorImpl` | event bus | `synchronized` lists (connections, listeners, event pool, dispatch lock) + `volatile running`, flushed by an Eclipse job | no: needs the Eclipse job manager and the query-manager platform |
| `org.jkiss.dbeaver.model.datadam.transport.DBDamChannel` | state machine | `synchronized (lock)` state + observer notifications, Eclipse jobs, WebSocket | no: imports the unpublished `com.dbeaver.datadam` API; network transport |
| `org.jkiss.dbeaver.model.sql.semantics.tracking.AbstractSQLScriptVariablesTracker` | other (background tracker) | two nested monitors `stateLock` and `queueLock` | no: its source closure pulls in the SQL parser and the semantic model |
| `org.jkiss.dbeaver.ui.editors.sql.semantics.SQLBackgroundParsingJob` | scheduler | `synchronized` + `volatile` + Eclipse jobs | no: SQL editor UI |
| `org.jkiss.dbeaver.ui.editors.sql.SQLMetadataRefreshTransactionCoordinator` | other | `synchronized` state around editor transactions | no: SQL editor UI |
| `org.jkiss.dbeaver.model.impl.app.BaseProjectImpl` (+ `org.jkiss.dbeaver.model.rcp.DesktopProjectImpl`) | lazy init | `volatile` fields with double-checked locking (registry, file system manager, properties), `ConcurrentHashMap` | no: needs the workspace and the platform; the double-checked reads use `volatile` fields |
| `org.jkiss.dbeaver.model.runtime.AbstractJob`, `org.jkiss.dbeaver.registry.task.TaskRunJob`, `org.jkiss.dbeaver.runtime.jobs.DataSourceMonitorJob` | scheduler | Eclipse `Job` + `volatile` flags + `synchronized` blocks | no: Eclipse job manager |
| `org.jkiss.dbeaver.model.ai.quota.UserTokenQuotaService` | cache | `ConcurrentHashMap.compute` + `AtomicLong` counters | no: reads the static AI settings manager |
| `org.jkiss.dbeaver.model.ai.AIChatSession` (+ `AIChatConversation`, `engine.AIModelCatalog`) | other | `volatile` maps and flags, per-conversation persistence lock, `CompletableFuture` | no: AI settings, HTTP clients, persistence |
| `org.jkiss.dbeaver.Log`, `org.jkiss.dbeaver.LogOutputStream` | other | `synchronized` + static state, log files | no: static logging state and files |
| `org.jkiss.dbeaver.registry.DataSourceRegistry`, `DataSourceDescriptor` | registry | `synchronized` lists and blocks, `volatile` flags | no: platform, workspace, connection stack |
| `org.jkiss.dbeaver.registry.task.TaskManagerImpl` | registry | `Collections.synchronizedSet`, `CopyOnWriteArraySet` listeners, `synchronized` task lists | no: platform and task persistence |
| `org.jkiss.dbeaver.model.navigator.DBNModel` | registry | `synchronized (nodeMap)`, `synchronized (listeners)` | no: navigator model over the platform |
| `org.jkiss.dbeaver.model.impl.edit.AbstractCommandContext` | other | `synchronized (commands)` queues | no: editing context with heavy dependencies |
| `org.jkiss.dbeaver.model.config.ProductConfigRegistry` | lazy init | `synchronized getInstance()`, `volatile` state, `stateLock` | no: correct by reading |
| `org.jkiss.dbeaver.model.impl.sql.AbstractSQLDialectFeatures` | lazy init | `volatile` + double-checked locking, object fully built before the store (line 43) | no: correct by reading |
| `org.jkiss.wmi.service.WMIQualifiedObject` | lazy init | `volatile` list + double-checked locking that stores the empty list and fills it afterwards (lines 34-39) | no: native WMI (Windows only). Unverified observation: a second thread that skips the lock can see an empty or partly filled list |
| `org.jkiss.dbeaver.ext.clickhouse.model.auth.ClickhouseJWTProvider`, `org.jkiss.dbeaver.registry.formatter.DataFormatterRegistry`, `org.jkiss.dbeaver.model.impl.auth.SessionContextImpl`, `org.jkiss.dbeaver.model.auth.impl.AbstractSessionPersistent`, `org.jkiss.dbeaver.runtime.properties.PropertySourceAbstract` | other | one `synchronized` block or method per operation over a plain collection | no: no logic beyond the monitor |

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after (`SessionControllerTest`, `ObjectCacheTest`,
`IterablePublisherTest`: 8 scenarios × 1000 invocations; `IterablePublisherSmallTest`: 3 × 300), plus the custom
scenario of the publisher tests. Finding tests: one custom scenario, 5000 invocations. Checker timeout 120 s.
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc` does not pass;
`ToolGapPublisherTimeoutTest` was run with `hunt-run` for `sc` and `jmm`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SessionControllerTest | org.jkiss.dbeaver.model.net.ssh.AbstractSessionController | openX/closeX ‖ openY/closeY (random), `@Validate tunnelsWork` | FAIL | TIMEOUT (failure found, minimization not finished) | TIMEOUT (same) | BUG-SC (F2) |
| FindingSshForwardTeardownTest | org.jkiss.dbeaver.model.net.ssh.AbstractSessionController | init openX; closeX ‖ openY; post tunnelY | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSshDoubleSessionTest | org.jkiss.dbeaver.model.net.ssh.AbstractSessionController | openX ‖ openY; post connections | FAIL | FAIL | FAIL | BUG-SC (F2) |
| ObjectCacheTest | org.jkiss.dbeaver.model.struct.cache.SimpleObjectCache | put, get, list, reload (mergeCache), clear (random) | not run | not run | PASS | NO-FINDING (no observable racing pair, see Notes) |
| FindingCacheIterationTest | org.jkiss.dbeaver.model.struct.cache.AbstractObjectCache | init put(2,1); list ‖ put(3,1); post list | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingCacheMergeLostTest | org.jkiss.dbeaver.model.struct.cache.AbstractObjectCache | init put(2,1); reload ‖ put(3,1); post list | FAIL | FAIL | FAIL | BUG-SC (F4) |
| IterablePublisherTest | org.jkiss.dbeaver.model.ai.utils.IterablePublisher | request1, request2 (random + custom), `@Validate` signals | PASS (9000 invocations) | TIMEOUT | TIMEOUT | NO-FINDING (classic); TOOL-GAP (G1) |
| IterablePublisherSmallTest | org.jkiss.dbeaver.model.ai.utils.IterablePublisher | as above, cheaper subscriber | PASS (1200 invocations) | TIMEOUT | TIMEOUT | NO-FINDING (classic); TOOL-GAP (G1) |
| ToolGapPublisherTimeoutTest | org.jkiss.dbeaver.model.ai.utils.IterablePublisher | request1 ‖ request2; post request1 (20 invocations) | not run | PASS (20 inv., 17.8 s) | PASS (20 inv., 19.4 s) | TOOL-GAP (G1) |

`SessionControllerTest`: `classic` minimized its failure to `openY(): error: local port 5433 cannot be bound ‖
openX(): open`, and the validation fails with `ssh#1 is connected but no data source uses it` — the F2 race with the
threads the other way round. `sc` and `jmm` both reported "Invalid interleaving found, trying to minimize the
scenario" for scenario 1 (`closeX()` before; `openY(); closeY()` ‖ `openX(); openX()`; `closeY()` after) and hit the
120 s limit during the minimization, so their logs have no trace.

## Findings
### F1. Closing one data source tears down the SSH port forward that a concurrent connect has just reused — BUG-SC
- Test: `tests/FindingSshForwardTeardownTest.kt`; logs:
  `out/logs/org.jkiss.dbeaver.model.net.ssh.FindingSshForwardTeardownTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers report the same table):
  ```
  | openX(): open                                     |               |
  | closeX(): closed                                  | openY(): open |
  | tunnelY(): Y: ssh#1 up=true, port 5433 owner=null |               |
  ```
  Sequentially, Y's tunnel works in both orders: Y either reuses X's forward before X closes (the usage count goes to
  2 and back to 1) or sets up a new one after X has removed it.
- Explanation (`AbstractSessionController.java`). `ShareableSession.setupPortForward` is `synchronized` (line 484):
  it looks the forward up (485), and if it exists it logs "Reusing port forward" (487), increments its usage count
  (488) and returns it. `removePortForward` is **not** synchronized (498): it looks the forward up (499),
  decrements the count (502) and, at zero, removes the forward from the SSH connection (503) and then from the map
  (504). The classic trace: X's `DirectSession.disconnect` (347-357) calls `removePortForward`, which decrements
  the count to 0 and starts removing local port 5433 from the SSH connection. Y's `acquireSession` runs meanwhile:
  it finds the shared session (213), `ShareableSession.connect` (445-463) sees X still registered and only adds Y,
  and `setupPortForward` finds the forward still in the map, increments its count from 0 to 1 and returns it.
  `openY` returns "open". X then finishes the removal, deletes the map entry (504), and its `disconnect` (466-481)
  leaves the session up for Y. Y's SSH connection is up, but nothing listens on local port 5433 any more, and the
  controller has forgotten the forward. The plain `HashMap portForwards` (line 415) is also read and written by
  `removePortForward` without the lock that `setupPortForward` holds. Plain interleaving.
- Contract: the controller exists to share one SSH session among data sources ("A shared session is a session that
  can be used for multiple connections", `SSHSessionController.java:91`), and the per-forward usage count exists so
  that a forward shared by two data sources stays up until the last one leaves (lines 486-489, 502-504). The other
  three state-changing methods of `ShareableSession` are `synchronized`.
- Trigger in the application: two data sources with the same SSH host, user and authentication and the same fixed
  local port and remote host/port ("Share tunnels" is on by default), one connecting while the other disconnects.
  Effect: the data source that "connected" has a dead tunnel; its driver connects to a local port where nothing
  listens.
- Hardware: not applicable (an interleaving).
- Upstream: not found (GitHub issue searches: `"port forward" shared tunnel`, `"Reusing port forward"`,
  `removePortForward`, `"cannot be bound"`, `share tunnels SSH session`).
  `removePortForward` has been unsynchronized since shared SSH sessions were introduced (PR #22671, commit
  `0e633b14fb`, 2024-03-19) and is unchanged on `devel` (the pinned commit is its head).
- Confidence: high that the race is real (three checkers, the trace follows lines 484-507); medium on how often users
  meet it, since it needs a fixed local port shared by two data sources.

### F2. Two first connections through the same SSH host open two sessions; with a fixed local port one fails and leaks a connected session — BUG-SC
- Test: `tests/FindingSshDoubleSessionTest.kt`; logs:
  `out/logs/org.jkiss.dbeaver.model.net.ssh.FindingSshDoubleSessionTest.{classic,sc,jmm}.log`; also the random
  `SessionControllerTest` (`classic` FAIL, see Results).
- Scenario and results (`classic`; `sc` and `jmm` report the mirror image, `openX(): open | openY(): error: …`):
  ```
  | openX(): error: local port 5433 cannot be bound | openY(): open |
  | connections(): 2                                |               |
  ```
  Sequentially both opens succeed and share one SSH connection (`connections(): 1`): the second data source finds the
  registered session and reuses its forward.
- Explanation (`AbstractSessionController.java`). `createDirectSession` (72-84) looks up a shared session
  (`getSharedSession`, `sessions.get` at line 213) and otherwise creates a new `ShareableSession`; the comment at
  line 80 says "Session will be registered during connect". The registration (`sessions.put`, line 197) happens
  inside `ShareableSession.connect` (453), after the SSH connection is made (452). Nothing makes the lookup and
  the registration atomic. The classic trace: X finds nothing, creates session 1, connects ssh#1, and is inside
  `sessions.put`. Y runs completely: finds nothing (X's put has not landed), creates session 2, connects ssh#2,
  registers it, and binds local port 5433. X's put then replaces session 2 in the map with session 1, and X's
  `setupPortForward` fails: the port is taken. `acquireSession` (53-70) does not undo the connect, and
  `SSHTunnelImpl.initTunnel` does not store a session it could later release (lines 202-212; the comment at 202 says
  "If acquireSession fails, all previously acquired sessions will not be released"). So ssh#1 stays connected and
  registered for X, which never connected, while Y's session 2 is no longer in the map. By the code (not run): X's
  retries find session 1 and fail on the same port while Y is connected; when Y disconnects,
  `unregisterSession` removes the map entry by destination (line 203), which is session 1's entry, and nothing
  releases session 1 any more.
- Contract: as F1 (one shared session per destination, `SSHSessionController.java:91`; "Session will be registered
  during connect", line 80). Without a fixed local port the two connections both work, and the effect is only a
  second SSH connection where one shared connection is expected.
- Hardware: not applicable (an interleaving).
- Upstream: not found (same searches as F1). #23238 (open, "Cannot connect multiple DB configured with SSH tunnel",
  24.0.1) concerns shared tunnels but describes a sequential failure. #42151 (closed) was a deadlock in the recovery
  of data sources sharing a tunnel, a different bug. Unchanged on `devel`.
- Confidence: medium. The race is certain: three checkers and the random test find it, and the window between the
  lookup and the registration contains the whole SSH handshake (line 452). But the failed connect and the leaked
  session need a fixed local port; without one the effect is a second SSH connection.

### F3. A cache's object list is returned live and its iteration throws ConcurrentModificationException when an object is cached — BUG-SC
- Test: `tests/FindingCacheIterationTest.kt`; logs: `out/logs/FindingCacheIterationTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | put(2, 1): void                            |                 |
  | list(): ConcurrentModificationException #1 | put(3, 1): void |
  | list(): t2=1,t3=1                          |                 |
  ```
  Sequentially `list()` returns `t2=1` or `t2=1,t3=1`. Stack: `ArrayList$Itr.checkForComodification`
  (ArrayList.java:1095) from `ArrayList$Itr.next` (1049).
- Explanation (`AbstractObjectCache.java`). `getCachedObjects` takes `cacheSync` and returns the cache's own
  `objectList` (lines 72-76); the lock is released before the caller looks at the list. `cacheObject` adds to the
  same `ArrayList` under `cacheSync` (106-120, `add` at 112). The caller iterates without the lock, so an add between
  two `next()` calls fails the iterator's modification check. `SimpleObjectCache.getAllObjects` (line 35) and
  `JDBCObjectCache.getAllObjects` (line 78) return the same list; 23 production sites iterate `getAllObjects(...)`
  in a `for` loop, and `AbstractObjectManager.cacheModelObject` (line 54) caches objects created by DDL commands.
- Contract: no Javadoc on `getCachedObjects` (`DBSObjectCache.java:39`). The class is built for concurrent use: every
  method locks `cacheSync` ("Use this monitor to void entire cache object locking", line 48), which protects nothing
  for a caller that gets the live list. The newest code that iterates a cache copies the list under the lock:
  `PostgreSchema.java:907-909`, `synchronized (getCacheSync()) { tables = new ArrayList<>(getCachedObjects()); }`,
  added on 2026-12-08 (commit `e501bcc5c1`, PR #42058).
- Hardware: not applicable (an interleaving).
- Upstream: open issues #17175 ("Can't read tables: null ConcurrentModificationException", 2022) and #21150
  ("Deleting multiple databases causes ConcurrentModificationException", 2023) report CMEs in metadata handling without
  stack traces; they may or may not be this path. Unchanged on `devel`.
- Confidence: medium. The CME follows directly from the code; the contract is evident, not documented.

### F4. A cache refresh drops an object that was cached while the refresh was merging — BUG-SC
- Test: `tests/FindingCacheMergeLostTest.kt`; logs: `out/logs/FindingCacheMergeLostTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | put(2, 1): void   |                 |
  | reload(): void    | put(3, 1): void |
  | list(): t2=1,t3=9 |                 |
  ```
  `reload()` merges `[t2=9, t3=9]` read "from the database". Sequentially the result is `t2=1,t3=1` (put first: the
  merge keeps the cached `t3=1`) or `t2=1,t3=9,t3=1` (put after). The object `t3=1` is lost.
- Explanation (`AbstractObjectCache.java`). `mergeCache` (207-226) builds the merged list under `cacheSync`
  (208-224): it copies the new objects and replaces each by the cached object with the same name (218). It then
  leaves the lock and installs the list with `setCache(objects)` (225), which takes the lock again (181-187). The
  classic trace switches between the `MONITOREXIT` of line 224 and `setCache`: `cacheObject(t3=1)` adds to the old
  list, and `setCache` then replaces the old list with the merged one, which has `t3=9` and not `t3=1`. In the
  application, `JDBCObjectCache.loadObjects` is `synchronized` on the cache object (line 91), not on `cacheSync`, and
  calls `mergeCache` (164); DDL commands call `cacheObject` (`AbstractObjectManager.java:54`) under `cacheSync` only.
  By the code (not run), `PostgreSchema`'s table reload under `cacheSync` (lines 865-874) is undone the same way.
- Contract: the Javadoc of `mergeCache` (lines 202-206): "Merges new cache with existing. If objects with the same
  name were already cached - leave them in cache (because they might be referenced somewhere)." Here `t3=1` was
  cached before the merged list was installed and is replaced by a second instance with the same name.
- Hardware: not applicable (an interleaving).
- Upstream: not found (issue search `mergeCache`: no results). Unchanged on `devel`.
- Confidence: medium. Three checkers find it and the Javadoc is explicit; the window (between two `synchronized`
  blocks of one method) is small, and the effect is a second instance of a metadata object.

## Tool gaps and limitations met
- **G1. The experimental checker is very slow on `IterablePublisher` (L26, partly fixed).** `classic` runs 9000
  invocations of `IterablePublisherTest` in 30 s. Under `sc` and `jmm` the random tests time out at 120 s
  (`IterablePublisherTest`: 8 × 1000; `IterablePublisherSmallTest`: 3 × 300 with an `Int` recorder instead of a
  `StringBuilder`). `ToolGapPublisherTimeoutTest` (one custom scenario, 20 invocations, the executor a plain class
  instead of a lambda) passes in 17.8 s (`sc`) and 19.4 s (`jmm`): about one second per execution, so it is slowness,
  not a hang. The code is a CAS/`wip` drain loop with one `synchronized` block per item and a `this::drain` method
  reference per `scheduleDrain`. No `sc`/`jmm` verdict on random scenarios of the publisher.
- **G2. `sc`/`jmm` time out while minimizing a failure of `SessionControllerTest` (L26).** Both found an invalid
  execution in scenario 1 and spent the rest of the 120 s minimizing it, so the logs show the scenario but no trace.
  The custom-scenario tests of F1 and F2 give `sc`/`jmm` verdicts in 20-41 s. Lock-heavy code: the open path nests the
  monitors of `DirectSession` and `ShareableSession` and the fake's two.
- `[WARN] Failed to get object field offset for field …` for the components of the records `SSHHostConfiguration`,
  `SSHPortForwardConfiguration` and `ShareableSession.PortForwardInfo` (all three checkers). Record fields are final
  and never change, so the warning had no visible effect: no crash, and the traces show the records' accessors.
- No regression of the fixed L-defects was observed.

## Notes
- `ObjectCacheTest`'s `jmm` pass: 104 invocations in 8 scenarios (fewest in one scenario: 6), "exploration exhausted
  in 8 of 8". The operations are single `synchronized (cacheSync)` blocks plus the iteration of `list()`, so few
  executions per scenario are expected. None of the 8 random scenarios had an observable racing pair: `list() ‖ put`
  ran only on an empty or `null` list (scenario 5, after `clear()`); a `reload() ‖ put` was either followed by another
  `reload()` (scenario 4) or lost an object that the put-before-reload order drops too (scenario 1, where `t2` was
  already cached). The finding tests use custom scenarios for that reason.
- `IterablePublisherSmallTest` and `ToolGapPublisherTimeoutTest` were added after the first publisher test timed out,
  to tell a hang from slowness (G1). `IterablePublisherTest` checks under `@Validate` that `onNext` calls never
  overlap, that items arrive in order, that no more items than requested are delivered and that completion is
  signalled once.
- The fake SSH session follows `JSCHSession` (`setupPortForward` → `setPortForwardingL`, `removePortForward` → a
  no-op on a closed session, else `delPortForwardingL`, JSCHSession.java:62-93). The port table throws on a second
  bind as JSch does.
- `upstream/` (with the dbeaver-common clone) was deleted after the work; `upstream-files.txt` lists the source files
  of dbeaver at the commit. `sources/` holds the extracted jsch and equinox sources.
