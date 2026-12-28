# keycloak/keycloak — org.keycloak:keycloak-adapter-spi:26.8.2, keycloak-model-infinispan:26.8.2, keycloak-authz-policy-common:26.8.2

## Scope
JDK 17 (the class files are version 61). Published artifacts of the newest release, 26.8.2 (tag `26.8.2`, commit
`e514445f9dcdabc5bdcf67cab56c1e49655de067`), fetched without their dependency closure (`HUNT_INTRANSITIVE=1`) plus the
few jars class loading needs: keycloak-common, keycloak-core, keycloak-server-spi, keycloak-server-spi-private 26.8.2,
jboss-logging 3.6.3.Final, infinispan-core/-commons/-api 16.0.15 (the version of keycloak-parent 26.8.2; only for
class loading, no cache is created). Every tested class is byte-identical in the 26.8.2 sources jar (`sources/`) and at
the pinned commit `8e7f0ca5fe7ff65e724d0ac5ce2cd1a0d2ecefdc` of `main` (checked with `diff`); line numbers are those
of both. 15 of the 18 `hunt-*` calls used, no jcstress.

Survey: a sparse clone of the pinned commit (8,857 JVM source files; 5,421 after dropping tests, the testsuite, test
frameworks, `misc/` and `docs/`), the grep of `GUIDE-RUN3.md` §2 over it, then a reading of the top 70 files and of
every hit of `lazySet|setRelease|VarHandle|FieldUpdater|Unsafe` (two files: `ScriptCache` and
`SessionAffinityService`). Keycloak is a server: most of its concurrency is a `ConcurrentHashMap`, a `volatile` field
initialised with double-checked locking, or state inside Infinispan caches. The classes with their own coordination
are in the inventory. The hints of the brief were checked: `ConcurrentMultivaluedHashMap` only delegates to
`ConcurrentHashMap`/`CopyOnWriteArrayList`, `Time` is a static volatile offset, `PublicKeyStorageUtils` builds cache
keys, `org.keycloak.services.scheduled` holds timer tasks that run database jobs, and `LockObjectsForModification` does
not exist at this commit.

Four structures were tested at the class level, without a server, a database or an Infinispan cache:

- `org.keycloak.adapters.spi.InMemorySessionIdMapper` (keycloak-adapter-spi): the map from SAML session index and
  principal to HTTP session ids that the SAML adapters use for back-channel logout; four `ConcurrentHashMap`s and a
  `Collections.synchronizedSet` per principal. The adapters create one instance per deployment
  (`KeycloakConfigurationServletListener`, `KeycloakHttpServerAuthenticationMechanismFactory`) and call it from login,
  logout and HTTP-session-listener threads.
- `org.keycloak.models.sessions.infinispan.changes.sessions.AbstractLastSessionRefreshStore` (keycloak-model-infinispan),
  the base of `PersisterLastSessionRefreshStore`: request threads record offline-session refreshes in a
  `ConcurrentHashMap` behind a `volatile` field, and a flush (a timer task every 5 s, or the 100th pending refresh)
  swaps the map under `synchronized` and writes the old one to the database outside the lock. Used when persistent
  user sessions are disabled (deprecated in 26.8, still supported). Tested through a subclass whose `sendMessage`
  records the session ids of each batch instead of writing them to the database.
- `org.keycloak.models.cache.infinispan.RealmCacheManager.computeSerialized` (keycloak-model-infinispan): per-realm
  `ReentrantLock`s in a `ConcurrentHashMap`, created on demand and removed by the holder, against a cache stampede.
  Built with `null` caches, which `computeSerialized` does not use.
