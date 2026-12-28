# Verification — apache/incubator-seata (seata-config-core / seata-discovery-core 2.6.0, server rate limiter @ b33d3e10)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ConfigurationCache` loses a change that arrives during a load of the same key (BUG-SC) | REAL-BUG (BUG-SC, high) | Source lines 55-72 and 79-99; classic re-run FAIL (same trace); event sources File and Nacos (no re-delivery of an unchanged value); readers and listener threads; repair paths; upstream 2.x head, v2.7.0 tag, issues |
| F2 rate-limit switch on at run time → NPE in `TokenBucketLimiter.canPass` (BUG-SC) | REAL-BUG (BUG-SC, high) | Six copied server classes diffed against upstream b33d3e1: identical; the stub is unreachable; classic re-run FAIL; contract in the configuration reference; server wiring (DefaultCoordinator, LimitRequestDecorator, dispatcher) |
| F3 `ConsistentHashLoadBalance.select` returns a server not in the caller's list (BUG-SC) | REAL-BUG (BUG-SC, high) | Source lines 57-103; classic re-run FAIL (loop heuristics raised, L24 (b)); one-server jmm log; how the client calls the singleton; contract and upstream test; upstream |
| G1 sc + monitors + `MessageDigest` → NPE in `CoherenceOrder` / false hang (tool gap, "new") | genuine; L15 family (new crash site), trace-collection part = L29 remainder | Re-ran `ScLockDigestTest.sc` (same NPE, in the replay that collects the trace); two new reductions; read the crash site in `lincheck-src` |
| G2 classic passes F3 with default loop heuristics (tool gap, known) | genuine, L24 (b) | Agent's log only (1000 invocations, 0 of 1 exhausted); with raised heuristics classic fails (re-run) |

Upstream state (GET only): the default branch `2.x` head is still `b33d3e1053d5` (2026-12-12T08:43Z). The newest
release on Maven Central is 2.6.0. GitHub has a `v2.7.0` release (2026-10-14, marked "Release Candidate (Round4)",
tag commit `ddd37fff`), not on Maven Central. `ConfigurationCache.java`, `ConsistentHashLoadBalance.java`,
`TokenBucketLimiter.java` and `RateLimiterHandler.java` are byte-identical in the 2.6.0 sources jar / `java-src/`, at
the 2.x head and at `v2.7.0`.

## F1. ConfigurationCache loses a configuration change that arrives while another thread loads the same key, and keeps serving the old value until the key changes again

**Source** (`sources/org/apache/seata/config/ConfigurationCache.java`, 2.6.0). The proxy handler checks the static
`ConcurrentHashMap` `CONFIG_CACHE` (line 79). On a miss, or when the caller's default differs from the cached one
(lines 87-88), it registers the cache as listener of the key (lines 89-90), calls the real configuration
(`method.invoke`, line 92) and stores the result with an unconditional `CONFIG_CACHE.put` (line 96). A change event
(`onProcessEvent` → `onChangeEvent`, lines 48-72) stores the new value with its own `put` (line 60 when the key is not
cached, lines 64-66 otherwise). Read (line 92) and store (line 96) are two steps with nothing that orders them against
the event. The agent's explanation is right.

