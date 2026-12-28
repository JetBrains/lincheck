# binarywang/WxJava — com.github.binarywang:weixin-java-{common,mp,cp,open}:4.8.7.B

4.8.7.B is the newest release on Maven Central (`maven-metadata.xml`: latest = release = 4.8.7.B, 2026-12-06). Its
sources jars are byte-identical to the pinned commit `d9bd1bc136142641d1bdedb91f1e186c974375a9` (":bookmark: 发布
4.8.7.B 测试版本", head of `develop` when cloned) for every file quoted below (checked with `cmp` against a sparse
clone). JDK 17. Tested from the Maven artifacts only; the upstream clone served the survey of the modules that were
not fetched (pay, miniapp, channel, store, qidian, starters) and was deleted afterwards.

Budget: **8 `hunt-*` calls** of 18: 2 fetches, 1 compile, 4 `hunt-run-class`, 1 `hunt-run` (`classic` of F4).
No jcstress run (the only relaxed-memory candidate is message passing, not store buffering); herd7 for F4.

## Scope
WxJava is the WeChat SDK (Official Account `mp`, WeChat Work `cp`, Mini Program `miniapp`, Open Platform `open`, Pay,
Channels, Store, Qidian, plus Spring Boot starters and Solon plugins): 4,476 production Java files at the commit. The
survey grep of `GUIDE-RUN3.md` §2 over all of them, followed by a read of every file with more than two hits, found
**no relaxed atomics** (`lazySet`, `VarHandle`, `Unsafe`, field updaters) and no lock-free structure. Coordination is
`volatile` fields, `synchronized`, `ReentrantLock` and `ConcurrentHashMap`, concentrated in one recurring pattern —
the **access-token cache**: every service checks the cached token's expiry, takes a lock, fetches a token over HTTP
and stores it in a config object — and in the message routers' session store. Most other hits are false (`notify`
in WeChat Pay "notify" beans, `Condition` in bean names) or delegate to a JDK collection.

The four structures tested, at the class level, each with one custom scenario aimed at the suspected interleaving;
every test builds the **library's own service class** and replaces only the network: the HTTP client through the
library's `ApacheHttpClientBuilder` hook of the config object, or the `WxOpenService` transport.

- `me.chanjar.weixin.mp.api.impl.WxMpServiceImpl` / `BaseWxMpServiceImpl.getAccessToken` with `WxMpDefaultConfigImpl`
  (mp) — own lock-based refresh with a documented thread-safety contract (categories b, c, d). The brief's hint.
- `me.chanjar.weixin.cp.api.impl.WxCpServiceApacheHttpClientImpl.getAccessToken` with `WxCpDefaultConfigImpl` (cp) —
  the same refresh written with `synchronized`, the one the cp-multi starter builds for `HTTP_CLIENT`.
- `me.chanjar.weixin.common.session.StandardSessionManager` (common) — the per-user session store every message
  router hands to its handlers: find-then-create on a `ConcurrentHashMap` (category c, d).
- `me.chanjar.weixin.open.api.impl.WxOpenComponentServiceImpl.getComponentAccessToken` with the default
  `WxOpenInMemoryConfigStorage` (open) — the token cache whose token and expiry are **plain fields** read without a
  lock (category a/2 of `GUIDE.md` §3a): the only relaxed-memory candidate of the repository.

