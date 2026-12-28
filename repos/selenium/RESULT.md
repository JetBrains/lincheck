# SeleniumHQ/selenium — org.seleniumhq.selenium:selenium-grid:4.55.0, org.seleniumhq.selenium:selenium-remote-driver:4.55.0 (with io.netty:netty-codec-http:4.2.21.Final)

JDK 17. 4.55.0 is the newest release on Maven Central (2026-12-12). Its tag `selenium-4.55.0` is commit
`a6f212a93808ec168f1f1f8a16fa73f84fd5e33c` (2026-12-10). The brief pins `trunk` at
`c414d91b86f8883f48e74431405170e2606935c5`; a sparse clone of `java/src` at that commit was used for the survey.
Every file quoted below is identical in the 4.55.0 sources jars and at the pinned commit (`diff`).
The clone was deleted at the end, and `upstream-files.txt` lists its files.
`selenium-grid` was fetched intransitively (`fetch-commands.txt`), so Caffeine, ZeroMQ, Redis and the Kubernetes
client are not in `lib/`. No test needs them.

Budget: 17 of the 18 `hunt-*` calls: 2 fetches, 4 compiles, 8 `hunt-run-class`, 3 `hunt-run`. No jcstress run and no
herd test: the one candidate is a plain interleaving bug.

## Scope
Selenium's JVM code is the Java language bindings (`java/src/org/openqa/selenium`: WebDriver API, remote driver,
CDP/BiDi connections, HTTP clients, JSON) and Selenium Grid (router, distributor, session queue, session map, nodes,
event buses). The survey grep of `GUIDE-RUN3.md` §2 over the 1017 production Java files of `java/src` matched 85
files. The top of the ranking is `ExpectedConditions` and the network-conditions classes (the word "Condition", not
`java.util.concurrent`). The real hits are the Grid's local components, the WebSocket proxies, the CDP/BiDi
connections and `JdkHttpClient`. Most of them run their own executors or need a browser, a socket or an external
service. Four classes have their own coordination and can be built with small fakes. They were tested:

- `org.openqa.selenium.grid.node.local.SessionSlot`: one browser slot of a Node. It is reserved with a CAS on an
  `AtomicBoolean` and holds the running session in a volatile field (SessionSlot.java:66, 70-71). `LocalNode`
  reserves and starts it on the new-session thread, forwards every command through it from request threads
  (LocalNode.java:852), and stops it from a Caffeine removal listener (259, 386). Category (c).
- `org.openqa.selenium.grid.distributor.local.LocalGridModel`: the distributor's model of the nodes and slots. A
  fair `ReentrantReadWriteLock` (line 64) guards a `ConcurrentHashMap`-backed set of immutable `NodeStatus` copies that
  `reserve`, `setSession` and `release` rewrite (lines 324-365, 433-478, 534-553). Category (b). Named in the brief.
- `org.openqa.selenium.grid.router.ProxyWebsocketsIntoGrid.DirectForwardingListener`: the Router's WebSocket hand-off.
  Frames that arrive before the client handshake completes are buffered under a lock. `onUpgrade` drains them and
  publishes the client channel through a volatile field for a lock-free fast path
  (ProxyWebsocketsIntoGrid.java:227-230, 253-273, 285-330). Category (a)/(b). The Node-side twin in
  `ProxyNodeWebsockets` (lines 391-587) is the same code plus slot accounting.
- `org.openqa.selenium.concurrent.Lazy`: double-checked locking over a volatile field (Lazy.java:27-53). `BiDiProvider`
  and `DevToolsProvider` use it to open a driver's BiDi or CDP WebSocket once (BiDiProvider.java:58,
  DevToolsProvider.java:52). Category (c).

The brief's other hints were read and left out: `LocalNewSessionQueue` blocks in a timed `CountDownLatch.await` and
starts its own executor; `LocalSessionMap` keeps its two maps consistent under one monitor; `GuavaEventBus` only
delegates to Guava's `EventBus`. See the inventory.

