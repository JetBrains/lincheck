# apache/incubator-seata — org.apache.seata:seata-config-core:2.6.0, seata-discovery-core:2.6.0, and the server's rate limiter @ b33d3e10

## Scope
JDK 17. 15 of the 18 `hunt-*` calls used (1 fetch, 1 `hunt-javac`, 5 compiles, 5 `hunt-run-class`, 3 `hunt-run`);
no jcstress, no herd.

The pinned commit `b33d3e1053d5b9afb20be121993e836677d347d5` (default branch `2.x`) was still the branch head when
cloned (`upstream-files.txt`: 3036 source files, 3 of them Kotlin or Scala).
The newest release is 2.6.0 (tag `v2.6.0` = `04a42c08`), published on Maven Central for the client-side modules;
`seata-server` is not published (`maven-metadata.xml` 404). So:

- the client-side classes come from Maven Central, fetched with
  `bin/hunt-fetch repos/seata org.apache.seata:seata-common:2.6.0 org.apache.seata:seata-config-core:2.6.0
  org.apache.seata:seata-discovery-core:2.6.0 org.apache.seata:seata-core:2.6.0 com.bucket4j:bucket4j_jdk8-core:8.1.0`
  (`fetch-commands.txt`). `ConfigurationCache`, `AbstractConfiguration`, `FileConfiguration` and
  `ConsistentHashLoadBalance` are the same in 2.6.0 and at the pinned commit
  (`ConfigurationFactory` differs only in `getNonSpringConfiguration`);
- the server's rate limiter (`org.apache.seata.server.limit.*`: `RateLimiterHandler`, `TokenBucketLimiter`,
  `RateLimiter`, `RateLimiterHandlerConfig`, `RateLimitInfo`, `AbstractTransactionRequestHandler`) was copied
  unmodified from the pinned commit into `java-src/` and compiled with `hunt-javac` against the 2.6.0 jars and
  bucket4j 8.1.0 (the server's version). `TokenBucketLimiter.java` is identical at `v2.6.0`
  (`upstream-dl/TokenBucketLimiter.java.v2.6.0`). One stub, see Notes.

Survey (`GUIDE-RUN3.md` §2): the grep of §2 over a sparse checkout of the production code of `common`, `core`,
`server`, `rm-datasource`, `rm`, `tm`, `tcc`, `saga`, `discovery`, `config`, `metrics`, `namingserver`,
`integration-tx-api`, `compressor`, `extensions` and `threadpool*` (1193 Java files under `src/main`) matched 248
files. Top of the ranking: `DefaultCoordinator` (25), `MySQLUpdateJoinExecutor` (24, SQL "Condition"s),
`AbstractNettyRemotingClient` (24), `BaseTransactionalExecutor` (23, SQL), `FileTransactionStoreManager` (21),
`ServerOnRequestProcessor` (21), `NamingserverRegistryServiceImpl` (19), `ClusterWatcherManager` (17),
`RaftRegistryServiceImpl` (17), `RedisTransactionStoreManager` (16), `NamingManager` (16), `EtcdConfiguration` (15).
Most of Seata's concurrency is JDK collections and executors around network code (Netty RPC, registries,
configuration centers, session stores). The classes with their own coordination logic that can be built without a
server are in the inventory below.

Chosen, most valuable first:
1. `ConfigurationCache`: every configuration read of client and server goes through it
   (`ConfigurationFactory.java:174`, `:176`); its miss path is a check-then-act against change events from the
   configuration center's thread (category c).
2. `TokenBucketLimiter` + `RateLimiterHandler`: plain fields re-initialised by a configuration listener while every
   TC request reads them (categories a and c); documented as hot-configurable.
3. `ConsistentHashLoadBalance`: a cached hash ring rebuilt under a lock and read without it (category c).

