# Verification — binarywang/WxJava (weixin-java-{common,mp,cp,open} 4.8.7.B)

Verifier of the third run.
Sources: the 4.8.7.B sources jars in `sources/` (newest release on Maven Central, `maven-metadata.xml`: latest =
release = 4.8.7.B, last updated 2026-12-06), which the agent found identical to `develop` at `d9bd1bc`; `develop` is
the default branch and its head is still `d9bd1bc` ("发布 4.8.7.B 测试版本", GitHub API, 2026-12-12).
Starter and Mini Program files quoted below were read at `d9bd1bc` through `raw.githubusercontent.com`.
JDK 17. No `Failed to retransform classes in batch` and no `VerifyError` in any log of `out/logs/` or `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `WxMpService.getAccessToken`: a thread that waited for the refresh lock refreshes a second time (BUG-SC) | REAL-BUG (BUG-SC, medium) | Source lines; contract; `classic` re-run FAIL with a genuine interleaving; new `realThreads` FAIL (40 of 40 rounds); regression commit and release confirmed by GET; impact grounded in WeChat's documentation |
| F2 `WxCpServiceApacheHttpClientImpl.getAccessToken`: no check inside the `synchronized` block (BUG-SC) | REAL-BUG (BUG-SC, medium) | Source lines; contract; `classic` re-run FAIL; the untested OkHttp/Jodd/HttpComponents and suite-token variants read; cp-multi starter default checked |
| F3 `StandardSessionManager.getSession`: two sessions for one user, one session's attributes lost (BUG-SC) | REAL-BUG (BUG-SC, high) | Source lines; contract and the router's concurrent use; `classic` re-run FAIL; new `realThreads` FAIL (19,210 of 20,000 rounds) |
| F4 `WxOpenComponentServiceImpl.getComponentAccessToken` over `WxOpenInMemoryConfigStorage` returns `null` (BUG-JMM-WEAK) | REAL-BUG (BUG-JMM-WEAK, high) | Source lines; a documented contract the agent missed; `jmm` re-run FAIL (same graph), `sc` re-run PASS; new `scCoverage` PASS shows the 5-execution `sc` pass is a genuine exhaustion; all four herd7 files re-run |

## F1. `WxMpService.getAccessToken` refreshes the token a second time after waiting for the lock

**Source** (`me/chanjar/weixin/mp/api/impl/BaseWxMpServiceImpl.java`, read in `sources/`):
line 261 returns the cached token if it is valid; the loop of lines 269-277 checks the expiry (line 270) and then calls
`lock.tryLock(100, TimeUnit.MILLISECONDS)` (line 273); once `locked` is true the loop ends and the thread fetches
(`doGetAccessTokenRequest`, line 283) and stores (`extractAccessToken`, line 530 → `WxMpDefaultConfigImpl.java:91-94`,
`synchronized`, fields `volatile` at lines 33 and 35) without looking at the cache after the lock.
No relaxed access is involved.
Every mp service class (`WxMpServiceImpl`, `WxMpServiceHttpClientImpl`, `…OkHttpImpl`, `…JoddHttpImpl`,
`…HttpComponentsImpl`) inherits this method; none overrides it.
The agent's explanation is correct.

**Contract**: `WxMpService.java:79-81`: "获取access_token，本方法线程安全. … 且在多线程同时刷新时只刷新一次，避免超出2000次/日的调用次数上限"
("thread-safe; when several threads refresh at the same time it refreshes only once, to stay below the limit of
2000 calls per day").

**Evidence without the relaxed model**:
`classic` re-run FAIL (`verify-logs/FindingMpAccessTokenDoubleRefreshTest.classic.log`): `mp-2 | mp-1`, `fetches(): 2`.
The interleaving is genuine: thread 2 checks (true), takes the lock, fetches `mp-1`; thread 1 checks twice (true),
parks in `tryLock`; thread 2 stores `mp-1` and unlocks; thread 1's `tryLock` returns true and it fetches `mp-2`.
The agent's `sc` also failed (`out/logs/…sc.log`, threads swapped); its `jmm` timed out (120 s, L26), not used.
Real threads, new method `realThreads` (`verify-logs/FindingMpAccessTokenDoubleRefreshTest.realThreads.log`):
two threads released by a `CyclicBarrier`, real clock, a fake token request of 20 ms or 150 ms (longer than the
100 ms `tryLock` timeout, so the waiter also goes through the timeout-and-recheck path):
`delay=20ms fetches=2 results=[mp-1, mp-2]` 20 of 20 rounds, `delay=150ms fetches=2 results=[mp-1, mp-2]` 20 of 20.

**Upstream** (GET only):
commit `8cf85933f0655c7e360751ccf3dae99cc31c35a7` (2024-03-13, ":art: 调整加锁与获取缓存的顺序") moves
`locked = lock.tryLock(100, TimeUnit.MILLISECONDS);` from before the expiry check to after it (the diff touches only
this file). Compare API: `v4.6.0...8cf85933f0` = ahead 30, behind 0 (not in v4.6.0);
`8cf85933f0...v4.7.0` = ahead 143, behind 0 (in v4.7.0): first released in tag v4.7.0, as the agent says.
`develop` (default branch) head `d9bd1bc` = the tested code, unchanged.
History: issue #1293 (2019, mp, "刷新accessToken时的同步问题探讨", a test showing 10 refreshes for 10 threads)
was answered "3.6.0正式版本已修复"; #1554 (2020, miniapp) "3.7.9.B版本已优化"; #1222 (2019, mp) describes the same
double refresh. The commit reintroduced the #1293 bug. No open issue or PR about it (searched: `tryLock`,
`getAccessToken 并发`, `刷新 token 多次`; open PRs #4157, #4158, #4160 are unrelated).
The Mini Program keeps the safe order (`BaseWxMaServiceImpl.java:269-270` at `d9bd1bc`: `tryLock`, then the check).

**Severity: medium.** Effect of a second token request, from WeChat's documentation
(https://developers.weixin.qq.com/doc/oplatform/developers/dev/AccessToken, "access_token 说明", the usage notes
linked from the `getAccessToken` API page): "重复获取将导致上次获取的 access_token 失效" (fetching again invalidates the
previously fetched token) and "公众平台后台会保证在 5 分钟内，新老 access_token 都可用" (old and new tokens both work for
5 minutes); the maintainer quoted the same sentence in #1554. The library's own comment names the quota
(2000 calls per day, `WxMpService.java:81`). So the reproducer's effect is one extra token request against the daily
quota per waiting thread and a superseded token that keeps working for five minutes; both returned tokens are valid
when returned and the cache ends with the newest. A broken explicit promise with a quota cost, not a wrong result:
medium.

## F2. `WxCpServiceApacheHttpClientImpl.getAccessToken` refreshes once per waiting thread

**Source** (`me/chanjar/weixin/cp/api/impl/WxCpServiceApacheHttpClientImpl.java`): line 48 checks the expiry,
line 52 `synchronized (this.globalAccessTokenRefreshLock)` (a `final Object`, `BaseWxCpServiceImpl.java:85`), and
lines 53-73 fetch (line 63) and store (line 70 → `WxCpDefaultConfigImpl.java:156-159`, `synchronized`, fields
`volatile` at lines 25 and 46) with no look at the cache; line 75 returns the cached token.
`getContactAccessToken` in the same file re-checks after its lock (comment at line 87), as does
`WxCpServiceImpl.getAccessToken` (line 44).
The agent's explanation is correct.

**Contract**: `WxCpService.java:47-48`: "获取access_token，本方法线程安全 且在多线程同时刷新时只刷新一次，避免超出2000次/日的调用次数上限".

**Evidence**: `classic` re-run FAIL (`verify-logs/FindingCpAccessTokenDoubleRefreshTest.classic.log`):
`cp-2 | cp-1`, `fetches(): 2`; genuine interleaving (T2: check, `MONITORENTER`, request `cp-1`; T1: check,
`MONITORENTER` blocks; T2: store, `MONITOREXIT`; T1: request `cp-2`). The agent's `sc` and `jmm` failed the same way.
A `synchronized` block without a re-check is a plain race; no real-thread run was spent on it.

**Affected by reading (not run)**: `WxCpServiceOkHttpImpl.getAccessToken` (lines 45-79),
`WxCpServiceJoddHttpImpl` (43-66) and `WxCpServiceHttpComponentsImpl` (48-77) have the same code (check at the first
line, nothing inside `synchronized`). The suite token of the third-party-app services has the same shape:
`WxCpTpServiceApacheHttpClientImpl.getSuiteAccessToken` (lines 49-83), `WxCpTpServiceOkHttpImpl` (49-…, store at
line 94), `WxCpTpServiceJoddHttpImpl` (44-…, line 84), `WxCpTpServiceHttpComponentsImpl` (48-…, line 76); the default
`WxCpTpServiceImpl` extends `WxCpTpServiceApacheHttpClientImpl` (line 11) and inherits it; its contract is the same
sentence (`WxCpTpService.java:48-49`). The cp-multi Spring Boot starter builds `WxCpServiceApacheHttpClientImpl` for
`HTTP_CLIENT`, which is its default (`WxCpMultiProperties.java:55`, `httpClientType = HttpClientType.HTTP_CLIENT`;
`AbstractWxCpConfiguration.java:94-110` maps the four types to the four classes above, the default branch to
`WxCpServiceImpl`). These variants are worth naming in the report as affected by reading; they are not separately
verified findings.

**F1 and F2 are separate findings**: different artifacts (`weixin-java-mp`, `weixin-java-cp`), different files and
fix sites, different mechanisms (F1: the check moved before `tryLock` in a retry loop, 2024; F2: no check inside
`synchronized`, 2019) and different histories (below). They share the bug class and the contract wording; the report
can present them side by side.

**Upstream**: a regression too, never reported for cp. Commit `8ef459c964` (2019-03-03, "#943 优化公众号、小程序、企业微信模块获取accessToken关于lock的逻辑，缩小锁的范围，提高效率";
compare API: not in v3.3.0, in v3.4.0) removed the `if (this.configStorage.isAccessTokenExpired())` inside
`synchronized (this.globalAccessTokenRefreshLock)` from the cp ApacheHttpClient, Jodd and OkHttp services (and from
the mp and miniapp services of that time). The mp and miniapp services got a re-check back after #1293 and #1554;
the cp ones did not. No issue for cp (searches for the class name and for duplicate token refreshes: #3888 is a
Redis-lock wait in `WxCpServiceImpl`, #3354 a Redis connection error); unchanged on `develop`.

**Severity: medium**, as F1. WeChat Work's `gettoken` documentation
(https://developer.work.weixin.qq.com/document/path/91039): "开发者需要缓存access_token，用于后续接口的调用（注意：不能频繁调用gettoken接口，否则会受到频率拦截）"
(cache the token; calling `gettoken` too often is blocked by the rate limit). It does not say that a second fetch
invalidates the first token, so the reproducer's "two different tokens" is the fake's behaviour; the documented harm
is the extra request against the rate limit.

## F3. `StandardSessionManager.getSession`: two sessions for one user, and one session's attributes are lost

**Source** (`me/chanjar/weixin/common/session/`): `getSession` (`StandardSessionManager.java:84-112`) looks up
(line 90 → `sessions.get`, line 132; `sessions` is a `ConcurrentHashMap`, line 35) and, when absent, calls
`createSession` (line 104), which builds a `StandardSession` (line 151) and calls `setId` (line 157) →
`manager.add(this)` (`StandardSession.java:296`) → `this.sessions.put(...)` (`StandardSessionManager.java:202`), which
replaces a session another thread stored in between. `setAttribute` stores into the session's own map
(`StandardSession.java:121`).
Correction to `RESULT.md` and the comment of `withoutCleanerThread`: the cleaner thread does not only count —
`processExpires` calls `session.isValid()` (`StandardSessionManager.java:246`), which expires a session idle for
`maxInactiveInterval` (30 min) and removes it from `sessions` (`StandardSession.java:173-176, 238`). It sleeps 10 s
first and never touches fresh sessions, so leaving it out does not change the race.

**Contract**: `WxSessionManager.java:9`: "获取某个sessionId对应的session,如果sessionId没有对应的session，则新建一个并返回。"
(get the session of the id; create one only if it has none). No thread-safety sentence in the class, but concurrent use
is the library's own design: `WxMpMessageRouter` creates one manager (line 80) and hands it to every handler
(lines 262, 268); rules are asynchronous by default (`WxMpMessageRouterRule.java:20`, `async = true`) and run on a
100-thread pool (`WxMpMessageRouter.java:56, 77`, submitted at lines 255-266). Two handlers of one user (two messages,
or two re-entrant rules of one message) therefore call `getSession(openid)` concurrently. A session store whose
`getSession` hands two concurrent callers two different sessions for one id, and then keeps only one, violates the
evident contract.

**Evidence**: `classic` re-run FAIL (`verify-logs/FindingSessionDoubleCreateTest.classic.log`): `attributes(): [b]`.
Genuine interleaving: T2 finds no session, creates S1 and is switched out inside its `sessions.put` (in
`ConcurrentHashMap.initTable`); T1 finds no session (the put has not happened), creates S2, puts it, stores `a`;
T2's `put` returns S2 (replaced) and T2 stores `b` in S1.
Real threads, new method `realThreads` (`verify-logs/FindingSessionDoubleCreateTest.realThreads.log`): two threads
released together by a spin barrier, 20,000 rounds: `[a, b]` 790, `[a]` 12,272, `[b]` 6,938 — an attribute is lost
in 19,210 rounds. The agent's `sc`/`jmm` timed out (120 s, L26) and are not used.

**Upstream**: not found (searches `StandardSessionManager`, `WxSessionManager`, `getSession`, `session 并发`;
#741/#946/#947 are about session-manager design, not this race); unchanged on `develop`.

**Severity: high**: an attribute stored through the session returned by `getSession` is lost (a lost update), and
one of two concurrent handlers works on a session that is no longer in the manager. (The "data lost" clause of
critical could be argued; the store is an in-memory conversation cache that also expires idle sessions.)

## F4. `getComponentAccessToken` over the default in-memory storage returns `null` while another thread stores the token

**Source**: the refresh (`WxOpenComponentServiceImpl.java:176-193`, under the component `ReentrantLock`) calls
`updateComponentAccessToken` (line 189), which writes `this.componentAccessToken` (plain, `WxOpenInMemoryConfigStorage.java:133`)
and then `this.componentExpiresTime` (plain `long`, line 134); fields at lines 35-36, no `volatile`. The fast path
(`WxOpenComponentServiceImpl.java:173-174`) reads `componentExpiresTime` (line 88) and then `componentAccessToken`
(Lombok getter of line 35) without the lock. No allocation between the two stores (line 134 computes a `long`), so the
allocation barrier of addendum B1 does not apply; on the reader side nothing but a branch separates the two loads.
The agent's explanation is correct.

**Contract** — stronger than the agent reported: the storage interface documents the update as thread-safe,
`WxOpenConfigStorage.java:197-203`: "应该是线程安全的" ("should be thread-safe") on
`void updateComponentAccessToken(String componentAccessToken, int expiresInSeconds)`; a reader that sees the new expiry
with the old token observes half of that update. Evident as well: the in-memory storage is the open starter's default
(`WxOpenInMemoryConfigStorageConfiguration.java:16-19`, `matchIfMissing = true, havingValue = "memory"`;
`WxOpenProperties.java:68`, `type = memory`); the service's locked, double-checked refresh is written for concurrent
callers; the sibling `WxMpDefaultConfigImpl` (same "基于内存的微信配置provider" class comment) declares the same two
fields `volatile` (lines 33, 35).

**Checker artefacts (addendum B1/B3)**: two threads only (no relayed visibility); the racing reads are in the
library's storage, not in a JDK class; no CAS or volatile access between the reader's two reads; no fence involved;
the lock is pre-created in the test constructor, so the double-checked `accessTokenLockInstance` (a separate,
SPEC-ONLY shape) does not take part. None applies.

**Evidence**:
`jmm` re-run FAIL (`verify-logs/FindingOpenComponentTokenStaleTest.jmm.log`): `component-1 | null`; graph:
`T1:10 Read Plain componentExpiresTime read=7001337, rf: T0:2917` (the write of line 134) and
`T1:12 Read Plain componentAccessToken read=null, rf: T0:5` (the allocation), while `T0:2916` (line 133) wrote
`component-1`; T1's happens-before frontier on T0 is `T0:15`.
`sc` re-run PASS (`verify-logs/…sc.log`): 5 invocations, exhausted. `classic`: the agent's PASS (2,000 invocations,
`out/logs/…classic.log`), not re-run.
Genuine exhaustion, new method `scCoverage` (`verify-logs/FindingOpenComponentTokenStaleTest.scCoverage.log`):
the same two calls under `explore(Model.SC)` with a storage subclass that counts the threads taking the locked path
(`tests/VerifyFakes.kt`): `exhausted=true completed=6`, about 3,047 events per execution,
`component-1|component-1|lockCalls=2` 4 times and `component-1|component-1|lockCalls=1` 2 times. SC therefore explores
both executions in which one thread takes the fast path after the other's refresh, and in them the token read returns
`component-1`; no execution returns `null`. The pass is not the empty exhaustion of `GUIDE-RUN3.md` §6.
herd7, re-run (`herd/`): `OpenComponentTokenMp.java.litmus` JAM21 **Sometimes**; `OpenComponentTokenMp.litmus`
(AArch64 `STR; STR` ‖ `LDR; CBZ; LDR`, the plain accesses HotSpot emits, checked against `herd/README.md`)
**Sometimes**; `OpenComponentTokenMp-g1.litmus` (with a `DMB ISH` between the stores) **Sometimes**, through the
reader's load-load reordering; `OpenComponentTokenMp.x86-litmus` x86-TSO **Never**. JAM21 and the Arm model agree:
BUG-JMM-WEAK, not SPEC-ONLY. Not observable on x86 hardware (no jcstress run: not a store-buffering shape).

**Upstream**: not found (searches `WxOpenInMemoryConfigStorage`, `componentAccessToken`; #1300 concerns the error
path's unconditional expiry, now compared under the lock at lines 211-216; #1560 the lock of the storage);
unchanged on `develop`.

**Severity: high**: `getComponentAccessToken`, the read every component API call starts with (`post`, line 203),
returns `null` (or, during a refresh, the expired token) instead of the stored token; the `null` goes into the URL as
`component_access_token=null` (line 204). Transient: the next read sees the token. The per-app `Token` objects of the
same storage have the same shape (`updateToken`, lines 177-179, against `getTokenString`, lines 156-160); not run.

## Runs made

9 `hunt-*` calls of 10 (no jcstress). Logs in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/wxjava` (after adding `realThreads` to the F1 and F3 tests, `scCoverage` to the F4 test, `tests/VerifyFakes.kt`) | compiled 6 files |
| 2 | `hunt-run … FindingMpAccessTokenDoubleRefreshTest classic 120` | FAIL (18.9 s) |
| 3 | `hunt-run … FindingCpAccessTokenDoubleRefreshTest classic 120` | FAIL (18.1 s) |
| 4 | `hunt-run … FindingSessionDoubleCreateTest classic 120` | FAIL (17.4 s) |
| 5 | `hunt-run … FindingOpenComponentTokenStaleTest jmm 120` | FAIL (31.3 s) |
| 6 | `hunt-run … FindingMpAccessTokenDoubleRefreshTest realThreads 120` | FAIL: 40 of 40 rounds two token requests |
| 7 | `hunt-run … FindingSessionDoubleCreateTest realThreads 120` | FAIL: 19,210 of 20,000 rounds lost an attribute |
| 8 | `hunt-run … FindingOpenComponentTokenStaleTest scCoverage 150` | PASS: SC exhausted, 6 executions, 2 with the fast path, no `null` |
| 9 | `hunt-run … FindingOpenComponentTokenStaleTest sc 120` | PASS: 5 invocations, exhausted |