**Evidence.** Re-run `classic`: FAIL in 18 s (`out/verify-logs/FindingConfigurationCacheStaleTest.classic.log`):
`get(): v1 ‖ change(): void`, post `get(): v1`. Trace: T1 `CONFIG_CACHE.get` → null (line 79),
`method.invoke` → "v1" (line 92), switch inside `CONFIG_CACHE.put`; T2 sets the source to v2, `onChangeEvent` finds
no entry (line 56) and puts `ObjectWrapper("v2")` (line 60); T1's `put` replaces it (it returns `ObjectWrapper#2`, the
v2 wrapper) and returns v1; the post `get` hits the v1 wrapper. The agent's sc and jmm logs fail the same way. Only
`ConcurrentHashMap` operations race: a plain interleaving; no checker artefact of addendum §B1/§B3 (the cache's static
state is cleared in `setUp()` with the library's `clear()`, as the upstream tests do; the run uses
`-Dsun.reflect.inflationThreshold=2147483647` for the proxy's `Method.invoke`).

**Is the loss permanent?** After the race the cache holds the v1 wrapper with the loader's default. Reads with the
same (or no) default return it (lines 87-88, 99). The configuration centers do not re-send an unchanged value:
`FileConfiguration`'s listener reports a key only when it differs from the last reported value
(`FileConfiguration.java:401-404`); Nacos compares the old and new properties and fires only for changed keys
(upstream `NacosConfiguration.java:459-475` at b33d3e1; it even fires before it replaces `seataConfig`, line 477, so a
load that starts after the event can still read the old value). So the stale value stays until (a) the key changes
again, (b) some caller reads the key with a different non-null default (that reloads it), or (c) for the few keys that
also have a `CachedConfigurationChangeListener` (upstream: `RateLimiterHandler`, `LockRetryController`,
`Tm/RmNettyRemotingClient`, `GlobalTransactionalInterceptorHandler`, `GlobalTransactionScanner`,
`DataBaseDistributedLocker`), that listener's `beforeEvent` hands the event to the cache a second time
(`CachedConfigurationChangeListener.java:24-28`), asynchronously on the shared `configListenerOperate` thread
(`ConfigurationChangeListener.java:43-49, 63-68`); that repairs the cache only if it runs after the stale `put`.
For every other key the loss lasts until the next change of the key.

**Threads.** Readers: every component reads through `ConfigurationFactory.getInstance()`, the cache proxy
(`ConfigurationFactory.java:174, 176`), on application and RPC threads, e.g. every client request:
`AbstractNettyRemotingClient.sendSyncRequest` (line 162) → `loadBalance` → `aliveLookup` (line 298) →
`RegistryService.getServiceGroup` → `getConfig("service.vgroupMapping.<group>")` (`RegistryService.java:140-145`), and
`LoadBalanceFactory.getInstance` (line 54) for lists of two or more servers. Change deliverers: the file listener's
executor thread (`FileConfiguration.java:370-376, 393-425`), the Nacos client's callback (`NacosListener.innerReceive`),
the Apollo and ZooKeeper client callbacks (upstream `ApolloConfiguration.java:100`, `ZookeeperConfiguration.java:423-445`).
The miss path runs on the first read of each key (many keys are first read lazily, at first use) and on every read whose
default differs from the cached one.

**Contract.** No Javadoc (the class comment is empty, line 31-32). Evident contract: the cache subscribes itself to every
key it loads (lines 89-90) precisely to store each new value (lines 55-72); upstream `ConfigurationCacheTests.java:56-60`
(b33d3e1) asserts that `getConfig` returns the value of the last change event (`assertEquals("1", test)`); the
transaction-group guide relies on run-time changes of a key read through the cache: "When a cluster failure occurs,
failover can be quickly performed by switching to the corresponding group"
(`apache/incubator-seata-website`, `i18n/en/docusaurus-plugin-content-docs/current/user/txgroup/transaction-group.md:20`,
the switch is a change of `service.vgroupMapping.<group>`, read at `RegistryService.java:145`); the configuration
reference marks the `ratelimit.*` keys "(support hot configuration)" (`.../current/user/configurations.md:246-249`).
A change that has completed and is then undone by a concurrent load contradicts all of these.

**Upstream.** Not found. Related: issue #3798 (open since 2021, "optimize concurrent processing of the cache layer")
notes that concurrent misses both read the configuration center and write the cache, and proposes double-checked
locking; it does not describe the lost change. #3785 (open) is the older "cache not refreshed after a Nacos change"
question from before the cache subscribed itself; #5360 is about `removeConfigListener`; PR #6420 refactored the cache.

**Severity: high** — an update is lost: after a configuration change has completed, the cache serves the old value until
the next change of that key. The window needs a load of the key (first read, or a read with a new default) to overlap
its change.

## F2. Switching server.ratelimit.enable on at run time makes concurrent GlobalBegin requests fail with a NullPointerException in TokenBucketLimiter.canPass

**Copies and stub.** I fetched the seven files from `apache/incubator-seata@b33d3e1053d5` and diffed them with
`java-src/`: `AbstractTransactionRequestHandler`, `TokenBucketLimiter`, `RateLimiter`, `RateLimitInfo`,
`RateLimiterHandler`, `RateLimiterHandlerConfig` are identical; `MetricsPublisher` is the stub (one empty
`postRateLimitEvent`). `RateLimiterHandler` calls it only at line 85, after `canPass()` returned `false`; the test's bucket
has 100 tokens and at most two `begin()` calls take one, and the failing call throws at line 79 before it: unreachable.
`RateLimiterHandler.java` is also identical at `v2.6.0` and `v2.7.0`.

**Source.** `TokenBucketLimiter` fields `enable` (line 44) and `bucket` (line 64) are plain. `init()` builds the bucket only
when enabled (lines 84, 94-95); the default is `false` (`DefaultValues.java:605`, seata-common 2.6.0), so a server started
with the limiter off has `bucket == null`. A change event reaches `RateLimiterHandler.onChangeEvent` (registered at
lines 66-69): `config.setEnable(true)` (line 110), `rateLimiter.reInit(config)` (line 121) → `enable = true` (line 111),
then `initBucket()` (lines 116-117), which builds the bucket, adds the initial tokens (lines 146-148) and stores it last
(line 150). `handle` reads `isEnable()` (line 74) and for a GlobalBegin calls `canPass()` (line 79) =
`bucket.tryConsume(1)` (line 106). Between lines 111 and 150 a request sees `enable == true` and `bucket == null`.
Server wiring (upstream b33d3e1): `DefaultCoordinator.onRequest` wraps every TC request in a `LimitRequestDecorator`
(`DefaultCoordinator.java:809-817`), whose constructor takes `RateLimiterHandler.getInstance()` and whose `handle`
calls it (`LimitRequestDecorator.java:37-44`). The NPE leaves `onRequest`; `ServerOnRequestProcessor.java:216-217`
sends no response, and the dispatcher only logs it (`AbstractNettyRemoting.java:314-318`, seata-core 2.6.0); the
client's GlobalBegin times out.

**Evidence.** Re-run `classic`: FAIL in 16 s (`out/verify-logs/FindingRateLimiterEnableTest.classic.log`):
`enable(): void ‖ begin(): NullPointerException`, post `begin(): Success`; the switch is inside
`bucket.addTokens(100)` (line 148), before `bucket = LockFreeBucket#1` (line 150); stack
`TokenBucketLimiter.canPass(TokenBucketLimiter.java:106)` ← `RateLimiterHandler.handle(RateLimiterHandler.java:79)`.
Sequentially `begin()` succeeds in both orders. The agent's sc and jmm logs agree. No checker artefact (plain fields,
objects created in `setUp()`, `Duration.ofSeconds` appears in the trace but the replay is clean).
Test faithfulness: the handler is built with its public constructor around a limiter that did not run `init()`; that is
exactly `init()`'s result with the switch off (`enable=false`, `bucket=null`); `setUp()` sets the token numbers through
three change events, which with the limiter disabled only copy the numbers (`reInit` lines 111-114, 125).