Left out: the brief's hints. `IdWorker` takes one `incrementAndGet` per id, so uniqueness is the atomic's.
`FileLocker` needs the server's session model and has no `synchronized` at the pinned commit.
`MessageFuture` wraps a `CompletableFuture`. The RPC channel managers are nested `ConcurrentHashMap`s of Netty
channels. Also left out: the Netty batching code (timed waits, channels) and everything that needs a registry,
configuration center, database or file store. Reasons per class in the inventory.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| org.apache.seata.config.ConfigurationCache | cache | static ConcurrentHashMap CONFIG_CACHE filled by a load-then-put miss path inside a JDK proxy (method.invoke, then put); change events put the new value; static plain HashSet DATA_ID_CACHED | tests/FindingConfigurationCacheStaleTest.kt (F1) |
| org.apache.seata.server.limit.ratelimit.TokenBucketLimiter + RateLimiterHandler (server) | rate limiter | plain enable flag and plain Bucket field, re-initialised by a configuration change listener while TC request threads read them; bucket4j LockFreeBucket | tests/FindingRateLimiterEnableTest.kt (F2) |
| org.apache.seata.discovery.loadbalance.ConsistentHashLoadBalance | cache, lazy init | volatile wrapper created with double-checked locking; selector and invoker set rebuilt under synchronized in two volatile writes and read without the lock; one SHA-256 MessageDigest per selector | tests/FindingConsistentHashSelectTest.kt (F3) |
| org.apache.seata.common.util.IdWorker | id generator | AtomicLong incrementAndGet on a packed timestamp+sequence; Thread.sleep(5) throttle on the real clock | no: one incrementAndGet per id, so uniqueness is the atomic's; the throttle only sleeps |
| org.apache.seata.common.util.UUIDGenerator | lazy init | static volatile IdWorker, double-checked locking under a ResourceLock | no: correct pattern (volatile field); static state |
| org.apache.seata.core.rpc.netty.AbstractNettyRemotingClient | queue | batch sender: ConcurrentHashMap of LinkedBlockingQueue baskets, ReentrantLock + Condition (at the pinned commit the merge thread parks while every basket is empty; 2.6.0 polls with a 1 ms timed await), volatile isSending flag, ConcurrentHashMap of merge messages | no: the merge thread sends through Netty channels; its park/signal protocol is correct by reading (Notes) |
| org.apache.seata.core.rpc.processor.server.ServerOnRequestProcessor | queue | batch responder: ConcurrentHashMap of LinkedBlockingQueue, volatile isResponding + synchronized wait(timeout)/notifyAll, CompletableFuture on a pool | no: timed Object.wait (GUIDE-RUN3 section 6) and Netty channels |
| org.apache.seata.core.rpc.netty.AbstractNettyRemoting | future, registry | ConcurrentHashMap<Integer, MessageFuture>, PositiveAtomicCounter request ids, ReentrantLock + Condition timed writability wait, scheduled timeout sweep | no: Netty Channel writes and a timed await |
| org.apache.seata.core.protocol.MessageFuture | future | wraps a CompletableFuture | no: delegates to CompletableFuture |
| org.apache.seata.common.thread.PositiveAtomicCounter | counter | AtomicInteger incrementAndGet/getAndIncrement masked to positive | no: one atomic operation |
| org.apache.seata.core.rpc.netty.NettyClientChannelManager | registry, pool | ConcurrentHashMap of per-address lock objects + synchronized acquire, ConcurrentHashMap of channels, commons-pool keyed pool | no: acquiring a channel connects through the Netty bootstrap |
| org.apache.seata.core.rpc.netty.ChannelManager | registry | static nested ConcurrentHashMaps filled with computeIfAbsent, keyed by Netty Channel | no: static state of Netty channels; only ConcurrentHashMap operations |
| org.apache.seata.server.storage.file.lock.FileLocker (server) | lock | static nested ConcurrentHashMaps (resource, table, bucket), putIfAbsent per primary key, release of the acquired keys on conflict | no: needs the server's BranchSession/GlobalSession model and its static LOCK_MAP; no synchronized at b33d3e1 (the brief's hint is out of date) |
| org.apache.seata.server.session.GlobalSession (server) | state machine | volatile status/active, synchronized lazy branch loading (double-checked, publishes the list before filling it), plain HashSet listeners | no: needs the session manager and store (Notes) |
| org.apache.seata.server.coordinator.DefaultCoordinator (server) | scheduler, lazy init | static volatile instance with double-checked locking, scheduled retry executors, ArrayBlockingQueue branch-removal executor | no: needs the session store and the RemotingServer |
| org.apache.seata.server.cluster.manager.ClusterWatcherManager (server) | registry, listeners | static ConcurrentHashMaps of watcher queues; term check-then-put on GROUP_UPDATE_TERM; parallel notification | no: Netty HTTP/1.1 and HTTP/2 contexts (Notes) |
| org.apache.seata.discovery.registry.RegistryService (interface defaults) | registry | static plain HashSet SERVICE_GROUP_NAME with contains-then-add; static ConcurrentHashMap CURRENT_ADDRESS_MAP with computeIfAbsent | no: SERVICE_GROUP_NAME is written but never read in the surveyed modules (Notes); the rest is ConcurrentHashMap |
| org.apache.seata.discovery.loadbalance.RoundRobinLoadBalance | counter | AtomicInteger CAS loop with wrap-around | no: CAS loop correct by reading |
| org.apache.seata.discovery.loadbalance.LeastActiveLoadBalance + org.apache.seata.common.rpc.RpcStatus | counter | static ConcurrentHashMap of RpcStatus with AtomicLong active counts; ThreadLocalRandom tie break | no: statistics read without a consistency promise |
| org.apache.seata.common.loader.EnhancedServiceLoader | registry, lazy init | ConcurrentHashMaps of definitions and instances, synchronized holders, volatile Holder value (double-checked) | no: class-path scanning of META-INF/services; static loader state |
| org.apache.seata.config.ConfigurationFactory | lazy init | static volatile instance with double-checked locking; wraps every configuration in the ConfigurationCache proxy | no: static global; its cache is tested (F1) |
| org.apache.seata.config.FileConfiguration | listeners | synchronized FileListener.addListener, ConcurrentHashMap of listened values, polling loop on an executor | no: file watching thread with a sleep loop; it is a source of F1's change events |
| org.apache.seata.metrics.registry.compact.CompactTimer / CompactSummary | counter | LongAdder/AtomicLong values in a volatile holder swapped on measure() | no: a record racing with measure() can land in the swapped-out holder, a lost sample accepted for statistics (by design) |
| org.apache.seata.rm.datasource.AsyncWorker | queue | LinkedBlockingQueue + scheduled executor + CompletableFuture | no: delegates to a JDK queue; needs a DataSource |
| org.apache.seata.saga.engine.pcext.utils.LoopContextHolder | counter, state machine | AtomicInteger counters and volatile flags | no: each counter is atomic; saga engine context |
| org.apache.seata.common.lock.ResourceLock | lock | ReentrantLock subclass that is AutoCloseable | no: delegates to ReentrantLock |
| org.apache.seata.common.metadata.Metadata | registry | nested ConcurrentHashMaps with computeIfAbsent | no: ConcurrentHashMap only |
| org.apache.seata.core.event.GuavaEventBus | event bus | static concurrent subscriber set, Guava AsyncEventBus on a ThreadPoolExecutor with an ArrayBlockingQueue | no: delegates to Guava's EventBus |
| Registry and configuration-center clients (discovery-nacos/zk/etcd3/redis/raft/namingserver, config-nacos/etcd3/apollo/consul/zk) | registry, listeners | ConcurrentHashMap listener maps, volatile terms and flags, executors | no: need their servers' clients |
| org.apache.seata.server.storage.file.store.FileTransactionStoreManager (server) | other | ReentrantLock around session writes, static AtomicLong counters, volatile flags, flush executor | no: file I/O |