- `org.keycloak.authorization.policy.provider.js.ScriptCache` (keycloak-authz-policy-common): the cache of compiled
  JavaScript policies; a synchronized access-ordered `LinkedHashMap` plus a writer spin lock taken with
  `compareAndSet` and released with `lazySet` (the only relaxed access mode in Keycloak's production code).

Left out (details in the inventory): everything that needs an Infinispan cache, its listeners or its locks
(`CacheManager` revisions, the public key and CRL loaders, the cluster provider and its task callbacks, the single-use
object reload state machine), classes that need a running `KeycloakSession`/`KeycloakSessionFactory`, HTTP, files or
the wall clock, and the double-checked lazy initialisers, which are correct by reading.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `o.k.adapters.spi.InMemorySessionIdMapper` | registry | four `ConcurrentHashMap`s + `Collections.synchronizedSet` per principal, check-then-act removal | `tests/SessionIdMapperTest.kt`, `tests/FindingSessionIdMapperLostPrincipalTest.kt`, `tests/FindingSessionIdMapperIterationTest.kt` |
| `o.k.models.sessions.infinispan.changes.sessions.AbstractLastSessionRefreshStore` (+ `PersisterLastSessionRefreshStore`) | buffer | `volatile` reference to a `ConcurrentHashMap`, swapped under `synchronized`, written outside the lock | `tests/LastSessionRefreshStoreTest.kt`, `tests/FindingRefreshStoreLostUpdateTest.kt` |
| `o.k.models.cache.infinispan.RealmCacheManager` (`computeSerialized`) | lock | `ConcurrentHashMap` of `ReentrantLock` created by `computeIfAbsent`, removed by the holder | `tests/FindingRealmComputeSerializedTest.kt` |
| `o.k.models.sessions.infinispan.changes.SerializeExecutionsByKey` | lock | the same code as `computeSerialized` | no: identical code to the tested `computeSerialized`, Javadoc says "best-effort", no callers in the repository |
| `o.k.authorization.policy.provider.js.ScriptCache` | cache | `Collections.synchronizedMap(LinkedHashMap)` LRU + `AtomicBoolean` spin lock (CAS + `parkNanos`, `lazySet(false)` release) | `tests/ScriptCacheTest.kt`, `tests/ScriptCacheSmallTest.kt` |
| `o.k.models.cache.infinispan.CacheManager` (+ `UpdateCounter`) | cache | `AtomicLong` revision counter + Infinispan revision cache with `AdvancedCache.lock` and batching | no: needs Infinispan caches with locking and batching (an embedded cache manager and its threads) |
| `o.k.keys.infinispan.InfinispanPublicKeyStorageProvider` | cache, future | shared `ConcurrentHashMap` of `FutureTask` (in-flight loads) + Infinispan cache + `Time` | no: needs an Infinispan `Cache` and a `KeycloakSession`; a second load is re-checked inside the task |
| `o.k.crl.infinispan.InfinispanCrlStorageProviderFactory` | cache, future | `ConcurrentHashMap` of `FutureTask` + double-checked cache init | no: same pattern as the public key storage, Infinispan cache |
| `o.k.models.sessions.infinispan.InfinispanSingleUseObjectProviderFactory` | state machine | `volatile` flags, `ReentrantLock` around `reloadPending`, `synchronized` reload, DCL initialisation | no: driven by Infinispan view/topology listeners and an executor |
| `o.k.cluster.infinispan.InfinispanClusterProvider` + `TaskCallback` | future, registry | `ConcurrentHashMap` of callbacks, two `CountDownLatch`es, `volatile` future, Infinispan `putIfAbsent` lock entry | no: needs a clustered Infinispan work cache and its listeners |
| `o.k.cluster.infinispan.remote.RemoteInfinispanNotificationManager` | listeners | `ConcurrentMultivaluedHashMap` of listeners + `ConcurrentHashMap` of callbacks | no: Hot Rod remote cache |
| `o.k.models.sessions.infinispan.SessionAffinityService` | other (key generator) | `volatile` topology + `AtomicReferenceFieldUpdater.updateAndGet` keeping the newest topology | no: Infinispan `ConsistentHash`/`KeyPartitioner`; documented best-effort, the update is monotone |
| `o.k.models.sessions.infinispan.expiration.BaseExpirationTask` | scheduler | `AtomicReference` of the current task, CAS reschedule chain on `CompletableFuture` | no: creates its own single-thread executor; a reschedule after `stop()` is possible by reading but ends in a rejected task |
| `o.k.services.DefaultComponentFactoryProviderFactory` | cache | `AtomicReference<ConcurrentHashMap>` swapped on full invalidation, `computeIfAbsent` + per-id invalidation | no: needs `KeycloakSessionFactory`, `Config` and component-model fakes; over the budget |
| `o.k.models.cache.infinispan.DefaultLazyLoader` | lazy init | double-checked locking on a `volatile` field | no: correct by reading; needs a `KeycloakSession` |
| `o.k.models.delegate.ClientModelLazyDelegate` | lazy init | `AtomicMarkableReference` CAS | no: the supplier may run twice, nothing promises otherwise |
| `o.k.common.util.ConcurrentMultivaluedHashMap` | map | `ConcurrentHashMap` + `CopyOnWriteArrayList` values, `compute`-based `getList` | no: delegates to JDK collections; `add` is not atomic against a removal of the key, but there is no Javadoc and no caller removes keys concurrently |
| `o.k.common.util.Time` | other (clock) | static `volatile` offset | no: static and trivial |
| `o.k.services.managers.DefaultBlockingBruteForceProtector` | registry | `synchronizedMap(LinkedHashMap)` of thread names, `computeIfAbsent`/`computeIfPresent`, transaction callbacks | no: keyed by thread names and needs a `KeycloakSession` transaction manager |
| `o.k.email.TokenAuthEmailAuthenticator` | cache, lock | `ConcurrentHashMap` token store + per-realm lock objects with `synchronized` and re-check | no: HTTP token endpoint and vault; the per-realm lock is the `computeSerialized` pattern, but guarded by a re-check of the token store |
| `o.k.protocol.oid4vc.issuance.signing.vcdm.JsonLdContextDocumentLoader` | cache, future | `synchronized` LRU `LinkedHashMap` + `ConcurrentHashMap` of in-flight `CompletableFuture` | no: needs an Apache HttpClient fake and the JSON-LD parser; the owner re-checks the cache, correct by reading |
| `o.k.adapters.saml.rotation.SamlDescriptorPublicKeyLocator` | cache | `ConcurrentHashMap`s + `volatile` last request time + `synchronized` clear-and-refill | no: HTTP download, SAML parsing, wall clock |
| `o.k.policy.DenylistPasswordPolicyProviderFactory` (+ `FileBasedPasswordDenylist`) | lazy init, cache | DCL on `volatile` fields, `synchronized` reload | no: file system and wall clock |
| `o.k.crypto.hash.BlockChunkManager` | pool | `ConcurrentLinkedDeque` of `SoftReference` chunks | no: soft references (GC); each lease is used by one thread |
| `o.k.admin.client.token.TokenManager` (keycloak-admin-client, newest release 26.0.13) | state machine | `synchronized` methods; `grantToken()` returns `currentToken` read outside the lock | no: needs a JAX-RS client and the static RESTEasy client provider; `grantToken()` racing `logout()` could return `null` (not tested) |
| `o.k.quarkus.runtime.httpclient.VertxHttpClientProvider.ChunkedInputStream` | buffer | `LinkedBlockingQueue` + `volatile` error/ended flags | no: Vert.x response types; the error is written before the queue add, correct by reading |
| `DefaultFreeMarkerProviderFactory`, `GzipResourceEncodingProviderFactory`, `WebAuthnCredentialProviderFactory`, `CryptoIntegration`, `KeycloakLogFilter` | lazy init | double-checked locking on `volatile` fields | no: correct by reading; static or file-system state |
| `o.k.jgroups.certificates.CertificateReloadManager`, `o.k.jgroups.protocol.KEYCLOAK_JDBC_PING2` | scheduler | `ReentrantLock` + scheduled reloads; `volatile` health state | no: JGroups and database |

## Results
Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations, 1 before, 1 after. Finding tests: one custom
scenario, up to 10,000 invocations. Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does
not pass, then `classic` if `sc` does not pass either.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SessionIdMapperTest | org.keycloak.adapters.spi.InMemorySessionIdMapper | map, removeSession, getUserSessions, hasSession, getSessionFromSSO (one principal, sessions 1–2) | FAIL | FAIL | FAIL | BUG-SC (F2; see Notes) |
| FindingSessionIdMapperLostPrincipalTest | org.keycloak.adapters.spi.InMemorySessionIdMapper | map(1); removeSession(1) ‖ map(2); getUserSessions(), removeSession(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSessionIdMapperIterationTest | org.keycloak.adapters.spi.InMemorySessionIdMapper | map(1); getUserSessions() ‖ map(2); getUserSessions() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| LastSessionRefreshStoreTest | org.keycloak.models.sessions.infinispan.changes.sessions.AbstractLastSessionRefreshStore | refresh, tick (timer task); `@Validate`: after a final flush every refreshed session was written | TIMEOUT | TIMEOUT | TIMEOUT | no result (classic passed 2 of 8 scenarios before the timeout) |
| FindingRefreshStoreLostUpdateTest | org.keycloak.models.sessions.infinispan.changes.sessions.AbstractLastSessionRefreshStore | refresh(2) ‖ refresh(3); tick(), written() | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingRealmComputeSerializedTest | org.keycloak.models.cache.infinispan.RealmCacheManager | compute(), compute() ‖ compute() (same realm id) | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F4) |
| ScriptCacheTest | org.keycloak.authorization.policy.provider.js.ScriptCache | get (computeIfAbsent), remove; ids 2–4, capacity 2 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic: 8 scenarios, 8000 invocations, none exhausted) |
| ScriptCacheSmallTest | org.keycloak.authorization.policy.provider.js.ScriptCache | get(1) ‖ get(2); get(3) (same policy) | not run | not run | PASS | NO-FINDING (161 executions, exhausted) |
| ToolGapClockInConstructorTest | — (checker) | clockWentBack() ‖ clockWentBack() | FAIL | FAIL | FAIL | TOOL-GAP (G1) |