The tests build the classes directly with fakes (`tests/SeleniumFakes.kt`): an event bus that drops events, a
session factory that returns one of two fake sessions, and a fake browser session whose `execute` returns its own
response object. The hand-off test uses a recording Netty `Channel`. No stubs under `java-src/`: everything runs on
the released jars.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `grid.node.local.SessionSlot` | state machine | CAS on an `AtomicBoolean` (reserve/release) + volatile `currentSession` + `AtomicLong` connection counter | `tests/SessionSlotTest.kt`, `tests/FindingSessionSlotExecuteStopTest.kt` |
| `grid.distributor.local.LocalGridModel` | registry | fair `ReentrantReadWriteLock` over a `ConcurrentHashMap`-backed set of immutable `NodeStatus` copies + `ConcurrentHashMap`s of purge times and health counts | `tests/LocalGridModelTest.kt` |
| `grid.router.ProxyWebsocketsIntoGrid.DirectForwardingListener` | other | pre-handshake `ArrayDeque` and terminal state under `synchronized`; volatile client channel for a lock-free fast path | `tests/ForwardingListenerHandoffTest.kt` |
| `grid.node.ProxyNodeWebsockets.DirectForwardingListener` | other | the same hand-off + slot connection accounting | no: same code as the Router's listener (tested) |
| `concurrent.Lazy` | lazy init | double-checked locking: volatile value + `synchronized` | `tests/LazyTest.kt` |
| `grid.sessionqueue.local.LocalNewSessionQueue` | queue | `ReentrantReadWriteLock` + `ConcurrentLinkedDeque` + `ConcurrentHashMap` of requests, each with a `CountDownLatch`; scheduled timeout task | no: `addToQueue` blocks in a timed `await` (line 223), the constructor starts an executor and registers a JMX bean (line 148); suspicion in Notes |
| `grid.sessionmap.local.LocalSessionMap` | registry | two `ConcurrentHashMap`s changed together under `synchronized(coordinationLock)`; Caffeine cache of removal info | no: one monitor; Caffeine maintenance on the common pool |
| `grid.node.local.LocalNode` | registry | Caffeine cache of `SessionSlot`s (expire after access, removal listener stops the session) + `AtomicInteger` counters + scheduled executors | no: needs a tracer, health checks and three executors; its slot logic is tested through `SessionSlot` (F1) |
| `grid.distributor.local.LocalDistributor` | scheduler | fair `ReentrantReadWriteLock` + scheduled executors + a session-creator executor | no: its executors poll the queue; slot state is in `LocalGridModel` (tested) |
| `grid.distributor.local.LocalNodeRegistry` | registry | fair `ReentrantReadWriteLock` + `ConcurrentHashMap` of health checks + `AtomicBoolean` + scheduled executors | no: runs on its own executors; node state is in `LocalGridModel` |
| `events.local.GuavaEventBus` | event bus | Guava `EventBus` + a plain `LinkedList` of listeners for `close()` | no: delivery is Guava's; the list is written while components are built and read at shutdown |
| `events.zeromq.UnboundZmqEventBus` | event bus | ZeroMQ sockets on own executors + `ConcurrentHashMap` of listener lists | no: needs ZeroMQ sockets and three executors |
| `grid.router.HandleSession` | cache | `ConcurrentHashMap` of node HTTP clients with `AtomicLong` in-use counts; `compute` to take one, scheduled `entrySet().removeIf` to close idle ones | no: own scheduled executor, staleness from `Instant.now()` (lines 158-182); suspicion in Notes |
| `devtools.Connection` | registry | static cached thread pool + `ConcurrentHashMap` of callbacks + `AtomicLong` ids + `ReentrantReadWriteLock` over listeners | no: needs a browser WebSocket; callbacks on a static executor |
| `bidi.Connection` | registry | static cached thread pool + `ConcurrentHashMap` of callbacks + `AtomicLong` ids + fair `ReentrantReadWriteLock` | no: needs a browser WebSocket; callbacks on a static executor |
| `devtools.idealized.Network` | other | volatile filter + `AtomicBoolean` + `ConcurrentHashMap` + `synchronized` auth handlers | no: driven by CDP events of a live browser |
| `grid.config.MemoizedConfig` | cache | `ConcurrentHashMap.computeIfAbsent` memo tables | no: only delegates to `computeIfAbsent` |
| `json.JsonTypeCoercer` (`LazyCoercer`) | lazy init | racy single check of a volatile delegate | no: idempotent (every thread resolves the same coercer) |
| `netty.server.RequestConverter` | other | volatile request/buffer + `AtomicLong` length in a Netty handler | no: runs on its channel's event loop only |
| `grid.node.k8s.OneShotNode` | state machine | plain `driver`/`sessionId`/`client`/`capabilities` fields + `AtomicInteger` | no: needs a real `RemoteWebDriver`; suspicion in Notes |
| `grid.node.kubernetes.KubernetesSessionFactory` | lazy init | volatile Kubernetes client created on first use | no: needs a Kubernetes API client |
| `remote.service.DriverService` | lock | `ReentrantLock` around start/stop of a driver process | no: starts an external process |
| `os.ExternalProcess` | other | worker thread copying output into a `CircularOutputStream`; `AtomicLong`, volatile flag | no: needs an OS process and its thread |
| `io.CircularOutputStream` | buffer | every method `synchronized` | no: every method `synchronized` |
| `io.TemporaryFilesystem` | registry | static `ReentrantReadWriteLock` + shutdown hook | no: file system and static state |
| `net.HostIdentifier` | lazy init | static volatile fields under static `synchronized` getters | no: static state from the network configuration |
| `remote.http.jdk.JdkHttpClient` | other | JDK `HttpClient` on an own thread pool + `AtomicInteger`s + `synchronized` WebSocket sends | no: needs a network peer |