## Results
Custom scenarios only (one scenario, 1000 invocations each; 5000 for the first version's `classicLoops`). Checker timeout 120 s. Each `hunt-run-class` call runs
jmm, then sc if jmm did not pass, then classic if sc did not pass. The `hunt-run` calls ran single methods (Notes).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingConfigurationCacheStaleTest | org.apache.seata.config.ConfigurationCache | init setUp; get ‖ change; post get | FAIL (18 s) | FAIL (29 s) | FAIL (30 s) | BUG-SC (F1) |
| FindingRateLimiterEnableTest | org.apache.seata.server.limit.ratelimit.TokenBucketLimiter (+ RateLimiterHandler) | init setUp; enable ‖ begin; post begin | FAIL (13 s) | FAIL (19 s) | FAIL (22 s) | BUG-SC (F2) |
| FindingConsistentHashSelectTest (final: two-server lists, loop heuristics raised) | org.apache.seata.discovery.loadbalance.ConsistentHashLoadBalance | init setUp, selectA; selectB ‖ selectA; post selectA | FAIL (31 s) | FAIL: false "execution has hung" (85 s, G1) | TIMEOUT (L26) | BUG-SC (F3) |
| FindingConsistentHashSelectTest (first version: one-server lists, `out/logs/singleton-lists/`) | same | same | PASS with default heuristics (64 s; 1000 invocations, 0 of 1 exhausted: G2); `classicLoops` FAIL (17 s) | FAIL: invalid results, then checker crash (75 s, G1) | FAIL (82 s) | BUG-SC (F3) |
| ScLockCopyTest (`tests/ToolGapScLockCoherenceNpeTest.kt`) | Kotlin copy of the locking structure, ring keyed by `String.hashCode` | as the first version | not run | FAIL: invalid results, no errors (32 s) | not run | probe for G1 |
| ScLockDigestTest (same file) | the copy with one SHA-256 `MessageDigest` per ring | as the first version | not run | FAIL: checker crash, NPE in `CoherenceOrder` (46 s) | not run | TOOL-GAP (G1) |
| ScLockDigestPairTest (same file) | the copy with a `MessageDigest`, two-server lists | as the final version | not run | FAIL: false hang + NPE in `ExecutionImpl.add` (78 s) | not run | TOOL-GAP (G1) |

No log of these runs has a `VerifyError`, "Failed to retransform" or replay error except the G1 runs.

## Findings

### F1. ConfigurationCache loses a configuration change that arrives while another thread loads the same key, and keeps serving the old value until the key changes again — BUG-SC
- Test: `tests/FindingConfigurationCacheStaleTest.kt`, run with
  `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` (the proxy calls the configuration through
  `Method.invoke`; GUIDE-RUN3 §6, reflection inflation); logs `out/logs/FindingConfigurationCacheStaleTest.{classic,sc,jmm}.log`.
- Scenario and observed results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | setUp(): void | |
  | get(): v1 | change(): void |
  | get(): **v1** | |

  Sequentially the final `get()` returns `v2` whatever the order: `change()` replaces the source value and then
  stores `v2` in the cache.
- Explanation: on a miss the proxy's handler (`ConfigurationCache.java:79-99`) registers the cache as the key's
  listener (line 90), reads the value from the configuration (`method.invoke`, line 92) and stores it
  (`CONFIG_CACHE.put`, line 96). A change event (`onProcessEvent` → `onChangeEvent`, lines 48-72) stores the new
  value with its own `put` (line 60 or 64). Classic trace: T1 reads `v1` at line 92. T2's whole `change()` runs, and
  its `put` at line 60 inserts `v2` (the switch is inside T1's `ConcurrentHashMap.putVal`, before it reads the
  bin). Then T1's `put` replaces `v2` with `v1`. The configuration sends an event only when the value changes
  (`FileConfiguration.java:402-404`), so nothing corrects the cache. The miss path runs on the first read of a key and
  again whenever a caller passes a default value different from the last one (lines 87-88). All accesses are
  `ConcurrentHashMap` operations: a plain interleaving.
  The fake configuration (`FakeConfiguration` in the test) is a minimal `AbstractConfiguration` that returns its
  current value. `change()` updates it, then delivers the event, the way `FileConfiguration`'s listener does
  (lines 399-410).
- Contract: no documentation sentence found (the configuration reference marks only the `ratelimit.*` keys as
  "support hot configuration"). The code and the upstream tests define the behaviour. The cache subscribes to every
  key it loads in order to store each new value (lines 89-90, 55-72). `ConfigurationCacheTests.java:56-60` asserts
  that `getConfig` returns the value of the last change event (`assertEquals("1", test)`).
  `ConcurrentConfigurationTest.java:44-59` reads through the proxy from 10 threads.
- Hardware: not applicable (interleaving bug).
- Upstream: not found. Issue #5360 is about `removeConfigListener`. PR #6420 refactored the cache. The miss path
  at the pinned commit is the one described.
- Confidence: medium. The race is certain: all three checkers, a short classic trace, the library's own code. Two
  things lower it: there is no documented contract, and the window needs a load (first read, or a read with a new
  default value) to overlap a change of the same key.

### F2. Switching server.ratelimit.enable on at run time makes concurrent GlobalBegin requests fail with a NullPointerException in TokenBucketLimiter.canPass — BUG-SC
- Test: `tests/FindingRateLimiterEnableTest.kt`; logs `out/logs/FindingRateLimiterEnableTest.{classic,sc,jmm}.log`.
- Scenario and observed results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | setUp(): void | |
  | enable(): void | begin(): **NullPointerException** |
  | begin(): Success | |

  `NullPointerException: Cannot invoke "io.github.bucket4j.Bucket.tryConsume(long)" because "<local8>" is null` at
  `TokenBucketLimiter.canPass(TokenBucketLimiter.java:106)` ← `RateLimiterHandler.handle(RateLimiterHandler.java:79)`.
  Sequentially `begin()` returns `Success` in both orders.
- Explanation: the server creates the limiter with its no-argument constructor and calls `init()`
  (`EnhancedServiceLoader.java:726-731`, seata-common 2.6.0). With the default `server.ratelimit.enable = false`
  (`DefaultValues.java:618` at the pinned commit), `init()` does not build the bucket (`TokenBucketLimiter.java:94-95`),
  so `bucket` is `null`. A change of the key to `true` reaches `RateLimiterHandler.onChangeEvent`
  (`RateLimiterHandler.java:106-121`, registered at lines 66-69). Its `reInit` sets the plain `enable = true`
  (`TokenBucketLimiter.java:111`) and stores the new bucket only at the end of `initBucket` (line 150). Every TC
  request goes through `RateLimiterHandler.handle` (`DefaultCoordinator.onRequest` → `LimitRequestDecorator`, upstream
  `DefaultCoordinator.java:808-817`). A request that reads `isEnable()` = `true` at line 74 before line 150 calls
  `bucket.tryConsume(1)` on `null`. Classic trace: the switch happens inside `bucket.addTokens` (line 148). The NPE
  leaves the coordinator. The dispatcher only logs it (`AbstractNettyRemoting.java:314-318`, seata-core 2.6.0) and
  sends no response (`ServerOnRequestProcessor.java:216-217`), so the client's GlobalBegin times out.
  `enable` and `bucket` are plain fields with no happens-before between listener and request threads. Under the JMM
  a request can therefore see the new flag without the bucket even after `reInit` has returned. This JMM aspect is
  subsumed: the SC interleaving already fails.
  Test set-up: the handler is built with its public constructor around `new TokenBucketLimiter()` without `init()`.
  This is the state `init()` leaves with the switch off, and it avoids the global `ConfigurationFactory`. `setUp()`
  gives the handler's settings 100 tokens through three change events (the limiter is still disabled, so `reInit`
  only stores the numbers).