## Findings

### F1. `InMemorySessionIdMapper`: a login during the logout of another session of the same user drops the new session from the user's session set — BUG-SC
- Test: `tests/FindingSessionIdMapperLostPrincipalTest.kt`; logs: `out/logs/FindingSessionIdMapperLostPrincipalTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* map(1): void | |
  | removeSession(1): void | map(2): void |
  | *after:* getUserSessions(): null | |
  | *after:* removeSession(2): NullPointerException | |

  `map(s)` is `map("idx<s>", "alice", "s<s>")`. In either order of the parallel calls, `alice` ends with exactly the
  session `s2`, so `getUserSessions("alice")` must be `[s2]` and `removeSession("s2")` must succeed.
- Explanation: `removeSession` (`InMemorySessionIdMapper.java:95-110`) removes the session from the principal's set
  (line 105), sees it empty (line 106) and then removes the set from `principalToSession` (line 107). `map`
  (lines 70-92) fetches the principal's set (line 82), finds it non-null and adds the new session (line 90) and
  `sessionToPrincipal` (line 91). The classic trace switches between line 106 and line 107: `map(2)` runs completely,
  adding `s2` to the set that is then removed. `s2 → alice` stays in `sessionToPrincipal`, so `removeSession("s2")`
  gets `null` for the set at line 104 and throws at line 105. Each map operation is atomic; the
  "empty, so remove" sequence over two of them is not. A plain interleaving, no relaxed memory involved.
- Contract: `SessionIdMapper.getUserSessions`: "Returns set of HTTP session IDs for the given principal."
  (`SessionIdMapper.java`, lines 40-44); `map`: "Establishes mapping between user session ID, principal and HTTP
  session ID." (lines 53-59). The class is shared between request threads by design (one instance per deployment,
  concurrent maps). Consequence: `ElytronSamlSessionStore.logoutByPrincipal` (lines 97-108 at the pinned commit) logs
  out exactly the sessions `getUserSessions` returns; it is used for a SAML `LogoutRequest` without a session index
  (`WebBrowserSsoAuthenticationHandler.java:69-70`). `removeSession` runs on logout (`ElytronSamlSessionStore.java:88`)
  and when the container destroys an HTTP session (`IdMapperUpdaterSessionListener.java:115`), `map` on login
  (`ElytronSamlSessionStore.java:168`). So `s2` stays logged in after the identity provider logs `alice` out, and its
  later removal throws.
- Hardware: not needed (plain interleaving).
- Upstream: not reported as a race. Open PR #55521 (2026-11-25, not merged; for issue #55263, "SAML adapter session
  mapper fails to terminate all sessions on logout", about shared session indexes and principal names) rewrites the
  class with plain `HashMap`s and `synchronized` methods, which would remove this race as a side effect.
- Confidence: high that the behaviour is real; medium-high on impact (needs a session end and a login of the same
  principal at the same moment).

### F2. `InMemorySessionIdMapper.getUserSessions` iterates a synchronized set without its lock and throws `ConcurrentModificationException` during a login — BUG-SC
- Test: `tests/FindingSessionIdMapperIterationTest.kt`; logs: `out/logs/FindingSessionIdMapperIterationTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* map(1): void | |
  | getUserSessions(): ConcurrentModificationException | map(2): void |
  | *after:* getUserSessions(): [s1,s2] | |