(Packages are under `org.openqa.selenium`.)

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingSessionSlotExecuteStopTest` | `org.openqa.selenium.grid.node.local.SessionSlot` | init `start()`; `execute()` ‖ `stop()`; post `execute()`; 5000 invocations | FAIL | FAIL (no trace, G3) | FAIL (no trace, G3) | BUG-SC (F1) |
| `SessionSlotTest` | `org.openqa.selenium.grid.node.local.SessionSlot` | `start(1\|2)`, `stop()` (one non-parallel group), `execute()`; 8 random × 1000 | not run | not run | PASS (17 invocations, exhausted 8/8) | NO-FINDING (weak: no scenario stops a running session during `execute`) |
| `LocalGridModelTest` | `org.openqa.selenium.grid.distributor.local.LocalGridModel` | `reserve`, `setSession`, `giveBack`, `release` (slot 1\|2), `drain`, `snapshot`; 2 custom + 4 random × 150; loop detection raised | TIMEOUT (4 of 6 scenarios, no failure) | FAIL (hang, G4; first version) | FAIL (hang, G4; first version) | TOOL-GAP |
| `LocalGridModelTest` (first version) | same | 2 custom + 8 random × 1000; default loop detection | FAIL (false hang, G2) | see above | see above | TOOL-GAP |
| `ForwardingListenerHandoffTest` | `org.openqa.selenium.grid.router.ProxyWebsocketsIntoGrid.DirectForwardingListener` | upstream `onBinary(1)`, `onBinary(2)`, `onClose()`/`onError()` ‖ Netty `onUpgrade()`; post `delivered()`; 3 custom × 5000 | not run | not run | PASS (21 invocations, exhausted 3/3) | NO-FINDING |
| `LazyTest` | `org.openqa.selenium.concurrent.Lazy` | `get()`, `peek()`; 8 random × 1000 + `get` ‖ `get`, `get` ‖ `peek`,`peek` | not run | not run | PASS (34 invocations, exhausted 10/10) | NO-FINDING |
| `ToolGapByteArrayViewVarHandleTest` | (JDK `byteArrayViewVarHandle`) | `write()` ‖ `read()`; post `read()` | FAIL (crash) | FAIL (crash) | FAIL (crash) | TOOL-GAP (G1) |
| `ToolGapLockedHashScanHangTest` | (JDK `ReentrantReadWriteLock`, `HashSet`) | `update()` ‖ `update()` | FAIL (false hang) | not run | not run | TOOL-GAP (G2) |

## Findings
### F1. `SessionSlot.execute` throws `NullPointerException` instead of `NoSuchSessionException` when the session stops during a command — BUG-SC
- Test: `tests/FindingSessionSlotExecuteStopTest.kt`; logs: `out/logs/FindingSessionSlotExecuteStopTest.classic.log`
  (with the interleaving), `.sc.log`, `.jmm.log`. Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and observed results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | `start(): started` | |
  | `execute(): NullPointerException` | `stop(): stopped` |
  | `execute(): NoSuchSessionException` | |

  Sequentially, `execute()` returns `s1` (before the stop) or throws `NoSuchSessionException` (after it).
- Explanation: `execute` reads the volatile `currentSession` twice, in the null check (SessionSlot.java:178) and in
  `return currentSession.execute(req)` (182). `stop` stores `currentSession = null` (166) after stopping the session
  (161). The classic trace: thread 1 reads `FakeSession#1` at 178; switch; thread 2 runs `stop` through
  `currentSession = null`, `release()` and the event; thread 1 reads null at 182 and throws. Each read is volatile;
  the two reads together are a check-then-act. `LocalNode` forwards every command with `slot.execute(req)` on the
  request thread (LocalNode.java:852). The Caffeine removal listener stops the session (259, 386) on timeout
  (`expireAfterAccess`, 257), on `LocalNode.stop(id)` (1165, which `executeWebDriverCommand` calls after a
  `DELETE /session`, 853-855) and at shutdown (318, 1170). The Node's `ErrorFilter` (NettyServer.java:125) turns the
  NPE into `500 unknown error` (ErrorCodec.java:59-60) instead of `404 invalid session id` (76).