- Contract: Seata configuration reference (`apache/incubator-seata-website@a0d2af8e`,
  `i18n/en/docusaurus-plugin-content-docs/current/user/configurations.md:246`), `ratelimit.enable`: "Default is false
  (support hot configuration)".
- Hardware: not applicable (interleaving bug).
- Upstream: not found. The feature came with PRs #4053 and #6756. No report of a `NullPointerException` in
  `canPass` was found.
- Confidence: high. All three checkers. The window covers the bucket's construction, including bucket4j's
  `addTokens`, and every GlobalBegin of the server crosses `canPass` once the flag is on.

### F3. ConsistentHashLoadBalance.select returns a server that is not in the caller's list while another thread selects from a changed server list — BUG-SC
- Test: `tests/FindingConsistentHashSelectTest.kt`; logs `out/logs/FindingConsistentHashSelectTest.{classic,sc,jmm}.log`
  (final version) and `out/logs/singleton-lists/` (first version, one-server lists).
- Scenario and observed results (classic, final version; xid `10.0.0.1:8091:9`, `a` = {10.0.0.1:8091, 10.0.0.2:8091},
  `b` = {10.0.0.1:8091, 10.0.0.3:8091}):

  | Thread 1 | Thread 2 |
  |---|---|
  | setUp(): void | |
  | selectA(): 10.0.0.1:8091 | |
  | selectB(): 10.0.0.3:8091 | selectA(): **10.0.0.3:8091** |
  | selectA(): 10.0.0.1:8091 | |

  `selectA()` must return a server of `a`. For this xid the ring of `a` gives 10.0.0.1:8091 (the init and post
  `selectA()` calls return it), and the ring of `b` gives 10.0.0.3:8091.
  First version, jmm: `selectB(): 10.0.0.2:8091 ‖ selectA(): 10.0.0.2:8091` with `a` = {10.0.0.1}, `b` = {10.0.0.2}.