Left out (details in the inventory): the same token refresh in the other modules (correct by reading, or identical to
F1/F2), everything that needs Redis, a native SDK, real certificates or thread pools, and the brief's
`WxMessageInMemoryDuplicateChecker`, which only calls `ConcurrentHashMap.putIfAbsent` and starts a cleaner thread.
No copy of a library tested by the earlier runs (JCTools, Agrona, Disruptor, ConcurrentLinkedHashMap) is in the
repository. `StandardSession`/`StandardSessionManager` derive from Tomcat's session classes; the earlier Tomcat
findings (`StringCache`, `BaseModelMBean`, `LimitLatch`) concern other classes.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `me.chanjar.weixin.mp.api.impl.BaseWxMpServiceImpl` (`getAccessToken`) | lazy init (token cache) | expiry check, then `ReentrantLock.tryLock(100 ms)` loop; no check after the lock (lines 260-293) | `tests/FindingMpAccessTokenDoubleRefreshTest.kt` (F1) |
| `me.chanjar.weixin.mp.config.impl.WxMpDefaultConfigImpl` | other (token holder) | `volatile` token/expiry fields, `synchronized` update, one `ReentrantLock` per token kind | through F1 |
| `me.chanjar.weixin.mp.api.impl.BaseWxMpServiceImpl` (`getTicket`) | lazy init (ticket cache) | expiry check, `lock()`, check again, fetch (lines 202-226) | no: correct double-checked refresh by reading |
| `me.chanjar.weixin.mp.api.impl.BaseWxMpServiceImpl` (`configStorageMap`, `switchover`, `addConfigStorage`) | registry (accounts) | plain `HashMap` written under `synchronized (this)`, read without a lock; static `ThreadLocal` holder `WxMpConfigStorageHolder` | no: over the budget; a `HashMap` read racing a `put` sees a `Node` built by a constructor that writes final fields (addendum B1: not observable on HotSpot) |
| `me.chanjar.weixin.cp.api.impl.WxCpServiceApacheHttpClientImpl` (`getAccessToken`) | lazy init (token cache) | expiry check, then `synchronized (globalAccessTokenRefreshLock)` with no check inside (lines 47-76) | `tests/FindingCpAccessTokenDoubleRefreshTest.kt` (F2) |
| `me.chanjar.weixin.cp.api.impl.WxCpServiceOkHttpImpl` / `WxCpServiceJoddHttpImpl` / `WxCpServiceHttpComponentsImpl` (`getAccessToken`) | lazy init | the same code as F2 | no: identical to F2 by reading (OkHttp, Jodd, HttpClient 5 not fetched) |
| `me.chanjar.weixin.cp.tp.service.impl.WxCpTpServiceApacheHttpClientImpl` / `WxCpTpServiceJoddHttpImpl` (`getSuiteAccessToken`) | lazy init | `synchronized` with no check inside (lines 49-82, 44-87) | no: the same shape as F2 by reading |
| `me.chanjar.weixin.cp.api.impl.WxCpServiceImpl` (all tokens) | lazy init | `lock()`, check again ("拿到锁之后，再次判断…避免重刷", line 44) | no: correct by reading; the default cp service |
| `me.chanjar.weixin.cp.api.impl.BaseWxCpServiceImpl` (`getJsapiTicket`, `getAgentJsapiTicket`, `executeInternal`) | lazy init | `synchronized` + check inside; on error 40001/40014/42001 the token is expired with no lock and no comparison (lines 407-409) | no: tickets correct by reading; the unconditional expiry (it can expire another thread's fresh token, cf. upstream #1300) is over the budget |
| `me.chanjar.weixin.cp.config.impl.WxCpDefaultConfigImpl` | other (token holder) | `volatile` fields, `synchronized` update | through F2 |
| `cn.binarywang.wx.miniapp.api.impl.BaseWxMaServiceImpl` (`getAccessToken`) | lazy init | `tryLock(100 ms)`, then the check (lines 269-270) | no: correct by reading; the order F1 had before commit `8cf85933f0` |
| `BaseWxChannelServiceImpl`, `BaseWxStoreServiceImpl`, `WxQidianService*Impl` (`getAccessToken`) | lazy init | `tryLock(100 ms)`, then the check | no: correct by reading |
| `me.chanjar.weixin.open.api.impl.WxOpenComponentServiceImpl` (`getComponentAccessToken`) | lazy init | unlocked fast path over the storage's fields; `ReentrantLock` + check again for the refresh (lines 171-194) | `tests/FindingOpenComponentTokenStaleTest.kt` (F4) |
| `me.chanjar.weixin.open.api.impl.WxOpenInMemoryConfigStorage` (component token) | other (token holder) | **plain** `componentAccessToken` / `componentExpiresTime` written under the component lock, read without it (lines 35-36, 88, 132-135) | through F4 |
| `me.chanjar.weixin.open.api.impl.WxOpenInMemoryConfigStorage` (per-app tokens) | cache | `ConcurrentHashMap` of mutable `Token` objects with plain fields, published before they are filled (`updateToken`, lines 170-181) | no: the same message-passing shape as F4 by reading (refresh of an existing `Token`: lines 177-179 against 157-160) |
| `me.chanjar.weixin.open.api.impl.WxOpenInMemoryConfigStorage` (`getComponentAccessTokenLock`) | lazy init | double-checked locking on a plain field; the lock comes from `ConcurrentHashMap.computeIfAbsent` (lines 102-114) | no: `ReentrantLock.sync` is final; a second read returning `null` needs read-read incoherence (SPEC-ONLY); created before the threads in F4 |
| `me.chanjar.weixin.open.api.impl.WxOpenComponentServiceImpl` (`getWxMpServiceByAppid` …) | registry | static `ConcurrentHashMap` + `synchronized` double check | no: correct by reading; static state |
| `me.chanjar.weixin.common.session.StandardSessionManager` | registry (sessions) | `ConcurrentHashMap` find, then create and `put` (lines 84-112, 202); `AtomicBoolean` cleaner start; plain counters | `tests/FindingSessionDoubleCreateTest.kt` (F3) |
| `me.chanjar.weixin.common.session.StandardSession` | state machine | `volatile` `isValid`/`expiring`, `AtomicInteger` access count, `synchronized` double-checked `expire()`, lazily created facade in a plain field | no: `expire()` is a correct volatile double check; a duplicate facade is a stateless wrapper |
| `me.chanjar.weixin.common.api.WxMessageInMemoryDuplicateChecker` / `…Singleton` | cache (message ids) | `ConcurrentHashMap.putIfAbsent`; own cleaner thread / static scheduler, wall clock | no: delegates to `putIfAbsent`; threads and static state |
| `me.chanjar.weixin.mp.api.WxMpMessageRouter` (and the cp, miniapp, channel, store routers) | scheduler | 100-thread `ThreadPoolExecutor`, futures, duplicate checker, session manager | no: thread pool; its session store is F3 |
| `me.chanjar.weixin.common.util.http.apache.DefaultApacheHttpClientBuilder` | lazy init | `AtomicBoolean` + `synchronized prepare()`; idle-connection monitor thread with a `volatile` flag | no: starts a thread, real connection manager |
| `me.chanjar.weixin.common.util.RandomUtils`, `WxCryptUtil`, `fs.FileUtils` | lazy init | static `volatile` field + `synchronized` double check | no: correct by reading; static |
| `com.github.binarywang.wxpay.service.impl.BaseWxPayServiceImpl` | registry (merchant configs) | `ConcurrentHashMap` + `synchronized` add/remove/switch + static `ThreadLocal` holder | no: delegates to the map; static `ThreadLocal` |
| `com.github.binarywang.wxpay.v3.auth.AutoUpdateCertificatesVerifier` | scheduler (certificate refresh) | `volatile Instant`, `ReentrantLock.tryLock`, plain `verifier` field replaced by the refresher and read twice by `verify` | no: `Instant.now()` is not intercepted (breaks `sc`/`jmm` replay), needs certificates and HTTP; the plain field is unsafe publication of a constructor-built object (SPEC-ONLY shape) |
| `me.chanjar.weixin.cp.api.impl.WxCpMsgAuditServiceImpl` | pool (SDK handles) | `ConcurrentHashMap.newKeySet` of native SDK handles | no: native `Finance` library |
| Redis-backed configs and locks (`WxMpRedisConfigImpl`, `WxCpRedisConfigImpl`, `AbstractWxMaRedisConfig`, `RedisTemplateSimpleDistributedLock`, `JedisDistributedLock`, …) | lock | Redis `SET NX` / Redisson locks | no: need a Redis server |

## Results
Every test is one custom scenario, 2,000 invocations, loop bounds raised to 300 (JDK formatting and Gson loops),
checker timeout 120 s. Each row is one `hunt-run-class` call (`jmm`, then `sc` if `jmm` did not pass, then `classic`
if `sc` did not pass) unless said otherwise.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingMpAccessTokenDoubleRefreshTest | me.chanjar.weixin.mp.api.impl.BaseWxMpServiceImpl (via WxMpServiceImpl + WxMpDefaultConfigImpl) | getAccessToken() ‖ getAccessToken(); post fetches() | FAIL (33 s) | FAIL (105 s) | TIMEOUT (120 s) | BUG-SC (F1) |
| FindingCpAccessTokenDoubleRefreshTest | me.chanjar.weixin.cp.api.impl.WxCpServiceApacheHttpClientImpl (+ WxCpDefaultConfigImpl) | getAccessToken() ‖ getAccessToken(); post fetches() | FAIL (23 s) | FAIL (101 s) | FAIL (96 s) | BUG-SC (F2) |
| FindingSessionDoubleCreateTest | me.chanjar.weixin.common.session.StandardSessionManager | rememberA() ‖ rememberB(); post attributes() | FAIL (17 s) | TIMEOUT (120 s) | TIMEOUT (120 s) | BUG-SC (F3) |
| FindingOpenComponentTokenStaleTest | me.chanjar.weixin.open.api.impl.WxOpenComponentServiceImpl (+ WxOpenInMemoryConfigStorage) | componentToken() ‖ componentToken() | PASS (91 s, 2,000 invocations; separate `hunt-run`) | PASS (57 s, exhausted after 5 executions) | FAIL (55 s) | BUG-JMM-WEAK (F4) |

## Findings

### F1. `WxMpService.getAccessToken`: a thread that waited for the refresh lock refreshes the token a second time — BUG-SC
- Test: `tests/FindingMpAccessTokenDoubleRefreshTest.kt`; logs: `out/logs/FindingMpAccessTokenDoubleRefreshTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (`classic`; `sc` the same with the threads swapped):
  ```
  | getAccessToken(): mp-2 | getAccessToken(): mp-1 |
  | fetches(): 2           |                        |
  ```
  A fresh `WxMpServiceImpl` with the default `WxMpDefaultConfigImpl` (no token yet); the fake HTTP client answers the
  n-th token request with `mp-n`. Sequentially the second call finds `mp-1` in the cache: both return `mp-1`, one
  request.
- Explanation: `getAccessToken` (`BaseWxMpServiceImpl.java:260-293`) checks the expiry (line 261), then loops: check
  the expiry (line 270), `tryLock(100, MILLISECONDS)` (line 273); once the lock is held it leaves the loop and fetches
  (line 283) — it never checks the cache after acquiring the lock. In the classic trace thread 2 holds the lock and is
  fetching `mp-1`; thread 1 checks the expiry twice (still expired) and waits in `tryLock`; thread 2 stores `mp-1`
  (`extractAccessToken`, line 530 → `WxMpDefaultConfigImpl.java:91-94`) and unlocks (line 290); thread 1 acquires the
  lock and fetches `mp-2`. This is the common case, not a narrow window: every thread that arrives while the first one
  waits for WeChat queues in `tryLock` and then refreshes in turn. All config fields are `volatile` (lines 33, 35), so
  no relaxed memory is involved.
- Contract: `WxMpService.java:79-81`: "获取access_token，本方法线程安全. 且在多线程同时刷新时只刷新一次，避免超出2000次/日的调用次数上限"
  ("thread-safe; when several threads refresh at the same time it refreshes only once, to stay below the limit of
  2000 calls per day").
- Hardware: not needed (an interleaving).
- Upstream: a **regression**. Upstream commit `8cf85933f0` (2024-03-13, ":art: 调整加锁与获取缓存的顺序", first in tag
  `v4.7.0`) moved the check from after `tryLock` to before it. The double refresh was reported for this method in
  issue #1293 (2019, "刷新accessToken时的同步问题探讨", with a test showing 10 refreshes for 10 threads and the check
  after the lock as the fix) and for the Mini Program in #1554 (2020, "lock之后，里面没有再去获取下token，导致后续阻塞的线程又刷了",
  answered "3.7.9.B版本已优化"). The Mini Program, Channels, Store, Open (`getAuthorizerAccessToken`) and Qidian
  services still use the old order (e.g. `BaseWxMaServiceImpl.java:269-270` at the commit). Unchanged on `develop`
  (`d9bd1bc`). No open issue found.
- Confidence: high. All checkers that finished agree; the classic trace follows the source lines; the contract is
  explicit.

### F2. `WxCpServiceApacheHttpClientImpl.getAccessToken`: every thread that saw the token expired requests a new one — BUG-SC
- Test: `tests/FindingCpAccessTokenDoubleRefreshTest.kt`; logs: `out/logs/FindingCpAccessTokenDoubleRefreshTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`classic`; `sc` and `jmm` the same with the threads swapped):
  ```
  | getAccessToken(): cp-2 | getAccessToken(): cp-1 |
  | fetches(): 2           |                        |
  ```
