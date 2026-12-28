# alibaba/arthas — com.taobao.arthas:arthas-common:4.3.6, com.taobao.arthas:arthas-mcp-server:4.3.6

JDK 17. 4.3.6 is the newest release on Maven Central (2026-12-12). Its tag `arthas-all-4.3.6` is the commit pinned in
the brief, `f320dddd3a7041135834aa6cc208a60bf6d4b8dc`, which is also the head of `master` (sparse clone,
`git rev-parse HEAD`). The sources jars of both artifacts are identical to that commit for every file quoted below
(`diff`). The other modules (arthas-core, client, tunnel-*) were read in the sparse clone for the survey only.
The clone was deleted at the end, and `upstream-files.txt` lists its files.

Budget: 12 of the 18 `hunt-*` calls: 1 fetch, 2 compiles, 8 `hunt-run-class`, 1 `hunt-run`. No jcstress run (no
store-buffering candidate). `hunt-herd` (free) for F3.

## Scope
Arthas is a diagnostic agent: a bytecode-instrumentation core (`arthas-core`: commands, advice listeners, a
termd/Netty shell and HTTP API), a common module, an MCP server (`arthas-mcp-server`, new in 2025-2026), a telnet
client, a tunnel server and labs modules. The survey grep of `GUIDE-RUN3.md` §2 over the production sources of all
modules (856 Java files) matched 173 files; the classes at the top of the ranking were read. Most coordination
is `synchronized` state machines from termd, JDK concurrent collections, and `CompletableFuture` pipelines on the
common pool. Classes with their own logic are listed in the inventory. Three were tested, in the order of `GUIDE.md` §3a:

- `com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap` (arthas-common): a copy of Netty 3's weak-key
  version of the JSR-166 segmented `ConcurrentHashMap`. `get` reads the plain table slots without the lock and relies
  on the volatile `count`, `table` and `HashEntry.valueRef`. Category (a)/(2): the only lock-free structure with plain
  array slots in the repository. It is the class-loader registry of `AdviceListenerManager` (line 101), read on
  every advised method call. Contract: "An alternative weak-key ConcurrentMap which is similar to ConcurrentHashMap"
  (ConcurrentWeakKeyHashMap.java:43-48). Tested with one segment of capacity 2, so that keys collide and the third
  key rehashes.
- `com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore` (arthas-mcp-server): the per-MCP-session
  store of outbound events kept for stream resumability. A `ConcurrentHashMap` of plain `ArrayList`s and an
  `AtomicLong` id. Category (c). It is written by every outbound request and notification of a session
  (McpStreamableServerSession.java:369, 411).