- Explanation: `ConsistentHashSelectorWrapper.getSelector` (`ConsistentHashLoadBalance.java:81-91`) compares the
  caller's list with the volatile `invokers` set without the lock (`equals`, lines 93-103) and then returns the
  volatile `selector` (line 90). A thread with another list rebuilds both under `synchronized (this)`, `selector`
  first (line 85) and `invokers` second (line 86). There are two windows. In the classic trace (one context switch),
  T2's `equals(a)` passes against the old set {1, 2}, the whole `selectB` runs, and T2 then reads the ring of `b`. In
  the first version's jmm trace, T2 reads the old `invokers` and the new `selector` written at line 85, a reader
  between lines 85 and 86. The balancer is a singleton (`LoadLevel.java:50`, `LoadBalanceFactory.java:53-55`). The
  client calls it with the alive list it has just looked up (`AbstractNettyRemotingClient.java:293-299`) whenever
  the list has more than one server (`doSelect`, lines 309-314), and sends the request to the result (line 162).
  While the membership changes, threads hold different lists, so a request can go to a server outside its own list,
  for example one that has just left. Only volatile accesses are involved: a plain interleaving.
- Contract: `LoadBalance.java:29-38`: "Select t. @param invokers the invokers … @return the t", i.e. one of
  `invokers`. Upstream `LoadBalanceTest.java:132-136` changes the list between calls and expects a new ring.
  `LoadBalanceTest.java:188-189` counts every result in a map keyed by the given addresses.