**Contract.** Seata configuration reference, `ratelimit.enable`: "Default is false (support hot configuration)"
(`apache/incubator-seata-website@a0d2af8e` and the current `docusaurus` head `e0114c39`,
`i18n/en/docusaurus-plugin-content-docs/current/user/configurations.md:246`). A hot switch that makes requests throw
violates it.

**Upstream.** Not found (no issue mentions `TokenBucketLimiter` or an NPE in `canPass`; feature PRs #6756 merged, #4053
open; #7242 changed the token-number default).

**Severity: high** — a core operation throws: every GlobalBegin that crosses the window fails with an NPE and gets no
response.

## F3. ConsistentHashLoadBalance.select returns a server that is not in the caller's list while another thread selects from a changed server list

**Source** (`sources/.../discovery/loadbalance/ConsistentHashLoadBalance.java`, 2.6.0). One volatile
`selectorWrapper` per balancer (line 53, created once under the balancer's monitor, lines 58-65). `getSelector`
(lines 81-91) compares the caller's list with the volatile set `invokers` without the lock (`equals`, lines 93-103) and
returns the volatile `selector` (line 90). A caller with another list rebuilds under `synchronized (this)`: `selector`
first (line 85), `invokers` second (line 86). Check (lines 94-98) and use (line 90) are separate reads, so a reader whose
check passed against the old set can read the new ring (classic trace), and a reader between lines 85 and 86 reads the
old set and the new ring (the one-server jmm trace). Confirmed as the agent describes.

**Evidence.** Re-run `classic` of the final two-server test (`loopIterationsBeforeThreadSwitch = 200`, `loopBound = 300`):
FAIL in 38 s (`out/verify-logs/FindingConsistentHashSelectTest.classic.log`): `selectB(): 10.0.0.3:8091 ‖
selectA(): 10.0.0.3:8091`, init and post `selectA(): 10.0.0.1:8091`. Trace: T2's `equals(A)` reads `invokers` =
`HashSet#1` ({1, 2}) and is inside `contains("10.0.0.2:8091")` when T1 runs the whole `selectB`; T2 then reads
`selector` = `ConsistentHashSelector#2` (the ring of B) and returns 10.0.0.3:8091. Raising the loop heuristics is the
documented workaround for L24 (b) (`GUIDE-RUN3.md` §6); with the defaults classic passes (G2). The second window is in
the agent's one-server jmm log (`out/logs/singleton-lists/FindingConsistentHashSelectTest.jmm.log`:
`selectB(): 10.0.0.2:8091 ‖ selectA(): 10.0.0.2:8091` with A = {10.0.0.1}). Only volatile accesses and a monitor
race: no relaxed-memory shape. The `sc` runs are not evidence (G1).

**Use in practice.** `@LoadLevel` defaults to `Scope.SINGLETON` (`LoadLevel.java:50`) and
`LoadBalanceFactory.getInstance` loads the configured balancer by name (lines 53-55), so one instance serves the TM and
RM clients of the process. Both normally use the application's single transaction group, so "different groups sharing
one ring" is not the common case. Different lists still meet in practice: every request reads the group's current alive
list (`AbstractNettyRemotingClient.java:298`) and passes it to the balancer when it has more than one server
(lines 309-314), and the list object is replaced by every reconnect of the TM or RM client
(`NettyClientChannelManager.doReconnect`, `refreshAliveLookup` at lines 280 and 282) and by a switch of
`service.vgroupMapping.<group>` (the documented failover). So during a membership change, threads hold the old and new
lists; the result is sent to (`sendSyncRequest`, line 162) can be a server outside the caller's list, also one that has
just left (a thread with the new list reading a ring rebuilt by a thread still holding the old one).

**Contract.** `LoadBalance.java:29-38`: "Select t. @param invokers the invokers … @return the t": the evident contract
of a load balancer, and what all other implementations do, is to return one of `invokers`. Upstream
`LoadBalanceTest.java:121-136` (b33d3e1) changes the list between calls and asserts that a new selector is used
(`assertNotEquals(o1, o3)`), and `getSelectedCounter` (lines 187-189) counts every result in a map keyed by the given
addresses. Open PR #7887 documents the wrapper as "Cache selector instances and update selectors when the service
instance list changes".

**Upstream.** Not found (the cached wrapper came with PR #7072, merged 2025-03-07; no issue about it).

**Severity: high** (by the scale: the core operation returns a wrong result). Reach is limited: `ConsistentHashLoadBalance`
is not the default (`XID`), and the race needs a list change while requests are sent.

## Tool gaps

### G1. sc + monitors + `MessageDigest`: NPE in `CoherenceOrder$Entry.position` or a false hang — genuine, L15 family (new crash site)

- **Re-run** `ScLockDigestTest.sc` (`out/verify-logs/ScLockDigestTest.sc.log`, FAIL 43 s): the same failure as the agent's.
  The final failure is `NullPointerException at CoherenceOrder$Entry.position(CoherenceOrder.kt:87)` thrown from
  `Strategy.verify$collectTrace` → `ManagedStrategy.tryCollectTrace` → `EventStructureStrategy.runNextExploration`
  (line 181, the consistency check after the run) → `CoherenceOrder.checkSequentialConsistency`. So it happens in the
  replay that collects the trace of a failure already found (the copy has the library's race), not in the exploration.
  During that replay the same NPE is thrown at the monitorenter (`EventStructure.canAppendLockResponse`,
  `EventStructure.kt:1306`), then "Expected to replay event … ThreadFinish but got Read^req(CopyWrapper@66::invokers)".
  The found failure (invalid results) is never printed. The agent's one-server run of the library itself has the same
  shape (its log shows no "Invalid execution results" section either; the agent's "reports the invalid result" is not in
  the log).
- **Crash site** (`./lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/consistency/CoherenceOrder.kt`):
  `positions[write]!!` (line 87) in `relates` (line 119). The candidate coherence orders are built from the memory-access
  index (`generate`, lines 324-351: `memoryAccessEventIndex.getWrites(location)`, which holds the location's
  `event.allocation` plus its writes, `EventIndexing.kt`), while `relates` takes the location from
  `getLocationForSameLocationWriteAccesses` (`Event.kt:509-519`), which also counts the `Init` event as a write to every
  location of an object in `externalObjects` and an `Alloc` event as a write to every field of its object
  (`EventLabel.kt:829-840`). The NPE means an event that the labels attribute to the location is missing from the
  index's list: two views of "which event created this object" disagree.
- **Reductions** (`tests/ToolGapDigestTraceReplayTest.kt`, new):
  - `ToolGapDigestTraceReplayTest.sc` (non-atomic increment with one `MessageDigest` per call, no monitor): FAIL with the
    correct report, invalid results `inc(): 0 ‖ inc(): 0` and a full trace (`out/verify-logs/ToolGapDigestTraceReplayTest.sc.log`).
    A digest alone does not break the checker.
  - `ToolGapDigestMonitorReplayTest.sc` (the wrapper of seata without the ring: a selector that owns a digest, rebuilt
    under a monitor and read without it, created in the init part): FAIL with an internal error
    (`out/verify-logs/ToolGapDigestMonitorReplayTest.sc.log`): "Expected to replay event with label [0, 6]
    Read^req(ConcurrentHashMap@11::table) but got Read^req(ConcurrentHashMap@28::table)" at
    `ConcurrentHashMap.get` ← `sun.security.util.CryptoAlgorithmConstraints.cachedCheckAlgorithm(…:146)` ←
    `MessageDigest.getInstance(MessageDigest.java:185)` ← `DigestSel.<init>` ← `setUp`, followed by "Wow! You've caught a
    bug in Lincheck". On this JDK (17.0.21) `MessageDigest.getInstance` consults a JDK-internal cache, a
    `ConcurrentHashMap` that uninstrumented `sun.security` code creates lazily behind a `SoftReference` on a static
    singleton (`CryptoAlgorithmConstraints.java:136-151` in jdk17u). The instrumented `java.util.concurrent` code reads it,
    and the checker numbers that object differently in a later exploration (@11, then @28), so the replay diverges.
- **Verdict.** Genuine Lincheck defect. What Lincheck does wrong: an object created by uninstrumented JDK code and first
  touched by instrumented `java.util` code inside the run gets an identity that is not stable across explorations; the
  replay then diverges ("Expected to replay event"), and when this happens while the checker computes a coherence order
  (a lock grant or the end of the trace-collection replay) it crashes with the NPE at `CoherenceOrder.kt:87` instead of
  reporting the failure. Catalogue: the mechanism is L15 ("Objects allocated in code the checker does not instrument change
  identity on replay", partly fixed); the trace-collection crash is the shape of L29, which `GUIDE-RUN3.md` §1 lists as
  fixed in this build (so a remainder of it); the NPE in `CoherenceOrder` is a crash site not in the catalogue.
  The false hang of the two-server versions (`ScLockDigestPairTest`, final `FindingConsistentHashSelectTest.sc`: a thread
  busy inside `Injections.lock`, 30 s invocation timeout) was not re-run; it has the signature of L26 (apollo G1: each lock
  grant copies the graph and runs a full consistency check, `canAppendLockResponse`, `EventStructure.kt:1297-1307`), and in
  `ScLockDigestPairTest` it follows an internal NPE in `ExecutionImpl.add` (`Execution.kt:198`, an unregistered thread),
  i.e. the same corrupted state.

### G2. classic passes FindingConsistentHashSelectTest with the default loop heuristics — genuine, L24 (b)

Agent's log `out/logs/singleton-lists/FindingConsistentHashSelectTest.classic.log`: "No failure found: 1 scenario, 1000
invocations …; exploration exhausted in 0 of 1 scenarios". The ring's constructor loops 10 times per server
(`ConsistentHashLoadBalance.java:112-116`), and the forced switch at the 10th iteration keeps the rebuilding thread from
finishing the loop while the other waits. With `loopIterationsBeforeThreadSwitch = 200`, `loopBound = 300` the same race
fails (agent's `classicLoops` log, and my re-run of the final test). Known: the open part of L24 (b), `GUIDE-RUN3.md` §6.

## Runs

Eight `hunt-*` calls (budget 10), all with `HUNT_LOG_DIR=repos/seata/out/verify-logs`, no jcstress, no herd:

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (adds `tests/ToolGapDigestTraceReplayTest.kt`) | ok |
| 2 | `FindingConfigurationCacheStaleTest classic` (`HUNT_JVM_ARGS=-Dsun.reflect.inflationThreshold=2147483647`) | FAIL 18 s |
| 3 | `FindingRateLimiterEnableTest classic` | FAIL 16 s |
| 4 | `FindingConsistentHashSelectTest classic` | FAIL 38 s |
| 5 | `ScLockDigestTest sc` | FAIL 43 s (NPE `CoherenceOrder.kt:87`) |
| 6 | `ToolGapDigestTraceReplayTest sc` | FAIL 11 s (correct invalid-results report) |
| 7 | `hunt-compile` (adds `ToolGapDigestMonitorReplayTest`) | ok |
| 8 | `ToolGapDigestMonitorReplayTest sc` | FAIL 14 s (internal replay error) |

None of the re-run logs of the findings contains `VerifyError`, "Failed to retransform" or a replay error.
One slip: I ran `java -version` once directly (no test, under a second) while looking for the JDK sources.
`ToolGapDigestTraceReplayControlTest` in the new file was not run (its digest twin already reports correctly).
Upstream files were read with `curl`/`gh api -X GET` into `/tmp`; nothing was cloned.