- Explanation: `getUserSessions` (`InMemorySessionIdMapper.java:56-62`) copies the principal's set with
  `copy.addAll(lookup)` (line 60). `AbstractCollection.addAll` iterates `lookup`, a `Collections.synchronizedSet`
  (line 84), whose `iterator()` is not synchronized. `map` adds to the set with the synchronized `add` (line 90),
  which does not exclude the unsynchronized iteration. The trace: thread 1 creates the iterator (modification count
  1), thread 2 adds `s2` (count 2), thread 1's `next()` throws (`HashMap.java:1597`, stack trace in the log, through
  `InMemorySessionIdMapper.java:60`). The random test's minimized failure is the same unsynchronized iteration: an
  iteration that overlaps the first `add` into a new set sees an empty table (see Notes).
- Contract: `Collections.synchronizedSet` Javadoc: "It is imperative that the user manually synchronize on the returned
  set when iterating over it … Failure to follow this advice may result in non-deterministic behavior." Against it,
  `SessionIdMapper.getUserSessions`: "Returns set of HTTP session IDs for the given principal." Consequence: the
  logout by principal (`ElytronSamlSessionStore.java:98`) fails with the exception while another session of the same
  user logs in (or, by the same mechanism, is removed; that variant was not run).
- Hardware: not needed (plain interleaving).
- Upstream: not reported; the open PR #55521 (see F1) makes `getUserSessions` `synchronized`, which would remove it.
- Confidence: high.