- Contract: no thread-safety statement on the class. `execute` throws `NoSuchSessionException("No session currently
  running: ...")` for a slot without a session (SessionSlot.java:178-179). The field comment "volatile ensures memory
  visibility across threads when session is set after reservation" (line 70) shows the field is read by other threads.
- Hardware: not needed. It is an interleaving bug, so it is reproducible on any machine with the right timing.
- Upstream: not found. GitHub issue and PR searches for `SessionSlot NullPointerException`, `SessionSlot execute`,
  `"SessionSlot.execute"`, `currentSession volatile SessionSlot` return nothing about it. #16939 ("Improve race conditions in
  Grid session distribution", merged 2026-01-18) made the field volatile and left `execute` as it is. The last
  change to `SessionSlot.java` on `trunk` is 41e422ae79 (2026-03-05), before 4.55.0.
- Fix: read the field once (`ActiveSession session = currentSession;`) and use the local for the check and the call.
- Confidence: high. The classic trace is exact. The only setup is that the session stops while a command is in
  flight, which `LocalNode` allows.

## Tool gaps and limitations met
- **G1 (new): byte-array view VarHandles crash every checker.** `MethodHandles.byteArrayViewVarHandle(...)` returns a
  `java.lang.invoke.VarHandleByteArrayAsShorts$ArrayHandle`. Lincheck lists these classes as VarHandles
  (`lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:647-667`), so it handles the call as an
  atomic method, but `getVarHandleAccessInfo` has no branch for them:
  `IllegalStateException: Unsupported VarHandle type: java.lang.invoke.VarHandleByteArrayAsShorts$ArrayHandle`
  (AtomicMethods.kt:457), "Wow! You've caught a bug in Lincheck". Netty 4.2 writes heap-buffer shorts this way
  (`HeapByteBufUtil.setShort` → `VarHandleByteBufferAccess.setShortBE`), for example in every `CloseWebSocketFrame`
  constructor, so the first hand-off test crashed in all checkers (`out/logs/netty-varhandle-crash/`).
  Reproducer: `tests/ToolGapByteArrayViewVarHandleTest.kt`, with no Netty code (classic, sc and jmm FAIL). Workaround:
  `System.setProperty("io.netty.varHandle.enabled", "false")` before Netty loads, as `ForwardingListenerHandoffTest`
  does. No listed defect id.
- **G2 (new): classic reports a false hang when a lock holder scans hash tables.** Two threads contend for a fair
  `ReentrantReadWriteLock`. Each pass of the holder over a 16-bucket `HashMap` table (`HashMap.HashIterator.<init>`,
  16 iterations) is taken for a spin loop ("switch (reason: active lock detected)") and forces a switch to the waiter.
  The waiter then runs up to 10 more iterations of `AbstractQueuedSynchronizer.acquire`'s loop
  (AbstractQueuedSynchronizer.java:656). After a few scans it crosses the loop bound (50, "loop(51 iterations)"), and
  classic reports "The execution has hung", although the holder ends after a bounded number of steps.
  Met in `LocalGridModel` (`reserve(1)` ‖ `reserve(1)`, `out/logs/default-loop-detection/LocalGridModelTest.classic.log`).
  Reproducer: `tests/ToolGapLockedHashScanHangTest.kt` (classic FAIL in 7 s). With
  `loopIterationsBeforeThreadSwitch = 100, loopBound = 1000`, `LocalGridModelTest` gets through the scenario without
  a hang, but it is so slow that 1000 invocations of the second scenario do not finish in 120 s
  (`out/logs/raised-loop-detection-1000-invocations/`), and 150 invocations per scenario finish 4 of 6 scenarios.
  Related to the run-3 await-loop pitfall (mall); no listed defect id.