- `com.taobao.arthas.mcp.server.session.ArthasCommandSessionManager` (arthas-mcp-server): binds an MCP session to its
  Arthas command session. It does a get, create, put on a `ConcurrentHashMap` for every request of the session
  (McpStreamableServerSession.java:182, 223, 459). Category (c). Its collaborator `CommandExecutor` (an interface;
  arthas-core's `CommandExecutorImpl` opens real Arthas sessions) is replaced by a fake that counts open sessions
  (`tests/ArthasSupport.kt`).

The starting points of the brief, checked against the sources:
- `SharingResultDistributorImpl`: its constructor starts a distributor thread that polls forever
  (SharingResultDistributorImpl.java:38-44, 70-117). It cannot be built without that thread, so it was not tested
  (inventory).
- `PackingResultDistributorImpl`: only delegates to an `ArrayBlockingQueue`.
- `AdviceListenerManager`: all static, and its static initializer needs `ArthasBootstrap.getInstance()`'s scheduler
  (lines 57-99). Its map is the tested `ConcurrentWeakKeyHashMap`.
- `com.taobao.arthas.core.shell.session`: `SessionImpl` is one CAS on an `AtomicInteger`. `SessionManagerImpl`
  starts a scheduler in its constructor.
- `LocalSessionManager` does not exist. The HTTP session classes are `HttpSessionManager` and `LRUCache`
  (`synchronized`).
- `LogUtil`: static logger configuration with no concurrency logic.

No class is a vendored copy of a structure of the earlier runs. `ConcurrentWeakKeyHashMap` is a sibling of the
JSR-166-derived maps tested in hazelcast (`ConcurrentReferenceHashMap`, NO-FINDING) and groovy
(`ConcurrentReferenceHashMap`, NO-FINDING; `ConcurrentReaderHashMap`, a finding). Like those two
`ConcurrentReferenceHashMap`s, it has a volatile `table` field.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap` | map | segments extending `ReentrantLock`; lock-free `get` over plain table slots, volatile `count`/`table`/`valueRef`, final `next`; weak keys | `tests/ConcurrentWeakKeyHashMapTest.kt` (two classes), `tests/FindingWeakKeyMapReadBackTest.kt` |
| `com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore` | registry (event log) | `ConcurrentHashMap` of plain `ArrayList`s, `AtomicLong` ids, no lock | `tests/InMemoryEventStoreTest.kt`, `tests/FindingEventStoreLostEventTest.kt` |
| `com.taobao.arthas.mcp.server.session.ArthasCommandSessionManager` | registry | `ConcurrentHashMap` get, create, put; task sessions under `synchronized (taskSessionBindings)` | `tests/ArthasCommandSessionManagerTest.kt`, `tests/FindingCommandSessionDuplicateTest.kt` |
| `com.taobao.arthas.core.distribution.impl.SharingResultDistributorImpl` (+ inner `SharingResultConsumerImpl`) | event bus | `ArrayBlockingQueue` + own distributor thread; consumers in a `CopyOnWriteArrayList`; history queue under a `ReentrantLock` | no: the constructor starts a thread that polls the queue forever (lines 38-44, 70-117); untested suspicion in Notes |
| `com.taobao.arthas.core.distribution.impl.ResultConsumerImpl` | buffer | `ArrayBlockingQueue` with drop-oldest `offer`/`poll` loop; long poll under `tryLock(500 ms)` with timed `poll` and wall-clock batching; plain `closed` | no: the long poll is driven by `System.currentTimeMillis` and 100 ms timed polls (lines 52-107); the plain `closed` flag only delays the exit of a poll |
| `com.taobao.arthas.core.advisor.AdviceListenerManager` (+ `ClassLoaderAdviceListenerManager`) | registry | static `ConcurrentWeakKeyHashMap` with `putIfAbsent`; per-loader copy-on-write lists in a `ConcurrentHashMap`, built under `synchronized`; static cleanup task | no: static state; the static initializer needs `ArthasBootstrap`'s scheduler (lines 57-99); the map is tested; writers copy the list under a lock and publish it through `ConcurrentHashMap.put` |
| `com.taobao.arthas.core.command.monitor200.MonitorAdviceListener` | counter | CAS on an `AtomicReference<MonitorData>` per method; a `Timer` swaps the data out with CAS | no: package-private, needs `MonitorCommand`, `CommandProcess` and a `Timer`; each snapshot is published only through the CAS |
| `com.taobao.arthas.core.util.metrics.RateCounter` | counter | `AtomicLong` count + `AtomicLongArray` reservoir with random replacement | no: an average-rate statistic with random sampling, approximate by design |
| `com.taobao.arthas.core.shell.session.impl.SessionImpl` | lock | try-lock by CAS on an `AtomicInteger`; attributes in a `ConcurrentHashMap` | no: one CAS, nothing beyond the JDK atomic |
| `com.taobao.arthas.core.shell.session.impl.SessionManagerImpl` | registry | `ConcurrentHashMap` + scheduled eviction | no: starts a scheduler thread in its constructor (line 48) |
| `com.taobao.arthas.core.shell.term.impl.http.session.LRUCache` | cache | `synchronized` `LinkedHashMap` | no: every method `synchronized` |
| `com.taobao.arthas.core.shell.history.impl.HistoryManagerImpl` | other | `synchronized` `ArrayList` | no: every method `synchronized` |
| `com.taobao.arthas.core.shell.system.impl.ProcessImpl`, `JobImpl`, `JobControllerImpl` | state machine | `synchronized` + volatile status (termd's process model) | no: needs terminals, sessions and command handlers |
| `com.taobao.arthas.core.shell.impl.ShellServerImpl` | other | `synchronized` lifecycle + `AtomicInteger` countdown | no: server lifecycle, needs term servers |
| `com.taobao.arthas.core.command.klass100.RetransformCommand` (static entries) | registry | static volatile copy-on-write list replaced under `synchronized` static methods; double-checked init of a static volatile transformer | no: static state; copy-on-write under one lock |
| `com.taobao.arthas.core.util.matcher.RegexMatcher` | lazy init | racy volatile cache of a compiled `Pattern` | no: idempotent; every thread computes the same pattern |
| `com.taobao.arthas.mcp.server.task.InMemoryTaskStore` | state machine | `ConcurrentSkipListMap.computeIfPresent` with side effects inside the remapping function; every method in `CompletableFuture.supplyAsync`; cleanup scheduler | no: every operation runs on the common `ForkJoinPool`, and the constructor starts a scheduled executor (lines 102-108); untested suspicion in Notes |
| `com.taobao.arthas.mcp.server.task.InMemoryTaskMessageQueue` | queue | `ConcurrentHashMap` of `ConcurrentLinkedQueue`s; every method in `CompletableFuture.runAsync/supplyAsync`; `waitForResponse` polls with `Thread.sleep` | no: runs on the common `ForkJoinPool` |
| `com.taobao.arthas.mcp.server.protocol.spec.McpStreamableServerSession` | registry | `ConcurrentHashMap`s of streams and pending responses; `AtomicReference` listening stream | no: needs transports and handlers; it is the caller of the two tested MCP classes |
| `com.taobao.arthas.mcp.server.protocol.server.McpNettyServer` (`addTool`, `removeTool`, …) | registry | duplicate-name check, then `add` on a `CopyOnWriteArrayList`, inside `supplyAsync` | no: runs on the common `ForkJoinPool` |
| `com.taobao.arthas.mcp.server.task.ServerTaskToolHandler` | registry | registration under `synchronized (toolRegistrationLock)`, `CopyOnWriteArrayList` + `ConcurrentHashMap` | no: registration under one lock |
| `com.taobao.arthas.mcp.server.tool.DefaultToolCallbackProvider` | lazy init | double-checked locking on a non-volatile array field | no: the scan reads the class path (I/O, class loading); its only caller runs it once at start-up (ArthasMcpServer.java:151) |
| `com.taobao.arthas.mcp.server.util.KeepAliveScheduler` | scheduler | `AtomicBoolean` + volatile `ScheduledFuture` over a `ScheduledExecutorService` | no: wraps a JDK scheduler |
| `org.apache.commons.net.telnet.TelnetInputStream` (arthas-client, vendored commons-net) | buffer | `synchronized` circular `int[2049]` queue with `wait`/`notify` between its reader thread and the consumer | no: `run()` exits at once unless `_start()` has started the reader thread (lines 82-102, 599) |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc`
does not pass either. Random tests: 2 threads × 2 operations, 1 operation before (2 for the map), 1 after. Finding
tests: one custom scenario, 3000 invocations, no minimization.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ConcurrentWeakKeyHashMapTest | com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap | put, get, remove; 3 custom scenarios (clone on remove, rehash, remove + re-put) | not run | PASS (exhausted, 36 executions) | FAIL (scenario 3) | JMM-SPEC-ONLY (F3) |
| ConcurrentWeakKeyHashMapRandomTest | com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap | put, putIfAbsent, replace, get, containsKey, remove; 5 random × 400 | PASS (2000 invocations) | TIMEOUT (in scenario 4) | TIMEOUT (in scenario 2) | NO-FINDING |
| FindingWeakKeyMapReadBackTest | com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap | put(2,1), put(3,1); remove(3), put(3,2) ‖ get(3), get(3); get(2) | PASS (3000 invocations) | PASS (exhausted, 20 executions) | FAIL | JMM-SPEC-ONLY (F3) |
| InMemoryEventStoreTest | com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore | store, events, removeSession; 6 random × 500 | FAIL | FAIL | TIMEOUT | BUG-SC (F1) |
| FindingEventStoreLostEventTest | com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore | store(); store() ‖ store(); events() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ArthasCommandSessionManagerTest | com.taobao.arthas.mcp.server.session.ArthasCommandSessionManager | request, close, openSessions; 6 random × 500 | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingCommandSessionDuplicateTest | com.taobao.arthas.mcp.server.session.ArthasCommandSessionManager | request() ‖ request(); close(), openSessions() | FAIL | FAIL | FAIL | BUG-SC (F2) |

## Findings

### F1. `InMemoryEventStore`: two events stored at the same time for one MCP session; one is lost — BUG-SC
- Test: `tests/FindingEventStoreLostEventTest.kt`; logs: `out/logs/FindingEventStoreLostEventTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers; `events()` is the count and sorted ids of the session's list):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* store(): 1 | |
  | store(): 2 | store(): 3 |
  | *after:* events(): 2: [1, 3] | |

  The random test `InMemoryEventStoreTest` shows two more outcomes of the same class:
  `store(): 2 ‖ store(): ArrayIndexOutOfBoundsException` (classic, a new session: one thread reads the empty initial
  array, the other grows it and writes size 1, the first then writes slot 1 of the empty array), and
  `removeSession() ‖ store(): NullPointerException` (sc: `storeEvent` re-reads the map at line 70 after
  `removeSessionEvents` removed the list, and `events.size()` at line 71 throws). The first version of the finding
  test listed the ids in list order, and classic reported `store(): 3 ‖ store(): 2` with list `1,3,2` (ids out of
  list order, `out/logs/FindingEventStoreLostEventTest.v1-unsorted.classic.log`); sc and jmm reported the lost event.
- Explanation: `storeEvent` appends to `sessionEvents.computeIfAbsent(sessionId, k -> new ArrayList<>())`
  (InMemoryEventStore.java:66) without a lock. JDK 17 `ArrayList.add` reads `size` (ArrayList.java:467), stores
  `elementData[s] = e` (455) and then `size = s + 1` (456). In the classic trace thread 1 stores event 2 into slot 1
  and is preempted before the size store. Thread 2 reads size 1, overwrites slot 1 with event 3 and sets size 2.
  Thread 1 then sets size 2 as well. Both calls return an id, and event 2 is gone. A plain interleaving.
- Contract: the class and `EventStore` say nothing about threads. The intent is evident from the
  `ConcurrentHashMap` and the global `AtomicLong` counter (lines 28-38). The callers make concurrent use real. Each
  MCP session has one store (DefaultMcpStreamableServerSessionFactory.java:64), and every outbound request and
  notification of any stream of the session stores itself first (McpStreamableServerSession.java:369-370,
  411-412). Arthas's streaming tools send progress notifications from the thread that runs the tool
  (arthas-core StreamableToolUtils.java:313-321). The purpose: "Supports event persistence and stream resumability
  for MCP Streamable HTTP protocol" (EventStore.java:10). JDK: "If multiple threads access an ArrayList instance
  concurrently, and at least one of the threads modifies the list structurally, it must be synchronized
  externally" (`ArrayList` class Javadoc).
- Hardware: not needed (plain interleaving).
- Upstream: not found (GitHub search of alibaba/arthas for `InMemoryEventStore` and `storeEvent`: no issue or PR).
  The file is unchanged since it was added (last commit 1712ecec, 2025-12-08, "move arthas-mcp-server module path").
- Confidence: high that the race is real. Medium-high that it matters: it needs two outbound messages of one MCP
  session at the same time, for example progress notifications of two concurrent tool calls. The lost event only
  matters to a client that resumes a broken stream. The `ArrayIndexOutOfBoundsException` and the
  `NullPointerException` are caught and logged by the callers, and the message is then sent without an event id.

### F2. `ArthasCommandSessionManager`: two concurrent first requests of an MCP session create two Arthas sessions; one leaks — BUG-SC
- Test: `tests/FindingCommandSessionDuplicateTest.kt`; logs: `out/logs/FindingCommandSessionDuplicateTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (classic; sc and jmm report the same with the threads swapped):

  | Thread 1 | Thread 2 |
  |---|---|
  | request(): a2 | request(): a1 |
  | *after:* close(): void | |
  | *after:* openSessions(): 1 | |

  `request()` is `getCommandSession("m", null).getArthasSessionId()`. The random test `ArthasCommandSessionManagerTest`
  minimizes to `request(): a1 ‖ request(): a2` under all three checkers.
- Explanation: `getCommandSession` does `sessionBindings.get(mcpSessionId)` (ArthasCommandSessionManager.java:101).
  When it gets `null`, it calls `createCommandSession` (line 104, which calls `commandExecutor.createSession(true)` at
  line 82) and then `sessionBindings.put` (line 105). There is no `putIfAbsent`/`computeIfAbsent`. Both threads
  see `null` and both create a session. The second `put` replaces the first binding. The two requests then run
  in different Arthas sessions. `closeCommandSession` (lines 157-163) closes only the session still in the map.
- Contract: "Manager for MCP-to-Command session bindings. Handles the lifecycle of command sessions associated with
  MCP sessions." (lines 15-16). One binding per MCP session in a `ConcurrentHashMap`, and every request and
  notification of the session asks for it (McpStreamableServerSession.java:85, 182, 223, 459). The requests are
  separate HTTP POSTs, served by a multi-threaded Netty worker group (arthas-core ArthasBootstrap.java:458). A leaked
  Arthas session keeps the result-distributor thread that arthas-core starts for it (CommandExecutorImpl.java:291,
  SharingResultDistributorImpl.java:41-43) until Arthas's inactivity eviction (SessionManagerImpl.java:142-169).
- Hardware: not needed (plain interleaving).
- Upstream: not found. The class was introduced and reworked in #3096, #3106, #3140 and #3182 (all merged); none
  mentions this race. The file is unchanged on `master` (last commit 518238a3, 2026-06-09).
- Confidence: high that the race is real. Medium for impact: the window is the creation of the first binding (or
  the re-creation after 25 idle minutes, lines 107-120, the same get-then-put). It needs the client to send two
  messages of a new session at the same time, for example `notifications/initialized` together with its first
  request, or parallel first tool calls.

### F3. `ConcurrentWeakKeyHashMap`: `get(3)` returns the re-put value and the next `get(3)` returns null (read-read incoherence) — JMM-SPEC-ONLY
- Test: `tests/FindingWeakKeyMapReadBackTest.kt`; logs: `out/logs/FindingWeakKeyMapReadBackTest.{classic,sc,jmm}.log`
  (first seen as scenario 3 of `ConcurrentWeakKeyHashMapTest`, `out/logs/ConcurrentWeakKeyHashMapTest.jmm.log`).
- Scenario and results (jmm only; classic PASS with 3000 invocations, sc PASS exhausted with 20 executions):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* put(2, 1): null, put(3, 1): null | |
  | remove(3): 1 | get(3): 2 |
  | put(3, 2): null | get(3): null |
  | *after:* get(2): 1 | |

- Explanation: keys 2 and 3 share bin 1. `remove(3)` stores the remaining chain into the slot with a plain array
  store, `tab[index] = newFirst` (ConcurrentWeakKeyHashMap.java:601, `W245` in the graph), then `count = 1`
  (volatile, line 602). `put(3, 2)` allocates the new entry, whose constructor writes the volatile `valueRef`
  (line 198). It then stores the entry into the slot with a plain store (line 488) and writes `count = 2` (489). The
  first `get(3)` reads `count` = 1 (line 367, from line 602). It reads the slot with a plain load
  (`getFirst`, line 339) and gets the new entry. Then it reads its volatile `valueRef` = 2 (line 371). The second
  `get(3)` reads `count` = 1 again. It loads the slot again (line 339) and gets the older chain from line 601, where
  key 3 is absent. Two plain loads of one location by one thread return the newer and then the older store. The
  volatile `valueRef` read synchronizes with the constructor only, which comes before the slot store, so no
  happens-before edge forbids it.
- Model check: `herd/WeakKeyMapGetReadBack.java.litmus` (the accesses as Java access modes): JAM21 **Sometimes**.
  `herd/WeakKeyMapGetReadBack.litmus` (AArch64 as HotSpot compiles it: `STR`/`STLR`/`DMB ISHST` on the writer,
  `LDAR`/`LDR` on the reader): Arm **Never**. Per-location coherence of loads (CoRR) holds on every architecture
  HotSpot runs on, and the second load also comes after three `LDAR`s. Addendum B1.2: `JMM-SPEC-ONLY`, not a bug.
- Contract: "similar to ConcurrentHashMap" (lines 43-48). Under SC and on hardware the map behaves.
- Hardware: not reproducible (needs read-read incoherence).
- Upstream: not checked further (not a bug). The file is unchanged since 2021 (58b53813).
- Confidence: high that the checker's execution uses read-read incoherence on the plain slot (the graph's
  reads-from edges and the herd results agree).