### F3. `AbstractLastSessionRefreshStore`: a refresh recorded during a flush lands in the batch that is being written and is never written — BUG-SC
- Test: `tests/FindingRefreshStoreLostUpdateTest.kt`; logs: `out/logs/FindingRefreshStoreLostUpdateTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (all three checkers), store flushing at one pending refresh:

  | Thread 1 | Thread 2 |
  |---|---|
  | refresh(2): void | refresh(3): void |
  | *after:* tick(): void | |
  | *after:* written(): [s2] | |

  `refresh(s)` is `putLastSessionRefresh(null, "s<s>", "r1", 100)`; `tick()` runs the production timer task
  `AbstractLastSessionRefreshStoreFactory.PropagateLastSessionRefreshTask`; `written()` lists the session ids passed to
  `sendMessage`. Sequentially both sessions are written: `[s2, s3]`.
- Explanation: the current batch is a `ConcurrentHashMap` in a `volatile` field (`AbstractLastSessionRefreshStore.java:36`).
  `putLastSessionRefresh` reads the field and puts into the map it got (line 48), without the store's lock. The flush
  (`checkSendingMessage`, lines 55-64) swaps in a new map under `synchronized` (`prepareSendingMessage`, lines 71-77)
  and writes the old one outside the lock (line 61; "Sending message doesn't need to be synchronized"). In the classic
  trace thread 2 reads batch A and is preempted inside its put; thread 1 puts `s2` into A, flushes (swap to B) and
  starts iterating A; thread 2's put of `s3` lands in A in a slot the writer has passed, and its own flush check sees
  the empty B; the writer writes `[s2]`; the next timer run finds B empty. A put into A after the writer has finished
  is lost the same way. In production the flush is triggered by the 100th pending refresh or by the timer task
  (every 5 s, flushing after 60 s; `AbstractLastSessionRefreshStoreFactory.java:31-38`), both through the same swap.
- Contract: `PersisterLastSessionRefreshStore` Javadoc: "The store is supposed to do periodic bulk update of
  lastSessionRefresh times of all userSessions, which were refreshed during some period of time. The updates are sent
  to UserSessionPersisterProvider (DB)" (`PersisterLastSessionRefreshStore.java:35-36`), and
  `SessionTimeoutHelper.PERIODIC_TASK_INTERVAL_SECONDS`: "Interval specifies maximum time, for which the
  \"userSession.lastSessionRefresh\" may contain stale value" (60 s, `SessionTimeoutHelper.java:26-32`). A lost refresh
  keeps the database value stale until the same session is refreshed again. Caller: `UserSessionAdapter.setLastSessionRefresh`
  for offline sessions when persistent user sessions are disabled (`UserSessionAdapter.java:226-229`; the store is
  created in `InfinispanUserSessionProviderFactory.java:259` of the 26.8.2 sources, line 241 at the pinned commit).
- Hardware: not needed (plain interleaving).
- Upstream: not reported. Volatile (non-persistent) sessions are deprecated in 26.8; open issue #56051 plans to remove
  `PersisterLastSessionRefreshStore` and write volatile offline sessions through the changelog instead (#52122 tracks
  the removal of volatile sessions).
- Confidence: high that the behaviour is real; impact limited to deployments with persistent user sessions disabled.

### F4. `RealmCacheManager.computeSerialized` lets two computations for the same realm run at the same time — BUG-SC (low impact)
- Test: `tests/FindingRealmComputeSerializedTest.kt`; logs: `out/logs/FindingRealmComputeSerializedTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (classic; `sc` and `jmm` did not finish within 120 s):

  | Thread 1 | Thread 2 |
  |---|---|
  | compute(): 1 | compute(): 2 |
  | compute(): 1 | |

  `compute()` runs `computeSerialized(null, "realm-1", f)` where `f` returns the number of computations running at
  that moment, itself included. Sequentially every call returns 1.
