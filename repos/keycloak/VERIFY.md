# Verification — keycloak/keycloak 26.8.2 (keycloak-adapter-spi, keycloak-model-infinispan)

Verifier's re-check of the testing agent's four candidates and its tool gap.
JDK 17, as the agent ran them. The newest release is still 26.8.2 (`maven-metadata.xml` of `keycloak-model-infinispan`
and `keycloak-adapter-spi`), and `main` is still at the pinned commit `8e7f0ca5` (`gh api repos/keycloak/keycloak/commits?sha=main`,
2026-12-11). `InMemorySessionIdMapper`, `AbstractLastSessionRefreshStore` and `RealmCacheManager` on `main` are
byte-identical to `sources/` (`curl` from `raw.githubusercontent.com/keycloak/keycloak/main`, `diff`).
The SAML adapter files cited below (not in `sources/`) were read at tag `26.8.2` with `curl`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `InMemorySessionIdMapper`: a login during the logout of another session of the same user drops the new session from the user's set (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | source lines 82-91, 98-108; classic re-run FAIL and trace; agent's sc/jmm FAIL logs; adapter callers at 26.8.2; upstream (PR #55521 open, not merged) |
| F2 `InMemorySessionIdMapper.getUserSessions` iterates the synchronized set without its lock: `ConcurrentModificationException` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | lines 56-62, 84, 90; JDK `synchronizedSet` contract; classic re-run FAIL, stack trace `HashMap.java:1597` via line 60; upstream (PR #55521) |
| F3 `AbstractLastSessionRefreshStore`: a refresh recorded during a flush lands in the batch being written and is never written (BUG-SC) | **REAL-BUG** (BUG-SC, high) | lines 36, 47-81, Javadoc line 91; classic re-run FAIL and trace (bins 0 and 15 of the old map); caller `UserSessionAdapter.java:226-229`; upstream (#56051, #52122 open) |
| F4 `RealmCacheManager.computeSerialized` lets two computations of one realm run at once (BUG-SC, low impact) | **BY-DESIGN** | lines 131-155; classic re-run FAIL (behaviour is real); the race was pointed out in the review of PR #21522 and accepted by the author; twin `SerializeExecutionsByKey` calls it "best-effort" |
| G1 clock constant inside operations, real in the test constructor (TOOL-GAP) | **genuine, new** (related to the documented time limitation, upstream JetBrains/lincheck#390) | reduced to a one-thread, Keycloak-free `tests/ToolGapNanoTimeInConstructorTest.kt`: classic FAIL, sc FAIL |

## F1. A login during the logout of another session of the same user drops the new session from the user's session set

- **Source** (`sources/org/keycloak/adapters/spi/InMemorySessionIdMapper.java`). `removeSession` (95-110): removes the SSO
  entries and `session → principal` (98-102), fetches the principal's set (104), removes the session (105), and if the
  set is then empty removes it with `principalToSession.remove(principal, sessions)` (106-107). `map` (70-92) fetches the
  set (82), creates one only if it is `null` (83-89), adds the session (90) and stores `session → principal` (91).
  Every map call is atomic, the "empty, so remove" sequence over lines 106-107 is not: `map(s2)` can fetch the set
  before line 107 and add `s2` after line 106. The conditional `remove(key, value)` still matches (same set object),
  so the set holding `s2` leaves the map while `sessionToPrincipal` keeps `s2 → alice`. Confirmed as the agent wrote it.
- **Trace** (my classic re-run, `out/verify-logs/FindingSessionIdMapperLostPrincipalTest.classic.log`): thread 1 runs
  `removeSession("s1")` up to `sessions.isEmpty(): true`, switch, thread 2 runs all of `map(2)`, thread 1 runs
  `principalToSession.remove("alice", SynchronizedSet#1): true`. Afterwards `getUserSessions(): null`,
  `removeSession(2)`: `NullPointerException ... because "<local61>" is null at InMemorySessionIdMapper.removeSession(InMemorySessionIdMapper.java:105)`.
  In either order of the two parallel calls alice ends with exactly `s2`, so `[s2]` and a normal `removeSession` are
  the only sequential answers.
- **Contract.** `SessionIdMapper.getUserSessions`: "Returns set of HTTP session IDs for the given principal."
  (`SessionIdMapper.java:40-44`); `map`: "Establishes mapping between user session ID, principal and HTTP session ID."
  (53-59). Thread safety is evident: four `ConcurrentHashMap`s and a `Collections.synchronizedSet`, one shared instance
  per deployment (`KeycloakConfigurationServletListener.java:68`, `KeycloakHttpServerAuthenticationMechanismFactory.java:38`
  at 26.8.2), called from login (`ElytronSamlSessionStore.java:168`), logout (88) and the HTTP-session listener
  (`IdMapperUpdaterSessionListener.java:115`). `logoutByPrincipal` (`ElytronSamlSessionStore.java:97-109`) logs out
  exactly the sessions `getUserSessions` returns; it handles a SAML `LogoutRequest` without a session index
  (`WebBrowserSsoAuthenticationHandler.java:69-70`). So `s2` survives the identity provider's logout of alice.
- **Checker artefacts.** None: fails under `classic` (interleaving only), all objects are created in the test
  constructor per invocation; the static `LOG` only formats a disabled debug message.
- **Severity: critical.** The registry permanently loses the principal → session entry (its maps are left
  inconsistent): the session is invisible to a logout by principal, and its own removal throws.
- **Upstream.** No report of the race (searches for `InMemorySessionIdMapper`, `SessionIdMapper concurrent`,
  `getUserSessions ConcurrentModificationException`). Open PR #55521 ("Invalidate all matching SAML adapter sessions
  on logout", created 2026-11-25, not merged) for issue #55263 (open, about shared `SessionIndex` values and
  `FROM_ATTRIBUTE` principal names, not about concurrency) rewrites the class with `HashMap`s and `synchronized`
  methods, which would remove F1 and F2 as a side effect.

## F2. `getUserSessions` iterates the user's synchronized set without its lock and throws `ConcurrentModificationException`

- **Source.** `getUserSessions` (56-62) copies the set with `copy.addAll(lookup)` (60). `HashSet` inherits
  `AbstractCollection.addAll`, which iterates `lookup`; `Collections.synchronizedSet` (created at 84) returns the inner
  iterator without locking. `map` adds with the synchronized `add` (90), which does not exclude an unlocked iterator.
- **Trace** (my classic re-run, `out/verify-logs/FindingSessionIdMapperIterationTest.classic.log`): thread 1's
  `HashIterator.<init>` reads `modCount ➜ 1` and scans the table; switch; thread 2 runs all of `map(2)`; thread 1's
  first `next()` throws `ConcurrentModificationException at java.util.HashMap$HashIterator.nextNode(HashMap.java:1597)`
  via `AbstractCollection.addAll(AbstractCollection.java:335)` and `InMemorySessionIdMapper.getUserSessions(InMemorySessionIdMapper.java:60)`.
  Sequentially the answer is `[s1]` or `[s1,s2]`.
- **Contract.** JDK `Collections.synchronizedSet`: "It is imperative that the user manually synchronize on the returned
  set when iterating over it ... Failure to follow this advice may result in non-deterministic behavior." Against it
  `SessionIdMapper.getUserSessions` (`SessionIdMapper.java:40-44`, quoted under F1); the caller `logoutByPrincipal`
  (`ElytronSamlSessionStore.java:98`) fails with the exception and logs out nothing.
- **Checker artefacts.** None: the exception is the JDK's own fail-fast check, reached by a plain interleaving under
  `classic`.
- **Severity: high.** A core lookup throws, and the logout by principal fails with it.
- **Upstream.** Not reported; PR #55521 (open) makes `getUserSessions` `synchronized`.

## F3. A refresh recorded during a flush lands in the batch being written and is never written

- **Source** (`AbstractLastSessionRefreshStore.java`). The batch is a `ConcurrentHashMap` in a `volatile` field (36).
  `putLastSessionRefresh` (47-52) reads the field and puts into the map it got (48), without the store's lock, then
  calls `checkSendingMessage` (55-64). The flush swaps in a new map under `synchronized` (`prepareSendingMessage`,
  68-81) and calls `sendMessage` on the old map outside the lock (59-61, "Sending message doesn't need to be
  synchronized"). A put that read the old map before the swap and lands after the writer has passed its bin, or after
  the writer finished, is in a map nobody reads again; its own flush check (56) sees the new, empty map.
- **Trace** (my classic re-run, `out/verify-logs/FindingRefreshStoreLostUpdateTest.classic.log`; same as the agent's):
  thread 2 reads `lastSessionRefreshes ➜ ConcurrentHashMap#1` and stops inside `putVal` after `spread(3616)`; thread 1
  puts `s2`, flushes (`prepareSendingMessage(): ConcurrentHashMap#1`) and its `sendMessage` iterator passes bins 0-8;
  thread 2 puts `s3` into bin 0 (3616 & 15) and its check sees the new map empty; the iterator reaches `s2` (bin 15)
  and writes `[s2]`; the post-part timer run finds nothing; `written(): [s2]`. Sequentially `[s2, s3]`.
  The test flushes at one pending refresh (`maxCount = 1`) and switches the time trigger off (1,000,000 s), so neither
  run depends on the clock (G1); the production triggers (100 refreshes, or 60 s checked every 5 s,
  `AbstractLastSessionRefreshStoreFactory.java:31-38`) go through the same swap.
- **Contract.** `sendMessage` Javadoc: "Bulk update the underlying store with all the user sessions, which were
  refreshed by Keycloak since the last call of this method" (`AbstractLastSessionRefreshStore.java:91`);
  `PersisterLastSessionRefreshStore`: "The store is supposed to do periodic bulk update of lastSessionRefresh times of
  all userSessions, which were refreshed during some period of time." (`PersisterLastSessionRefreshStore.java:35-36`);
  `SessionTimeoutHelper.PERIODIC_TASK_INTERVAL_SECONDS` bounds staleness at 60 s (`SessionTimeoutHelper.java:27-32`).
  The lost refresh stays stale until the session is refreshed again.
- **Where it runs.** `UserSessionAdapter.setLastSessionRefresh` for offline sessions when persistent user sessions are
  disabled (`UserSessionAdapter.java:226-229`); the store is created in `InfinispanUserSessionProviderFactory.java:256-261`
  under `!MultiSiteUtils.isPersistentSessionsEnabled()` (167-169). Disabling persistent sessions is deprecated in 26.8 but
  ships and is supported in 26.8.2 and on `main`. An offline session that is not in the cache is loaded from the
  database and dropped if the stored times say it expired (`InfinispanUserSessionProvider.java:253-270`).
- **Checker artefacts.** None: `classic` interleaving. The `SessionData` record warnings (`Failed to get object field
  offset for field realmId`) concern fields the test never reads; the recording `sendMessage` reads only the keys.
- **Severity: high.** An update (the refresh time of `s3`) is lost: never written to the database.
- **Upstream.** Not reported (searches for `PersisterLastSessionRefreshStore`, `lastSessionRefresh lost`). Issue #56051
  (open, 2026-12-10) plans to write volatile offline sessions through the changelog and remove the direct persister
  writes, which would retire this store; #52122 (open) tracks the removal of volatile sessions. Neither is merged, and
  the code is unchanged on `main`.

## F4. `computeSerialized` can run two computations for the same realm at once — BY-DESIGN

- **Source** (`RealmCacheManager.java:138-155`). The behaviour is real and the agent's explanation is right:
  thread 2's `computeIfAbsent` (141) installs lock L1 and is preempted; thread 1 locks L1, computes, unlocks (152) and
  removes L1 (153); its next call creates L2 and computes; thread 2 locks the orphaned L1, `putIfAbsent` (145) returns
  L2, it logs "Concurrent execution detected for realm" at debug level (146-148) and computes anyway. My classic re-run
  reproduces it (`out/verify-logs/FindingRealmComputeSerializedTest.classic.log`: `compute(): 2`). The agent's `sc`/`jmm`
  runs timed out at 120 s (L26); not re-run.
- **Why BY-DESIGN.** The Javadoc's "ensure that this happens only once" (131-137) states the aim of stampede protection,
  and the code itself detects the overlap and proceeds (comment at 144, log at 147). The race was raised in the review of
  the PR that introduced the method, and accepted:
  pruivo, "It does not ensure that only a single thread is computing in the same id ... T2 and T3 will synchronize in
  different `lock` instances." (https://github.com/keycloak/keycloak/pull/21522#discussion_r1257955082); the author
  ahus1, "this is true, still the behavior is sufficient to solve the cache stampede IMHO" (#discussion_r1257960061);
  pruivo, "if T2 and T3 find it in the cache, even if they run in parallel, just leave it as is."
  (#discussion_r1258001215). The later `putIfAbsent` re-insert and debug log narrow the window but keep the accepted
  overlap. The identical `SerializeExecutionsByKey` documents the same code as "an in-JVM lock to prevent a best-effort
  concurrent executions for the same ID" (`SerializeExecutionsByKey.java:26`). The effect is a second database load of the realm or client, not a wrong result.
- `explanations/F4.md` and `stories/F4.json` (written by the agent) are not for publication.

## G1. Lincheck's clock is constant inside operations but real in the test constructor

- **What happens.** Inside the analysed code Lincheck answers `System.nanoTime()` and `System.currentTimeMillis()` with
  1337 (`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/nativecalls/DeterministicTimeMethodDescriptor.kt:15-22`).
  The test instance is built before the analysed part and reads the real clock. A timestamp taken in the constructor is
  then later than every timestamp taken in an operation: the clock runs backwards inside one execution.
- **Reduction.** `tests/ToolGapNanoTimeInConstructorTest.kt`: no Keycloak code, one thread, one operation,
  `start = System.nanoTime()` in the constructor, `elapsedIsNegative() = System.nanoTime() - start < 0`.
  `classic` FAIL (`out/verify-logs/ToolGapNanoTimeInConstructorTest.classic.log`: `System.nanoTime(): 1337`,
  result `true`) and `sc` FAIL (`...sc.log`: `System.nanoTime(): 1337`, `start ➜ 11246642471759`). The sequential
  specification answers `false`, as every JVM does. No interleaving is involved. The agent's two-thread
  `ToolGapClockInConstructorTest` (`currentTimeMillis`) fails the same way under all three checkers (its logs).
- **Genuine or expected?** Genuine, though in a documented family. Lincheck documents that it "simulates calls of
  `java.lang.System.nanoTime()` and `java.lang.System.currentTimeMillis()` by always returning a predefined constant",
  which "might not correctly simulate timeouts, elapsed-time comparisons, rate-limiting, or other logic that depends on
  elapsed time" (`lincheck-src/docs/topics/lincheck-model-checking.md:228-234`; upstream JetBrains/lincheck#390, open,
  "Improve support of time-related APIs"). A constant clock makes elapsed time zero, which a real clock can show over a
  short interval; it can miss bugs or hang a timed loop, but it does not make correct code fail. Here the constant is
  not applied "always": the test constructor reads the real clock, so Lincheck produces a negative elapsed time that no
  JVM produces for `nanoTime`, and reports a failure of correct code. Any class that records a start, creation or
  last-run time in its constructor is affected (Keycloak's `AbstractLastSessionRefreshStore.lastRun`: the agent's first
  refresh-store test never flushed, `out/logs/v1/`). Not in `data/lincheck-issues.json`. Possible fixes: apply the
  substitution in the test-instance constructor too, or start the deterministic clock at a real reading taken before
  the instance is built.
- **Overlap with spotube's G1** (`repos/spotube/tests/ToolGapWallClockReplayTest.kt`): related, not the same defect.
  Spotube's clock is `java.time.Instant.now()` (native `VM.getNanoTimeAdjustment`), which Lincheck does not intercept at
  all: the value changes between an execution and its replay, so `sc`/`jmm` report "Expected to replay event ..." and
  hang, while `classic` is unaffected. Keycloak's clock is the intercepted `System` API: no replay error, but the
  substituted value disagrees with the constructor's real reading, under all three checkers including `classic`. Both
  come from the narrow time model of `DeterministicTimeMethodDescriptor.kt` (which methods it covers, and where), and
  both fall under JetBrains/lincheck#390, but they have different triggers, effects and fixes, and neither reproducer
  shows the other.
- The second limitation the agent met, `sc`/`jmm` TIMEOUT on lock-heavy code (`FindingRealmComputeSerializedTest`,
  `ScriptCacheTest`), is the known L26; not re-run.

## Runs (7 `hunt-*` calls of 10, no jcstress)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/keycloak repos/keycloak/tests/ToolGapNanoTimeInConstructorTest.kt` (one file, `out/classes` kept) | compiled |
| 2 | `hunt-run FindingSessionIdMapperLostPrincipalTest classic 120` | FAIL, 9.7 s |
| 3 | `hunt-run FindingSessionIdMapperIterationTest classic 120` | FAIL, 8.4 s |
| 4 | `hunt-run FindingRefreshStoreLostUpdateTest classic 120` | FAIL, 5.4 s |
| 5 | `hunt-run FindingRealmComputeSerializedTest classic 120` | FAIL, 7.8 s |
| 6 | `hunt-run ToolGapNanoTimeInConstructorTest classic 120` | FAIL, 3.5 s |
| 7 | `hunt-run ToolGapNanoTimeInConstructorTest sc 120` | FAIL, 4.0 s |

All with `HUNT_LOG_DIR=repos/keycloak/out/verify-logs`. The agent's `sc`/`jmm` logs in `out/logs/` were read, not
re-run: F1-F3 FAIL under both, F4 TIMEOUT under both.

## Edits to the agent's write-ups

- `explanations/F1.md`, `F2.md`: the adapter line numbers are marked as those of tag `26.8.2` (the files are not in
  `sources/`; every number was checked there).
- `explanations/F3.md`: added the `sendMessage` Javadoc (line 91) as the main contract, corrected the
  `SessionTimeoutHelper` lines to 27-32, and replaced the unsupported "the database value is what Keycloak reads back"
  with the load-and-expire path (`InfinispanUserSessionProvider.java:253-270`).
- `stories/F1.json`, `F2.json`, `F3.json`: checked against the sources and the traces, no change;
  `--check-story`: 0 problems each.
