# Verification — YunaiV/ruoyi-vue-pro @ 8a508568ae57887b5cd45ccc9485561343200459

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `WebSocketSessionManagerImpl` loses a user's new connection from the user index (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 43-87 read; contract and callers read upstream (decorator, sender, auto-configuration); copied sources diffed against upstream; `classic`/`sc`/`jmm` re-run (all FAIL, same result); a single-thread hook test and a two-thread test without Lincheck (FAIL: 313,107 of 1,000,000 runs lose `s1`); upstream branches and issue trackers searched |
| F2. `SseEmitterSessionManager`: a connection refused during shutdown still closes the old one with `REPLACED` (BY-DESIGN) | **BY-DESIGN** | Source lines 66-97 and 215-222 read; the outcome is reachable; no documentation promises the close reason under this race, the index stays clean, and the client sees no harmful effect; not re-run (agent's logs agree with the source) |

Tool gaps (step 4a): L1 is the catalogued slowness (L26); L2 does not reproduce when reduced and is not a defect;
L3 is a harmless warning. Details at the end.

## Copied sources against upstream

The 14 files of `java-src/` were fetched from `raw.githubusercontent.com/YunaiV/ruoyi-vue-pro/8a50856…` and diffed:

- **Identical (6)**: `WebSocketSessionManagerImpl`, `WebSocketSessionManager`, `WebSocketFrameworkUtils`,
  `TenantContextHolder`, `ArrayValuable`, `SseEventEncoder`.
- **Hand-delomboked (7)**: each file has the same number of lines as upstream, and exactly one changed line, two for
  `SseConnection`. Each changed line was blank (or the class line) and now carries the members Lombok would generate:
  `LoginUser:74` (getters and setters of its 8 fields), `UserTypeEnum:30`, `DocumentEnum:20`, `SseCloseReasonEnum:28`
  (constructor and getters), `SseMessage:49` (getters and setters), `SseEmitterSessionManager:28` and
  `SseConnection:24` (the `log` field), `SseConnection:231` (getters of the 9 fields not marked `AccessLevel.NONE`).
  All other upstream line numbers stay valid. `LoginUser` lacks `@Data`'s `equals`/`hashCode`/`toString`. F1 does not
  need them: the manager uses `user.getUserType()` and `user.getId()` as map keys, never the `LoginUser` itself, and
  the test compares sessions by identity. The generated `getContext()`/`setContext(Map)` match Lombok's rule, because
  the hand-written `getContext(String, Class)`/`setContext(String, Object)` take a different number of parameters.
  No source file is newer than `lib/local-src.jar`.
- **Stub (1)**: `JsonUtils` keeps only `toJsonString`, which returns `String.valueOf(object)`. Only `SseEventEncoder`
  calls it, to encode the data of SSE events. The WebSocket manager (F1) does not use it at all. In F2 the close
  reason is chosen before the encoding (`SseEmitterSessionManager.java:89`, `SseEventEncoder.java:77-83`). The stub
  only changes the payload text from `{"reason":"REPLACED",…}` to `{reason=REPLACED, …}`, which `summarize` parses.

So nothing either finding depends on was changed.

## F1. A user's new WebSocket connection is lost from the user index when it opens while the user's last connection closes

**Source** (`java-src/…/websocket/core/session/WebSocketSessionManagerImpl.java`, identical to upstream).
`addSession` puts the session into `idSessions` (line 43). It gets the user's `CopyOnWriteArrayList` from the
per-user `ConcurrentHashMap` (line 56) and creates it if it is missing (lines 57-61), then appends the session (line 63).
`removeSession` removes the session from `idSessions` (line 69) and gets the same list (line 79). It removes the session
from the list (line 83), checks that the list is empty (line 84), and removes the list with `remove(userId, sessions)`
(line 85). No lock spans lines 84-85, and none spans lines 56-63. If `addSession` reads the list before the removal at
line 85 and appends to it after the check at line 84, line 85 unlinks a list that holds the new session. `remove(key,
value)` does not help: it compares the list by reference, and the list is the same object. The agent's explanation is
right. In its classic trace the thread switch falls inside `ConcurrentHashMap.replaceNode`, after the bin's monitor is
taken but before the node is unlinked. `CHM.get` takes no lock, so `addSession` still finds the list there. Any
switch point between lines 84 and 85 gives the same result.

**Contract.** The interface promises "添加 Session" (add the session, `WebSocketSessionManager.java:15`) and
"获得指定用户编号的 Session 列表" (get the session list of the given user id, lines 45-51). No method of the interface
documents its threading. The class is one Spring singleton (`YudaoWebSocketAutoConfiguration.java:76-79`).
`WebSocketSessionHandlerDecorator` calls it from the container threads of every connection: `addSession` in
`afterConnectionEstablished` (line 56) and `removeSession` in `afterConnectionClosed` (line 61), and the
connections of one user are handled on different threads. The implementation uses concurrent collections only, and
its comment at line 80 ("重复移除时，可能已经被移除，保证幂等": a repeated removal may find it already removed; keep it
idempotent) shows that concurrent and repeated calls were meant to work. The evident contract is that a session that
was added and not removed is in its user's list. The observed state breaks it: `getSessionList(2, 3)` is empty while
`s1` is open and `getSession("s1")` finds it. Effect: `AbstractWebSocketMessageSender.getSessionList`
(lines 124-140) delivers messages for a user (line 135) or a user type (lines 138-139) through this index, so they
never reach `s1`. Only messages addressed to the session id (line 129) do. Nothing repairs the index until `s1`
reconnects.

**Checker artefacts.** None. This is a plain interleaving on volatile/locked JDK collections (§B1 does not apply),
and all objects are built in the test's constructor. No static state is touched: `getSessionList(userType, userId)`
does not read `TenantContextHolder`. There are no records, reflection or lambdas created outside the run. The keys
are 2, 3L and the strings `"s0"`/`"s1"` (no hash code of 1). No `VerifyError` appears in any log.

**Evidence without Lincheck's memory model.**
- `classic` FAIL with the interleaving above (`verify-logs/FindingWebSocketSessionLostTest.classic.log`). `sc` and
  `jmm` FAIL with the same result `user=[] ids=[s1]`.
- `tests/VerifyWebSocketSessionLostTest.kt` (verifier, no Lincheck):
  (1) a single-thread hook. A `LoginUser` subclass runs `addSession(s1)` inside the second `getId()` call of
  `removeSession(s0)`, i.e. between lines 84 and 85. Result: `user=[] byId(s1)=true`.
  (2) two real threads run `addSession(s1)` and `removeSession(s0)` from a spin barrier, a million rounds.
  313,107 rounds ended with `s1` in no user list (162,669 in a first run of the same code). The method asserts the
  contract and FAILS (`verify-logs/VerifyWebSocketSessionLostTest.realJvm.log`).

**Upstream.** Not found. A GitHub search of issues and PRs of YunaiV/ruoyi-vue-pro for `WebSocketSessionManager`,
`removeSession`, `websocket session` and `websocket` found nothing related. The Gitee issues of
`zhijiantianya/ruoyi-vue-pro` for `WebSocketSessionManager`, `removeSession` and `websocket 会话` found nothing (`websocket`
finds two unrelated issues). The file is byte-identical on `master`, `master-jdk17` and `master-jdk25`. `develop`
holds the older version without the null check of line 80, which has the same race. The last change to the file is
da4b1b4c57 (2026-11-22).

**Severity: high.** An open connection silently drops out of its user's index. Every notification to that user or user
type misses it until it reconnects: lost notifications and a wrong `getSessionList` result. No data is corrupted
beyond the index, and nothing hangs.

The explanation and story were reviewed. Every line number was checked against the copied sources and the upstream
decorator and sender. Changes: the brief and the last paragraph now cite the real-thread result. The text now says
that only messages by session id still reach `s1`. A wrong statement was fixed: "`removeSession` finds no trace of
it" now reads "only removes it from `idSessions`". In the story, a `stale` mark was dropped from T1's append, which
is not a stale read. `--check-story`: 8 steps, 0 problems.

## F2. A connection refused during shutdown still closes the old connection of the same client with reason REPLACED

**Source** (`SseEmitterSessionManager.java`, logic identical to upstream). `register(B)` reads `shutdown == false`
(line 67). Under `indexLock` it finds A by client id, removes A from the index and puts B (lines 73-86). Outside the
lock it closes A with `REPLACED` (line 89). Then it reads `shutdown == true`, removes B and returns `false` (lines
92-95). `shutdown()` sets the flag (line 216) and copies `connections.values()` (line 217). If the copy runs after
line 80, it does not contain A. So the agent's outcome `register(B) = false, A = [close(REPLACED) complete]` is
reachable. Under `sc`/`jmm` the copy also contained B, which then got `close(SHUTDOWN)` before the rollback.

**Contract.** The register Javadoc only says "@return 是否注册成功；已停机时返回 false" (line 64). The index promise
"回滚注册，避免残留" (line 91) holds: the agent's runs and its leak test leave the index clean.
`SseCloseReasonEnum` documents each reason (lines 15-18) but promises nothing about this race. The visible effect:
A's stream gets `REPLACED` (`reconnect = false`) instead of `SHUTDOWN` (`reconnect = true`), and B gets HTTP 503
(`SseController.java:105-110`). A and B belong to the same client id. In the sequential order where `register(B)`
comes first, A gets `REPLACED` too, and B, when shut down, makes the client reconnect, as the 503 does here. So the
client ends in the same state as in a sequential order. **BY-DESIGN**, as the agent says. It is a non-linearizable
close reason with no promise against it and no lasting effect.

## Tool gaps (step 4a)

| Agent entry | Verdict | Re-check |
|---|---|---|
| L1. The `SseSessionManagerLeakTest` scenario is too slow: `sc`/`jmm` report "The execution has hung", and `classic` does not finish 1000 invocations in 120 s | Catalogued **L26** (performance), not new | In the `sc` log (`out/logs/SseSessionManagerLeakTest.sc.log`) thread 2 is still progressing, inside Lincheck's `Injections.beforeReadField` under `ResponseBodyEmitter.complete`. So the "hang" is the 30 s invocation timeout reached by a slow execution. `classicShort` needed 64.5 s for 200 invocations (about 320 ms each). Not reduced: it is presented as a limitation, not as a new defect. |
| L2. A contended timed `ReentrantLock.tryLock(1000 ms)` makes `classic` run past the timeout ("suspected real-time waiting of the timed park") | **Not a defect** (not reproduced) | Reduced in `tests/ToolGapTimedTryLockClassicTest.kt`: one thread takes and releases a lock, the other waits for it. With 200 invocations each, `classic` took 1898 ms for the untimed `lock()` (the first check includes warm-up), 134 ms for `tryLock(0 ms)` and 103 ms for `tryLock(1000 ms)` (`verify-logs/ToolGapTimedTryLockClassicTest.classic.log`). So nothing waits in real time. The timeout of `SseConnectionTest.classic` (5000 invocations) matches the per-invocation cost of the Spring `SseEmitter` code seen in L1, which shows up without lock contention too. |
| L3. `[WARN] Failed to get object field offset for field arg$1/arg$2` for the hidden lambda class at `SseEmitterSessionManager.java:70` | **No effect** | The same warning appears in many repositories of the hunt. The fields are the final captured values of the lambda, written before it is published, and no result depends on them. Not a demonstrated defect. |

## Runs made (6 `hunt-*` calls of 10, no jcstress, no herd)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/ruoyi-vue-pro` (with the two verifier tests) | compiled 5 files |
| 2 | `HUNT_LOG_DIR=…/out/verify-logs hunt-run-class … FindingWebSocketSessionLostTest 120` | jmm FAIL (19.9 s), sc FAIL (10.7 s), classic FAIL (8.3 s), all `user=[] ids=[s1]` |
| 3 | `hunt-run … VerifyWebSocketSessionLostTest realJvm 120` (first version, asserting the bug) | PASS: hook lost `s1`; real threads lost `s1` in 162,669 of 1,000,000 rounds |
| 4 | `hunt-run … ToolGapTimedTryLockClassicTest classic 120` | PASS; timings above |
| 5 | `hunt-compile` (`realJvm` changed to assert the contract) | compiled 5 files |
| 6 | `hunt-run … VerifyWebSocketSessionLostTest realJvm 120` | FAIL: hook lost `s1`; real threads lost `s1` in 313,107 of 1,000,000 rounds (log kept) |

Upstream files for the diff and the context (decorator, sender, auto-configuration, controller) were fetched with
`curl` from `raw.githubusercontent.com` into a temporary directory outside the repository, then deleted.