- **G3 (known: spotube G1, `repos/spotube/tests/ToolGapWallClockReplayTest.kt`): the wall clock through `Instant.now()`
  is not deterministic.** `SessionSlot.stop` takes `Instant.now()` (line 157) and `Event`'s constructor writes it into
  the event's JSON (Event.java:45). Under sc/jmm the replay then reads other characters in `JsonOutput.writeEscaped`:
  "Expected to replay event with label [1, 1372] Read^req(String[]@127[52]) but got Read^req(String[]@127[53])".
  F1's sc and jmm reports keep the invalid results, but say "The execution trace is unavailable: Non-determinism
  found".
- **G4 (not reduced): sc and jmm hang on `LocalGridModel`.** Both checkers report "The execution has hung, see the
  thread dump" in the first scenario (`reserve(1), setSession(1)` ‖ `reserve(1), snapshot()`); the runs ended after
  73 s (jmm) and 88 s (sc). Thread 0 is inside the checker's monitor handling (`sun.nio.ch.lincheck.Injections.lock`, called from
  `ConcurrentHashMap.replaceNode` under `LocalGridModel.amend`, line 541). Thread 1 waits in `AbstractQueuedSynchronizer.acquire`
  for the read lock (`getSnapshot`, line 369). This may be L26 (lock-heavy code is slow under sc/jmm, partly fixed).
  The wall clock also enters the model: `Slot.hashCode` includes `lastStarted.toEpochMilli()` (Slot.java:129),
  set from `Instant.now()` in `LocalGridModel.reserve` (line 512). So the bins of the `ConcurrentHashMap` of nodes
  can differ between an execution and its replay. But the logs show no replay error. Logs:
  `out/logs/default-loop-detection/LocalGridModelTest.sc.log`, `.jmm.log`. Not rerun with the second version: no
  budget, and G3/G4 would block it the same way.

## Notes
- **Wrong test fixed.** The first `LazyTest` had a `calls()` operation that reads the supplier's call counter
  in parallel with `get()`. The counter moves inside the supplier, before the value is published, so
  `calls(): 1, peek(): -1 ‖ get(): 1` is not linearizable by construction (`out/logs/lazy-wrong-test/`). The counter
  is no longer an operation. A second supplier call would still show as a value of 2.
- **Superseded logs.** `out/logs/default-loop-detection/` has all three runs of the first `LocalGridModelTest`
  (8 random × 1000, default loop detection). `out/logs/raised-loop-detection-1000-invocations/` has the classic run
  with raised loop detection and 1000 invocations (TIMEOUT in the second scenario). `out/logs/netty-varhandle-crash/`
  has the sc and classic crashes of the first hand-off test; its jmm crash log was overwritten by the passing run.
- **`SessionSlotTest` is weak.** Its random scenarios never stop a running session while `execute` runs, so its jmm
  pass says little. `FindingSessionSlotExecuteStopTest` covers that case. `start` and `stop` share a non-parallel group
  because `LocalNode` never starts and stops one slot at the same time.
- **Code-reading suspicions, not tested:**
  - `LocalNewSessionQueue.addToQueue`: when `data.latch.await` times out (line 223), the request is not cancelled.
    `complete` can still take the write lock first, find the request and `setResult` it (lines 431-456, 548-557).
    Then it returns true, so `LocalDistributor` does not stop the new session (LocalDistributor.java:634-642), while
    the client gets "New session request timed out". The window is narrow, because the queue's own timeout task
    usually fails the request first.
  - `HandleSession`'s cleanup checks `inUse == 0` and closes the client inside `entrySet().removeIf` (lines 162-183).
    A request can take the same entry with `compute` (lines 298-313) after the check. It would then use a closed
    client.
  - `LocalNode.getSession` calls `slot.getSession()` twice (LocalNode.java:818, 822). `SessionSlot.stop` clears
    `currentSession` before `release()` (SessionSlot.java:166, 168), so `getSession()` can return null in between.
    This is the same family as F1.
  - `OneShotNode` keeps `driver`, `sessionId`, `client` and `capabilities` in plain fields (lines 110-113). `newSession`
    writes them without a lock (lines 212-213), and request threads and `stop` (line 404) read them.
- The test sources cite line numbers of the 4.55.0 sources jars (`sources/`).