`bin/hunt-herd` on the three AArch64/Java litmus files and `herd7 -model x86tso-mixed.cat` on the x86 file (free).

## Tool gaps

The agent reported none, and none was found: the `jmm` timeout of F1 and the `sc`/`jmm` timeouts of F3 are L26
(lock-based code is slow under the experimental strategy), listed as partly fixed; the
`[WARN] Failed to get object field offset for field arg$1` lines appear in passing and failing runs alike and did not
affect any result.

## Corrections made to the agent's files

- `explanations/F1.md`: "All three Lincheck checkers show it" was wrong (`jmm` timed out); replaced by the classic
  and real-thread evidence. The list of services that keep the old order is cut to the Mini Program (the only one
  read); added the v4.7.0 release and the 3.6.0 fix of #1293; the five-minute window now quotes WeChat's documentation.
- `explanations/F2.md`: the starter builds the class by default; added the variants affected by reading and the
  documented rate-limit harm; noted that the different tokens come from the fake.
- `explanations/F3.md`: real-thread result; router line range.
- `explanations/F4.md`: the documented contract (`WxOpenConfigStorage.java:197-203`); removed the unverified
  "and Mini Program storages"; the JIT caveat for x86; the SC coverage result.
- `verdicts.json` names `WxOpenInMemoryConfigStorage` as the structure of F4 (the agent named the service): the plain
  fields and the documented contract are the storage's.
- Stories unchanged; all four pass `build_findings_report.py --check-story` (0 problems).