- Explanation: `computeSerialized` (`RealmCacheManager.java:138-155`) gets the lock from `cacheInteractions` with
  `computeIfAbsent` (line 141), locks it (143), re-inserts it with `putIfAbsent` (145), computes (150), unlocks (152)
  and removes it (153). In the trace thread 2's `computeIfAbsent` installs L1 and is preempted before returning;
  thread 1 locks L1, computes, unlocks and removes L1; its second call creates L2 and starts computing; thread 2 then
  locks the orphaned L1, gets L2 from `putIfAbsent`, logs "Concurrent execution detected for realm" (lines 146-148)
  at debug level and computes anyway (`compute(): 2`).
- Contract: "Compute a cached realm and ensure that this happens only once with the current Keycloak instance. Use
  this to avoid concurrent preparations of a realm in parallel threads." (`RealmCacheManager.java:131-137`). Against
  calling it a bug: the identical `SerializeExecutionsByKey` documents the same code as "best-effort"
  (`SerializeExecutionsByKey.java:25-29`), the code logs the case it cannot prevent, and the effect is a second
  database load of the realm or client (the purpose is to stop a cache stampede, upstream #21521, #22988), not a wrong
  result. Callers: `RealmCacheSession.java:486, 539, 1205, 1328` (realm by id/name, client by id/client id).
- Hardware: not needed (plain interleaving).
- Upstream: not found.
- Confidence: high that the behaviour is real; low-medium that the maintainers treat it as a bug rather than a
  best-effort limit.

## Tool gaps and limitations met
- **G1. A clock read in the test-class constructor disagrees with the clock inside operations** (false failure under
  all three checkers; `tests/ToolGapClockInConstructorTest.kt`, logs `out/logs/ToolGapClockInConstructorTest.*.log`).
  Inside the analysed code Lincheck answers `System.currentTimeMillis()`/`nanoTime()` with the constant 1337
  (`lincheck-src/.../nativecalls/DeterministicTimeMethodDescriptor.kt:21`), but the test instance is built outside it
  and reads the real clock. Found with the first version of `FindingRefreshStoreLostUpdateTest`
  (`out/logs/v1/`): `AbstractLastSessionRefreshStore.lastRun` was initialised with the real time (1797083148 s) in the
  constructor, the timer task compared it with `Time.currentTime()` = 1 inside the scenario, and no flush ever ran
  (`written(): []`). The tests were changed to the size-triggered flush, which does not depend on time.
- `sc`/`jmm` TIMEOUT on lock-heavy code: `FindingRealmComputeSerializedTest` (`ConcurrentHashMap.computeIfAbsent` +
  `ReentrantLock`, scenario 1 of 1 not finished) and `ScriptCacheTest` (spin lock with `parkNanos` around a
  synchronized `LinkedHashMap`, scenario 1 of 8 not finished); the known slowness of the experimental checker on
  lock-heavy code (defect L26, partly fixed). The small custom scenario `ScriptCacheSmallTest` finished under `jmm`.
- `LastSessionRefreshStoreTest` timed out under all three checkers, `classic` included (8 × 1000 invocations of
  `ConcurrentHashMap` iteration and `synchronized` are too slow for 120 s); `classic` passed scenarios 1 and 2 before
  the timeout. Scenario 1 refreshes the same session in both threads, which hides a lost put. The finding test is the
  evidence for this structure.
- Warnings `Failed to get object field offset for field realmId` / `lastSessionRefresh` (the `SessionData` record) and
  `arg$1`/`arg$2` (lambda fields) appear in the `sc`/`jmm` logs; they did not change any result.

## Notes
- The minimized first failure of the random `SessionIdMapperTest` is `map(1): void ‖ getUserSessions(): []`: the
  iteration of the set (F2's unsynchronized `copy.addAll`) overlaps the first `add` into the set while the `HashMap`
  table is being allocated, and sees no element. Sequentially the lookup returns `null` before and `[s1]` after the
  `map`. On its own an empty set and `null` both mean "no sessions", so this outcome is harmless; it is the same root
  cause as F2, whose minimized test shows the harmful outcome.
- `FindingRefreshStoreLostUpdateTest` v1 (timer-triggered flush) is a wrong test caused by G1; its logs are kept in
  `out/logs/v1/`. The test store uses `maxCount = 1` and a time limit of 1,000,000 s, so only the size trigger
  flushes; the production store uses `maxCount = 100` and 60 s with the same swap code.
- `F4`'s `sc`/`jmm` results are TIMEOUT, so the candidate rests on the classic checker alone; it is a plain
  interleaving, and the trace is explained line by line above.
- The upstream sparse clone (`upstream/`) was deleted after the survey; `upstream-files.txt` lists its JVM files.
  No stubs were used; the only fake is the recording `sendMessage` of the abstract refresh store (in the test).