- Hardware: not applicable (interleaving bug).
- Upstream: not found (the cached wrapper came with PR #7072).
- Confidence: high for the race (classic trace on the library's code, plus a jmm trace of the second window). Medium
  for its reach: `ConsistentHashLoadBalance` is not the default (`DEFAULT_LOAD_BALANCE = "XID"`, `DefaultValues.java:358`),
  and the race needs a membership change while requests are sent.
- Checker notes: the classic checker passes this test with its default loop heuristics (G2). The final version sets
  `loopIterationsBeforeThreadSwitch = 200`, `loopBound = 300` for all checkers. With two-server lists jmm does not
  finish in 120 s (L26), and sc reports a false hang (G1).

## Tool gaps and limitations met
- **G1. The experimental checker under SC fails on `ConsistentHashLoadBalance`'s monitors when the analysed code
  runs `MessageDigest`** (new; `tests/ToolGapScLockCoherenceNpeTest.kt`). Symptoms:
  - One-server lists: the first version's `sc` run reports the invalid result. It then logs
    `NullPointerException` at `CoherenceOrder$Entry.position(CoherenceOrder.kt:87)`, reached from
    `EventStructure.canAppendLockResponse` when a thread enters `getSelector`'s `synchronized` block. The same NPE
    comes again in the trace collection (`Strategy.kt:198/203`), then replay errors and 89,629 identical
    `Check failed.` entries at the monitor exit (149 MB log, trimmed; Notes).
  - Two-server lists (final version): "The execution has hung" at the `monitorenter` of line 83. Thread 1 has
    finished, so the monitor is free; thread 2 is inside Lincheck's `Injections.lock` (`HashMap.hash`).

  The Kotlin copy of the locking structure separates the cause. Keyed by `String.hashCode` (`ScLockCopyTest`),
  `sc` reports the invalid result cleanly. With one SHA-256 `MessageDigest` per ring, like the library's
  `SHA256Hash`, it fails: `ScLockDigestTest` crashes with the `CoherenceOrder` NPE, and `ScLockDigestPairTest`
  (two-server lists) hangs falsely after an NPE in `ExecutionImpl.add(Execution.kt:198)` from `addThreadStartEvent`.
  `java.security` is not instrumented, so the digest's internals (provider lookup, allocations) run outside the
  checker. That may be what breaks the monitor bookkeeping (cf. L15/L16). The hang looks like apollo's G1 (open part
  of L26). Effect: crash / false hang; `jmm` was not affected in the one-server version.
- **G2. The classic checker passes `FindingConsistentHashSelectTest` with its default loop heuristics** (known, open
  part of L24 (b), GUIDE-RUN3 §6). The first version: PASS, 1000 invocations, 0 of 1 scenarios exhausted. The ring's
  constructor runs a loop of exactly `VIRTUAL_NODES_NUM` = 10 iterations (`ConsistentHashLoadBalance.java:112-116`).
  The forced switch at the 10th iteration always pauses the rebuilding thread before line 85. The same scenario with
  `loopIterationsBeforeThreadSwitch = 200`, `loopBound = 300` fails in 17 s
  (`out/logs/singleton-lists/FindingConsistentHashSelectTest.classicLoops.log`).
- **L26 (lock-heavy code slow under the experimental checker)**: `jmm` on the final `FindingConsistentHashSelectTest`
  times out at 120 s. The one-server version failed in 82 s; the two-server ring doubles the work under the monitor.

## Notes
- Stub: `java-src/org/apache/seata/server/metrics/MetricsPublisher.java` replaces the server's `MetricsPublisher`,
  which pulls in the session model and the event bus. `RateLimiterHandler.handle` calls it only when it rejects a
  request (line 85). The test's bucket has 100 tokens, so no request is rejected and the stub is never reached.
- `tests/resources/registry.conf` (`config.type = file`, no `file.conf`) lets `ConfigurationFactory`'s static
  initialiser run. `ConsistentHashLoadBalance` reads `VIRTUAL_NODES_NUM` through it (default 10, `DefaultValues.java:362`).
  The companion objects load the classes before the checker starts.
- F1's test needs `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` (`jvm_args` in `findings.json`).
- The static `DATA_ID_CACHED` set of `ConfigurationCache` keeps the test key from the warm-up, so the handler does not
  call `addConfigListener` during the run. `setUp()` clears `CONFIG_CACHE` with the library's `clear()`, as the
  upstream tests do.
- `FindingConsistentHashSelectTest` was first written with one-server lists. The client never calls the balancer for
  a list of one server (`AbstractNettyRemotingClient.java:311-314`), so the final version uses two-server lists. The
  first version's logs are kept in `out/logs/singleton-lists/` as evidence for G1 and G2. Its `sc` log was 149 MB,
  almost all copies of one `Check failed.` entry. Lines 443-1613728 were removed, and a `[HUNT TRIM]` marker says so.
- The three `hunt-run` calls (`classicLoops`, `ScLockCopyTest.sc`, `ScLockDigestTest.sc`) were given 300 s and 150 s
  instead of the 120 s checker timeout. They finished in 17 s, 32 s and 46 s, so the results are the same as with
  120 s. The `ScLockDigestPairTest` run's jmm/classic logs only said "No tests found" (the class has only `sc`) and
  were deleted.
- Observations from reading, not tested:
  - `ConfigurationCache.DATA_ID_CACHED` is a plain static `HashSet` that reader threads mutate (line 89).
  - The ring's `MessageDigest` is shared by concurrent `select` calls on one ring (`SHA256Hash.hash`,
    `ConsistentHashLoadBalance.java:138-148`): `reset`/`update`/`digest` from two threads can give a wrong hash.
    Lincheck cannot see it, because `java.security` is not instrumented.
  - `RegistryService.SERVICE_GROUP_NAME` is a plain `HashSet` with contains-then-add (`RegistryService.java:142-143`),
    written from any thread and never read in the surveyed modules.
  - The server's `ClusterWatcherManager` checks a group's term and then puts the new one (`ClusterWatcherManager.java:144-154`)
    without atomicity, so two events can both pass the check.
  - `GlobalSession.loadBranchs` publishes the empty list before filling it (`GlobalSession.java:348-357`). A
    lazily loaded session is handled by the one retry thread that loaded it.
  - `CompactTimer.measure` swaps the holder (lines 104-105): a concurrent record can be lost, which is accepted for
    statistics.
  - The merge thread of `AbstractNettyRemotingClient` parks with an untimed `await` while every basket is empty
    (pinned commit, `AbstractNettyRemotingClient.java:594-597`), and a producer signals only when `isSending` is
    `false` (line 189). No wake-up is lost: a producer offers its message before it reads the flag, and the thread
    resets the flag (line 646) before it re-checks the baskets under the lock, all through volatile or locked
    accesses. In 2.6.0 the thread instead polls with a 1 ms timed `await` (lines 587-590 there).