- Explanation: `getAccessToken` (`WxCpServiceApacheHttpClientImpl.java:47-76`) checks the expiry outside
  `synchronized (this.globalAccessTokenRefreshLock)` (line 48) and nothing inside the block (lines 52-74) looks at the
  cache. Classic trace: thread 2 checks (line 48), enters the monitor (line 52) and executes the request (line 63);
  thread 1 checks (still expired) and blocks on the monitor; thread 2 stores `cp-1` (line 70) and returns it (line 75);
  thread 1 enters and requests `cp-2`. The same file's `getContactAccessToken` checks again after its lock with the
  comment "拿到锁之后，再次判断一下最新的token是否过期，避免重刷" (line 87), and so does the default `WxCpServiceImpl.getAccessToken`
  (line 44). `WxCpServiceOkHttpImpl`, `WxCpServiceJoddHttpImpl` and `WxCpServiceHttpComponentsImpl` have the same
  `getAccessToken` (by reading); `WxCpTpServiceApacheHttpClientImpl.getSuiteAccessToken` (lines 49-82) and the Jodd
  variant have the same shape. The cp-multi Spring Boot starter builds these classes for `OK_HTTP`, `JODD_HTTP` and
  `HTTP_CLIENT` (`AbstractWxCpConfiguration.java:97-106` of the starter at the commit).