## Tool gaps and limitations met
- None new. The experimental build build handled `ReentrantLock` subclasses, `ConcurrentHashMap`, `ArrayList` growth,
  reflective field reads, `Instant.now()` and `System.currentTimeMillis()` (constant under the checker) without
  trouble.
- `ConcurrentWeakKeyHashMapRandomTest` timed out under `sc` (4th of 5 scenarios) and `jmm` (2nd scenario) at 120 s:
  the segment `ReentrantLock` on every write is slow under the event-structure checker (L26, partly fixed). Its
  hazelcast and groovy twins timed out the same way. `classic` passed all five scenarios. `InMemoryEventStoreTest`
  timed out under `jmm` too; its `sc` and `classic` runs failed.
- The `sc`/`jmm` logs of the map tests print `[WARN] Failed to get object field offset for field arg$1` (and
  `arg$2`). These are fields of a JVM-generated lambda class. The scenarios still ran to exhaustion or to the
  reported failure.
- The F3 execution is a relaxed-model shape that JAM21 allows and hardware forbids (addendum B1.2). It is recorded
  as `JMM-SPEC-ONLY`, not as a tool gap.

## Notes
- Untested suspicions, for whoever looks next. Both come from reading the code, and neither was run.
  - `SharingResultDistributorImpl.addConsumer` copies the shared history to the new consumer (line 149) and only
    then adds it to `consumers` (line 151). The distributor thread appends each result to the history (line 75)
    and then walks `consumers` (lines 84-90). A result appended between `copyTo` and `consumers.add` reaches
    neither the copy nor the new consumer, and one appended just before `copyTo` but distributed after `add`
    reaches it twice.
  - `InMemoryTaskStore` runs side effects inside `ConcurrentSkipListMap.computeIfPresent`: `results.put` in
    `storeTaskResult` (line 260) and `cancellationRequests.add` in `requestCancellation` (line 357). JDK 17 says
    "The function is NOT guaranteed to be applied once atomically" (ConcurrentSkipListMap.java:1468-1471), and the
    implementation re-applies it after a failed CAS (lines 1485-1494). So a result can be stored for a task that a
    concurrent cancel turned `CANCELLED`, and a cancellation can be recorded for a task that a concurrent completion
    made terminal.
- A sequential defect seen while reading, outside the scope of the checkers: `InMemoryEventStore.getEventsForSession`
  removes the matching event from the list inside a for-each over the same `ArrayList` (lines 99-111). The next
  `next()` throws `ConcurrentModificationException`, unless the match is the second-to-last element. Then the loop
  ends and the last event is skipped. `fromEventId == null` returns an empty stream (lines 92-94), although
  `McpStreamableServerSession.replay` documents null as "replay from the beginning" (lines 146-151).
- The tests read `InMemoryEventStore`'s private `sessionEvents` with a reflective `Field.get` (by index, no
  iterator), as the observation of the stored events (`tests/ArthasSupport.kt`). No library code is replaced. The
  only fake is the `CommandExecutor` interface of `ArthasCommandSessionManager`.
- `FindingEventStoreLostEventTest` was changed once, from ids in list order to count plus sorted ids, so that only a
  lost event counts. The logs of the first version are kept as `out/logs/FindingEventStoreLostEventTest.v1-unsorted.*.log`.
