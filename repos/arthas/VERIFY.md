# Verification — alibaba/arthas (arthas-common 4.3.6, arthas-mcp-server 4.3.6)

Verifier's re-check of the testing agent's candidates (`RESULT.md`, `findings.json`).
Sources read: `sources/` (the 4.3.6 sources jars), JDK 17 `ArrayList.java` (openjdk/jdk17u),
and arthas-core files of the tag commit `f320dddd` fetched from GitHub (`ArthasBootstrap`, `ProtocolDetectHandler`,
`HttpRequestHandler`, `CommandExecutorImpl`, `SessionManagerImpl`, `SharingResultDistributorImpl`,
`StreamableToolUtils`, the 40 files of `core/.../core/mcp/`).
Upstream checked with GET requests only.
`f320dddd` is both the `arthas-all-4.3.6` tag and the head of `master` (2026-12-01), so "fixed on master" cannot apply.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `InMemoryEventStore`: two events stored at once, one lost (BUG-SC) | **REAL-BUG** (BUG-SC, high; latent in Arthas) | source of `storeEvent` and JDK 17 `ArrayList.add`; a new public-API test (no reflection) FAILs under classic, sc and jmm; the agent's classic re-run FAILs; callers; replay is disabled in 4.3.6 (notes) |
| F2 `ArthasCommandSessionManager`: two first requests create two Arthas sessions, one leaks (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source of `getCommandSession`/`closeCommandSession`; classic re-run FAIL; threading of the callers in arthas-core; leak path in arthas-core; issue search |
| F3 `ConcurrentWeakKeyHashMap`: `get` goes back in time (JMM-SPEC-ONLY) | **SPEC-ONLY** | source lines; reads-from edges of the jmm graph; herd re-run: JAM21 Sometimes, AArch64 Never |
| F4 (new, from the agent's Notes) `InMemoryEventStore.getEventsForSession` throws `ConcurrentModificationException` | **REAL-BUG** (BUG-SINGLE-THREAD, high; no live caller in 4.1.4-4.3.6) | source of the loop and JDK 17 `ArrayList.Itr`; plain JUnit test FAIL; classic FAIL; callers in 4.1.0, 4.1.3 and 4.3.6; issue/PR search |

No tool gaps were reported, and none were met (`"tool_gaps": []`).
The agent's untested suspicions (`SharingResultDistributorImpl.addConsumer`, `InMemoryTaskStore` side effects inside
`computeIfPresent`) were not tested by the verifier either.

## F1. `InMemoryEventStore.storeEvent`: two events stored at the same time for one MCP session, one is lost

**Source.** `storeEvent` (`InMemoryEventStore.java:60-83`) takes an id from the `AtomicLong` (line 61) and appends
with `sessionEvents.computeIfAbsent(sessionId, k -> new ArrayList<>()).add(event)` (line 66), with no lock.
JDK 17 `ArrayList.add(E)` does `modCount++; add(e, elementData, size)` (`ArrayList.java:465-469`), and the helper
stores `elementData[s] = e` and then `size = s + 1` (452-457). Two threads that both read `size` 1 write slot 1 one
after the other; the second overwrites the first. The agent's explanation and line numbers are correct. The same
race throws `ArrayIndexOutOfBoundsException` on a new session (one thread evaluates the arguments `elementData` = the
empty array, then `size` = 1 after the other thread's whole `add`, and writes index 1 of a zero-length array), and
`NullPointerException` at line 71 when `removeSessionEvents` (line 141) runs between lines 66 and 70.

**Private state (the coordinator's question).** The agent's test reads the private `sessionEvents` list by
reflection. The list matters because it is the only thing the store's replay method reads:
`getEventsForSession(sessionId, fromEventId)` walks it (lines 87, 99-111), and an event that is not in it cannot be
replayed. To show the effect through the public API only, the verifier wrote `tests/FindingEventStoreLostEventPublicTest.kt`:
the same scenario, with a post operation that asks `getEventsForSession("s", id)` for each id 1, 2, 3 whether it finds
the event (a stored id gives a non-empty stream, or the `ConcurrentModificationException` of F4, which happens only
after a match; an id that is not stored gives an empty stream, lines 99-113). All three checkers FAIL with
`store(): 1; store(): 2 ‖ store(): 3; replayable(): 1,3`: `storeEvent` returned `"2"`, but the store's own replay
cannot find event 2. The classic trace is the agent's interleaving (T1 writes slot 1, switch, T2 writes slot 1 and
size 2, T1 writes size 2). The `ArrayIndexOutOfBoundsException` is a public-API effect as well (`storeEvent` throws:
`out/logs/InMemoryEventStoreTest.classic.log`).

**Contract.** No thread-safety sentence. `EventStore.java:9-10`: "EventStore interface for storing and replaying
JSON-RPC events. Supports event persistence and stream resumability for MCP Streamable HTTP protocol." Concurrent use
is evident: the class uses a `ConcurrentHashMap` and an `AtomicLong` (lines 28-38); each MCP session has one store
(`DefaultMcpStreamableServerSessionFactory.java:64`), written by every outbound request and notification of every
stream of the session (`McpStreamableServerSession.java:369-370, 411-412`); progress notifications are sent from the
thread that runs the tool (arthas-core `StreamableToolUtils.java:313-321`); the MCP HTTP handler runs on a
multi-threaded `NioEventLoopGroup` (arthas-core `ArthasBootstrap.java:458`, `ProtocolDetectHandler.java:96`), and each
POST is its own connection. JDK: "If multiple threads access an ArrayList instance concurrently, and at least one of
the threads modifies the list structurally, it must be synchronized externally." (`ArrayList.java:61-63`).

**Effect in Arthas (why "latent").** In 4.3.6 nothing reads the stored events. Since 4.1.4 (commit `c8c585d0d`,
2025-12-29, issue #3118) the GET handler answers every request carrying `Last-Event-ID` with 404 before the session
lookup (`McpStreamableHttpRequestHandler.java:203-211`), so the replay branch (262-283) is dead code; open PR #3253
removes it. The callers catch `storeEvent`'s exceptions, log a warning and send the message without an event id
(`McpStreamableServerSession.java:368-373, 410-415`). In 4.1.0-4.1.3 the replay ran, but F4 broke it anyway. So the
lost event is a defect of the class with no user-visible effect in any release so far; the WARN log and the missing
SSE id are the live effects.

**Checker artefacts.** None: the failure is a plain interleaving on real memory (classic), inside `ArrayList`, which
every checker handles; objects are created inside the scenario; the public test uses no reflection.

**Severity.** high: an event that `storeEvent` reported stored (with its id) is lost, and `storeEvent` can throw.
Not critical: the message itself is still delivered; what is lost is the copy kept for replay. Latent in Arthas
(above), like the catalogue's F34 and F85, which kept their class-level severity.

**Upstream.** Not found (issue search `InMemoryEventStore`, `EventStore mcp`: nothing). The file is unchanged since
`1712ecec` (2025-12-08, module move) and `storeEvent` is the same in 4.1.0.

**Story and explanation.** `explanations/F1.md` and `stories/F1.json` now end with the public observation
(`getEventsForSession("s", "2")` finds nothing) instead of the reflective read, and the explanation gained a short
section on the disabled replay; every line number was re-read.

## F2. `ArthasCommandSessionManager.getCommandSession`: two concurrent first requests create two Arthas sessions, one leaks

**Source.** `getCommandSession` (`ArthasCommandSessionManager.java:100-139`) does `sessionBindings.get` (101), and on
`null` `createCommandSession` (104 → `commandExecutor.createSession(true)`, 82) and `sessionBindings.put` (105): no
`putIfAbsent`/`computeIfAbsent`. The expired-binding branch (107-120) has the same get-then-put. `closeCommandSession`
(157-163) closes only the session of the binding still in the map. Confirmed as the agent wrote. The classic trace:
T2 gets `null`, creates `a1` and starts its `put` (table initialisation); T1 gets `null`, creates `a2`, puts it and
returns `a2`; T2's `put` replaces `a2` with `a1` and returns `a1`; `close()` closes `a1`; `a2` stays open.

**Contract.** "Manager for MCP-to-Command session bindings. Handles the lifecycle of command sessions associated with
MCP sessions." (`ArthasCommandSessionManager.java:15-16`). One binding per MCP session id in a `ConcurrentHashMap`
(line 27); the manager is per MCP session (`McpStreamableServerSession.java:85`) and is asked on every request (182)
and notification (223) through `createCommandContext` (459). The HTTP handler runs on a multi-threaded worker group
(arthas-core `ProtocolDetectHandler.java:96`, `ArthasBootstrap.java:458`), and POST responses close the connection,
so two POSTs of one session can be served by two threads at once.

**Evidence.** classic re-run FAIL (`verify-logs/FindingCommandSessionDuplicateTest.classic.log`):
`request(): a2 ‖ request(): a1; close(); openSessions(): 1`. The agent's sc and jmm runs fail the same way. The test's
only fake is the `CommandExecutor` interface (counts open sessions); the observed ids come from the public
`getCommandSession(...).getArthasSessionId()`.

**Effect.** In arthas-core every `createSession` builds a `SharingResultDistributorImpl` (`CommandExecutorImpl.java:291`)
whose constructor starts a thread (`SharingResultDistributorImpl.java:41-43`). The overwritten session is never closed
by the MCP side; Arthas's reaper removes it after the session timeout (`SessionManagerImpl.java:142-169`), but not while
it has a foreground job (line 149). The two requests also run in different Arthas sessions.

**Severity.** high: a resource leak (an Arthas session and its thread outlive `closeCommandSession`).

**Upstream.** Not found: issue/PR search for `ArthasCommandSessionManager` returns only the PRs that introduced and
reworked it (#3096, #3106, #3140, #3182). Last commit touching the file `518238a3` (2026-06-09), before the tag.

**Story and explanation.** Correct; the explanation now also cites `ProtocolDetectHandler.java:96` and the
foreground-job condition of the reaper.

## F3. `ConcurrentWeakKeyHashMap`: `get(3)` returns the re-put value and the next `get(3)` returns null

**Source.** Keys 2 and 3 share bin 1. `remove(3)` stores the remaining chain with a plain slot store
(`ConcurrentWeakKeyHashMap.java:601`) and writes the volatile `count` (602). `put(3, 2)` allocates the entry (its
constructor writes the volatile `valueRef`, line 198), stores it in the slot with a plain store (488) and writes
`count` (489). `get` reads `count` (367), the volatile `table` and the plain slot (338-339), then `valueRef` (371).
The jmm graph (`out/logs/FindingWeakKeyMapReadBackTest.jmm.log`) shows T1's first slot read taking the new entry
(`HashEntry#18`) and its second slot read taking the older chain (`HashEntry#11`, written by `remove`, line 601):
two plain loads of one location by one thread going backwards.

**Model check.** Re-ran `bin/hunt-herd` on both files: `herd/WeakKeyMapGetReadBack.java.litmus` JAM21 **Sometimes**,
`herd/WeakKeyMapGetReadBack.litmus` AArch64 **Never**. The AArch64 file matches `herd/README.md` (plain `STR`/`LDR`,
volatile `STLR`/`LDAR`, `DMB ISHST` for the allocation). Read-read coherence holds on every architecture, and the
second slot load follows the acquire loads of `valueRef`, `count` and `table` (lines 371, 367, 338; the litmus test
keeps the first two), above which no compiler may hoist it. Addendum B1.2: `SPEC-ONLY`.
classic PASS (3000 invocations) and sc PASS (exhausted, 20 executions) agree.

## F4. `InMemoryEventStore.getEventsForSession` removes the event it finds from the list it is iterating (new)

Added at the coordinator's request from the agent's Notes.

**Source.** `getEventsForSession` (`InMemoryEventStore.java:86-114`) walks the session's own list (`events`, line 87)
with a for-each (99). When an event's id equals `fromEventId` it adds the event to the result (103) and calls
`events.remove(event)` (105) inside the loop. JDK 17: `ArrayList.remove(Object)` → `fastRemove` increments `modCount`
and lowers `size` (`ArrayList.java:613-631, 637-643`); the iterator keeps `expectedModCount` (956); `hasNext()` is
`cursor != size` (961-963); `next()` first calls `checkForComodification()`, which throws
`ConcurrentModificationException` (966-967, 1011-1013). With the match at index `i` of `n` events, `cursor` is
`i + 1` and `size` `n - 1`, so `next()` throws for every `i` except `n - 2`; for `i = n - 2` the loop ends and the
last event is never added. The event is removed before the exception. The agent's note is correct.

**Contract.** `EventStore.java:9-10`: "EventStore interface for storing and replaying JSON-RPC events. Supports event
persistence and stream resumability for MCP Streamable HTTP protocol." The only caller,
`McpStreamableServerSession.replay`, documents (line 147) "重播会话事件，从指定的最后事件ID之后开始" ("replays the
session's events, starting after the given last event ID"). Throwing for a stored id, and returning a replay
without the last event, break both. Two more deviations are recorded but not counted: the result includes the
`fromEventId` event itself (the Javadoc says "after"), and `fromEventId == null` returns an empty stream (lines 92-94)
where the Javadoc's `@param` (line 149) says null replays from the beginning; the only caller never passes null.

**Evidence (no concurrency).** `tests/FindingEventStoreReplayTest.kt`, plain JUnit `sequential` FAIL
(`verify-logs/FindingEventStoreReplayTest.sequential.log`), on a fresh store with events 1, 2, 3 each time:
from 1 → `ConcurrentModificationException`; from 2 → `[2]` (3 missing); from 3 → `ConcurrentModificationException`;
from 1 twice on one store → exception, then empty (event 1 deleted); null → empty; control from 9 (absent) → empty.
`classic` (the same check under `Lincheck.runConcurrentTest`) FAIL with the same observations
(`verify-logs/FindingEventStoreReplayTest.classic.log`).

**Where it runs.** Releases 4.1.0-4.1.3 (sources jars read): a GET with `Last-Event-ID` reached `session.replay`, and
the handler caught the exception, logged "Failed to replay messages" and closed the connection; the method is
identical there. 4.1.4-4.3.6: unreachable, the 404 guard of `c8c585d0d` comes first
(`McpStreamableHttpRequestHandler.java:203-211`). No other caller in arthas-mcp-server or in `core/.../core/mcp/`.

**Severity.** high by the effect the test shows: the replay operation throws for almost every stored id, deletes the
requested event first, and otherwise drops the last event. No live caller in 4.1.4-4.3.6.

**Upstream.** Not reported. Related: issue #3118 (open; Arthas could not handle `Last-Event-ID` requests, worked
around by the 404 in `c8c585d0d`, marked "TODO support last-event-id #3118" at line 203), PR #3253 (open; removes the
dead replay branch of the handler and leaves `InMemoryEventStore` as it is).

**Story and explanation.** Written by the verifier: `explanations/F4.md`, `stories/F4.json` (check: 0 problems).

## Runs made by the verifier

6 of the 10 allowed `hunt-*` calls, JDK 17, logs in `out/verify-logs/`; `hunt-herd` twice (free).

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/arthas` | compiled 9 files |
| 2 | `hunt-run … FindingEventStoreReplayTest sequential 120` | FAIL (372 ms) |
| 3 | `hunt-run … FindingEventStoreReplayTest classic 120` | FAIL (13.7 s) |
| 4 | `hunt-run-class … FindingEventStoreLostEventPublicTest 120` | jmm FAIL, sc FAIL, classic FAIL: `replayable(): 1,3` |
| 5 | `hunt-run … FindingEventStoreLostEventTest classic 120` | FAIL: `events(): 2: [1, 3]` |
| 6 | `hunt-run … FindingCommandSessionDuplicateTest classic 120` | FAIL: `request(): a2 ‖ request(): a1`, `openSessions(): 1` |
| — | `hunt-herd herd/WeakKeyMapGetReadBack.java.litmus` / `.litmus` | JAM21 Sometimes / AArch64 Never |