- Contract: `WxCpService.java:47-48`: "获取access_token，本方法线程安全 且在多线程同时刷新时只刷新一次，避免超出2000次/日的调用次数上限".
- Hardware: not needed (an interleaving).
- Upstream: not found (issue search for the class and for duplicate refreshes in cp); unchanged on `develop`.
- Confidence: high.

### F3. `StandardSessionManager.getSession`: two handlers of one user create two sessions, and one session's attributes are lost — BUG-SC
- Test: `tests/FindingSessionDoubleCreateTest.kt`; logs: `out/logs/FindingSessionDoubleCreateTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (`classic`):
  ```
  | rememberA(): void | rememberB(): void |
  | attributes(): [b] |                   |
  ```
  `rememberX` is `manager.getSession("oUser-openid").setAttribute("x", "1")`, what a message handler does with the
  manager it receives; `attributes()` lists the names in `getSession(id, false)`. Sequentially the result is `[a, b]`.
- Explanation: `getSession` (`StandardSessionManager.java:84-112`) looks the id up (line 90, `ConcurrentHashMap.get` at
  line 132) and, if absent, creates a session (line 104) whose `setId` (line 157) calls `manager.add`
  (`StandardSession.java:296`), which stores it with a plain `put` (`StandardSessionManager.java:202`) that replaces
  any session stored in between. Classic trace: thread 2 finds no session and creates S1; thread 1 finds no session,
  creates and stores S2 and puts `a` into it; thread 2's `put` replaces S2 with S1 and puts `b` into S1. The test marks
  the cleaner thread as started (reflection on `backgroundProcessStarted`, `tests/WxFakes.kt`) so that `add` starts no
  daemon thread; that thread only counts invalid sessions (lines 226-256) and never touches `sessions`.
- Contract: `WxSessionManager.java:9`: "获取某个sessionId对应的session,如果sessionId没有对应的session，则新建一个并返回"
  ("gets the session of the sessionId; if it has none, creates one and returns it"). The manager is shared by design:
  `WxMpMessageRouter` creates one (line 80) and passes it to every handler; rules are asynchronous by default
  (`WxMpMessageRouterRule.java:20`) and run on a 100-thread pool (`WxMpMessageRouter.java:77, 253-264`), so two
  messages of one user, or two `next()` rules for one message, run their handlers concurrently. The class has no
  thread-safety Javadoc of its own; its `ConcurrentHashMap`, `volatile` and `AtomicInteger` fields show the intent.
- Hardware: not needed (an interleaving).
- Upstream: not found (issue search for `StandardSessionManager` and `WxSessionManager`); the code is unchanged on
  `develop`.
- Confidence: high that the behaviour is real (classic trace along the source lines); medium-high for the contract
  (interface Javadoc plus the router's evident concurrent use). `sc`/`jmm` timed out and did not confirm it.

### F4. `WxOpenComponentServiceImpl.getComponentAccessToken` over `WxOpenInMemoryConfigStorage` returns `null` while another thread stores the token — BUG-JMM-WEAK
- Test: `tests/FindingOpenComponentTokenStaleTest.kt`; logs: `out/logs/FindingOpenComponentTokenStaleTest.{jmm,sc,classic}.log`.
  Plain-language write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (`jmm`):
  ```
  | componentToken(): component-1 | componentToken(): null |
  ```
  A fresh storage (no component token); the fake transport answers the n-th token request with `component-n`.
  `sc` explored every execution (exhausted, 5 executions) and `classic` 2,000 without a failure.
- Explanation: the refresh, under the component lock (`WxOpenComponentServiceImpl.java:176-193`), stores the token and
  then its expiry time into two **plain** fields (`WxOpenInMemoryConfigStorage.java:133-134`, fields at lines 35-36).
  The fast path reads the expiry time and then the token without the lock (`WxOpenComponentServiceImpl.java:173-174`;
  storage line 88 and the Lombok getter of line 35). In the execution graph thread 2's plain read of
  `componentExpiresTime` (`T1:10`) reads thread 1's plain write `7001337` (`T0:2917`, line 134), and its plain read of
  `componentAccessToken` (`T1:12`) reads the allocation's default `null` (`T0:5`) instead of thread 1's write
  `component-1` (`T0:2916`, line 133). Message passing over plain fields: no happens-before edge orders either pair,
  so the JMM allows it. Under SC the token write precedes the expiry write, so a reader that sees the new expiry sees
  the token. The same shape exists for the refresh of an expired token (the reader then returns the old, expired
  token) and in the per-app `Token` objects of the same storage (`updateToken`, lines 177-179, against
  `getTokenString`, lines 157-160); not run separately.
- herd7: `herd/OpenComponentTokenMp.java.litmus` JAM21 **Sometimes**; `herd/OpenComponentTokenMp.litmus` (AArch64:
  `STR; STR` against `LDR; CBZ; LDR`) **Sometimes**; `herd/OpenComponentTokenMp-g1.litmus` (with the `DMB ISH` that
  G1's post-write barrier executes after a reference store into an old-region object, `g1BarrierSetC2.cpp:470-472` /
  `g1BarrierSetAssembler_aarch64.cpp:231-236` of jdk17u) still **Sometimes**, through the reader's load-load
  reordering; `herd/OpenComponentTokenMp.x86-litmus` (x86-TSO) **Never**. No allocation lies between the two stores
  (line 134 computes a `long` from the clock), so the allocation barrier of addendum B1 does not apply, and the
  reader-side reordering does not depend on the writer anyway.
- Contract: no thread-safety statement in the Javadoc (`WxOpenComponentService.java:291-298`: "Gets component access
  token."; storage class comment: "基于内存的微信配置provider，在实际生产环境中应该将这些配置持久化"). Evident contract:
  the component service is a shared singleton whose refresh is locked and double-checked for concurrent callers; the
  in-memory storage is the open starter's default (`WxOpenProperties.java:68`, `type = memory`); the sibling storages
  `WxMpDefaultConfigImpl` (lines 33, 35) and `WxCpDefaultConfigImpl` (lines 25, 46) declare the same two fields
  `volatile`. A `null` result goes into the API URL as `component_access_token=null` (line 204).
- Hardware: not reproducible on x86 (TSO keeps both the stores and the loads in order; herd x86-TSO Never) unless the
  JIT reorders the two loads; allowed on AArch64 for HotSpot's instructions. Not run on hardware (no ARM machine; not
  a store-buffering shape, so no jcstress run).
- Upstream: not found (issue search for the storage; #1300 is about the error path's unconditional expiry, now
  guarded by a comparison under the lock at lines 211-216). Unchanged on `develop`.
- Confidence: high for the mechanism (graph, JAM21 and the Arm model agree); medium for its weight as a contract
  violation (evident, not documented) and its impact (a transient wrong token, mostly at the first fetch and at each
  refresh).

## Tool gaps and limitations met
- No tool gap. The `jmm` of F1 and the `sc`/`jmm` of F3 timed out at 120 s: `ReentrantLock`/`ConcurrentHashMap`-heavy
  code plus Gson parsing is slow under the event-structure checker (known, L26 partly fixed). The `classic` checker
  failed both, and `sc` failed F1, so the verdicts do not depend on them.
- The clock is the checker's constant 1337 inside the operations (`System.currentTimeMillis`, read only inside
  operations), so `isAccessTokenExpired` is `true` before the first refresh and `false` after it, and the
  `tryLock(100 ms)` waits until the holder unlocks; the 3 s give-up of F1's loop (line 274) never fires.
- `[WARN] Failed to get object field offset for field arg$1` in the `sc`/`jmm` logs concerns lambda captures in the
  checker's own wrappers; it did not affect the results.

## Notes
- No library code was modified or stubbed. Fakes (`tests/WxFakes.kt`): `FakeTokenHttpClient` (a `CloseableHttpClient`
  whose `execute(request, handler)` returns the token JSON) installed through the config's `ApacheHttpClientBuilder`
  (the library's own `initHttp` builds the client from it), and `FakeOpenService` (the `WxOpenService` transport).
  The F4 test calls `getComponentAccessTokenLock()` once in the constructor so that the double-checked lock creation
  (a SPEC-ONLY shape) cannot mask the token race.
- Every test class warms up the classes it uses (Gson singletons, error enums) in its companion `init`, outside the
  analysed executions.
- The `sc` pass of F4 is an exhausted exploration of 5 executions (`out/logs/FindingOpenComponentTokenStaleTest.sc.log`:
  "1 scenario, 5 invocations … exploration exhausted"). The scenario has few choices under SC (which thread takes the
  lock first; whether the other one reads the expiry before or after the refresh), and the `classic` run of 2,000
  interleavings agrees; `jmm` on the same scenario found the failure.
- `upstream/` (the sparse clone used for the survey) was deleted; `upstream-files.txt` lists the repository's JVM
  source files at `d9bd1bc`.
- Line numbers are those of the 4.8.7.B sources jars in `sources/`; the miniapp, channel, store, qidian and starter
  line numbers are from the upstream files at `d9bd1bc` (the same release).
