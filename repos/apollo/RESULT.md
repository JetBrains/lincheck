# apolloconfig/apollo — com.ctrip.framework.apollo:apollo-client:2.5.0 (+ apollo-core 2.5.0), and apollo-configservice @ 8e025b1d

## Scope
JDK 17. 16 of the 18 `hunt-*` calls used (2 fetches, 1 `hunt-javac`, 3 compiles of which one failed on a duplicate
declaration in a test, 10 runs).

The repository at the pinned commit `8e025b1db6c1335b9cba4e46408800f309c0f7ff` (default branch `master`, unchanged
since the brief) holds only the **server**: config service, admin service, portal, `apollo-biz`, `apollo-common`,
`apollo-audit` (795 Java files, `upstream-files.txt`). The **client** that the brief names (`apollo-client`,
`apollo-core`) moved to `apolloconfig/apollo-java` in 2.1. It is still published under the same group, and the server
builds against it (`apollo-java.version` 2.5.0 in the root `pom.xml`, line 77). So both were surveyed:

- the client from Maven Central, newest release 2.5.0 (tag `v2.5.0` of apollo-java = `04176ca6`), fetched with
  `bin/hunt-fetch repos/apollo com.ctrip.framework.apollo:apollo-client:2.5.0` (`fetch-commands.txt`). The fetch
  did not unpack the `apollo-core` sources jar; it was downloaded with `curl` from Maven Central into
  `upstream-dl/` and unpacked into `sources/`. Spring is an optional dependency of the client: `spring-core` 5.3.31
  (Spring Boot 2.7.18 is the client's build version) was fetched for `CachedCompositePropertySource`. The tested
  classes are the same on apollo-java's default branch `main` (`b2299494`, 2026-11-28): the diffs of
  `PropertiesConfigFile`, `AbstractConfigFile`, `CachedCompositePropertySource`, `AbstractConfig` and
  `DefaultConfig` against 2.5.0 are formatting only (`upstream-dl/main/`).
- the server from a sparse clone of the pinned commit (deleted after use). One class,
  `CaseInsensitiveMultimapWrapper`, was copied unmodified to `java-src/` and compiled with `hunt-javac`.

Survey: the grep of `GUIDE-RUN3.md` §2 over `sources/com/ctrip` and over the server's `src/main/java`, plus
`DeferredResult`, `ConcurrentMap`, `newConcurrent` (the server's raw grep is dominated by Spring's `@Conditional`
annotations). Neither side uses relaxed accesses (`lazySet`, `setRelease`, `VarHandle`, `Unsafe`): the
coordination is `synchronized`, `volatile`, `Atomic*`, Guava's synchronized collections and JDK concurrent
collections. Top client files: `AbstractConfig` (28 hits), `RemoteConfigRepository` (11),
`RemoteConfigLongPollService` (11), `ConfigServiceLocator` (9), `AbstractConfigFile` (7), `ConfigService` (7).
Top server files: `ConfigsImportService` (12, portal service with local collections), `InstanceConfigAuditUtil`
(10), `NotificationControllerV2` (9), `ReleaseMessageServiceWithCache` (8), `NotificationController` (8),
`DeferredResultWrapper` (7), `AccessKeyServiceWithCache` (7), `GrayReleaseRulesHolder` (6).

Chosen (four structures), in the order of `GUIDE-RUN3.md` §2.3 (c) check-then-act caches on shared state, then (d)
documented thread safety:

- `com.ctrip.framework.apollo.internals.PropertiesConfigFile` — the `ConfigFile` of a `.properties` namespace. A
  lazily filled content cache (`AtomicReference`, check-then-set, two reads) next to a `synchronized` updater that
  readers do not take. Finding F1.
- `com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource` — the Spring property source of the
  opt-in property-names cache: a volatile names array filled with a check-then-set and cleared by a change listener.
  Finding F2.
- `com.ctrip.framework.apollo.internals.DefaultConfig` (+ `AbstractConfig`) — the `Config` every application uses:
  an `AtomicReference<Properties>` snapshot and typed-value Guava caches created with double-checked locking and
  filled under a version check. All runs timed out or hit checker defects: no verdict.
- `com.ctrip.framework.apollo.configservice.wrapper.CaseInsensitiveMultimapWrapper` (server) — the registry of
  pending long-poll requests in `NotificationControllerV2`, documented as thread-safe over thread-safe delegates.
  No finding (classic pass; `sc`/`jmm` timed out after 4 of 8 scenarios).

Test fixtures (`tests/Support.kt`): the client builds its collaborators through the static `ApolloInjector` (Guice
behind a `ServiceLoader` SPI). The tests register `HuntInjector` through the same SPI
(`tests/resources/META-INF/services/com.ctrip.framework.apollo.internals.Injector`, order `Int.MIN_VALUE`). It
returns a real `ConfigUtil` built before the run, and a `PropertiesFactory` that returns `new Properties()`, which is
what `DefaultPropertiesFactory` does with `apollo.property.order.enable` false, the default. Everything else goes
to the real `DefaultInjector`. `HuntMessageProducerManager` (same mechanism) sends `Tracer` events to the core's
`NullMessageProducer`. This is the same thing the default producer does when the monitor is off and CAT is absent
(`ConfigMonitorInitializer.java`, lines 118-133), and it keeps the monitor machinery out of the scenarios.
`FixedConfigRepository` is a fake `ConfigRepository` holding one snapshot; the tests deliver releases by calling
`onRepositoryChange` directly, as the repository thread does. No library class was stubbed or modified.

Left out (details in the inventory): everything that needs HTTP, a database, Spring MVC or a running server
(`RemoteConfigRepository`, `RemoteConfigLongPollService`, `ConfigServiceLocator`, `NotificationControllerV2`,
`ReleaseMessageServiceWithCache`, `GrayReleaseRulesHolder`, the `*ServiceWithCache` classes); static singletons
(`ConfigService`, `ApolloInjector`, `Tracer`, `Foundation`, `MetaDomainConsts`); and classes whose state sits under
one monitor or in one JDK concurrent collection. `AbstractConfig`'s listener registration (`addChangeListener`
is a check-then-act on a `CopyOnWriteArrayList` plus two synchronized maps) could not be tested. Its effect is
visible only through notifications, and those run on a static thread pool (`AbstractConfig.java`, lines 496-513).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| com.ctrip.framework.apollo.internals.PropertiesConfigFile | cache | `AtomicReference<String>` content cache, check-then-set + second read; updater `synchronized` (`AbstractConfigFile.onRepositoryChange`), readers unlocked | tests/PropertiesConfigFileTest.kt, tests/FindingPropertiesConfigFileNullContentTest.kt, tests/FindingPropertiesConfigFileStaleContentTest.kt (F1) |
| com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource | cache | volatile `String[] names`, check-then-set; cleared by its `ConfigChangeListener` | tests/CachedCompositePropertySourceTest.kt, tests/FindingCachedCompositeStaleNamesTest.kt (F2) |
| com.ctrip.framework.apollo.internals.DefaultConfig (+ AbstractConfig) | cache, listeners | `AtomicReference<Properties>`; volatile Guava caches created with double-checked locking; `AtomicLong` version + `synchronized` put; `CopyOnWriteArrayList` listeners + `Collections.synchronizedMap(IdentityHashMap)`; static cached thread pool for notifications | tests/DefaultConfigTest.kt, tests/FindingDefaultConfigReadSkewTest.kt, tests/DefaultConfigConcurrentChangeTest.kt (no verdict: TIMEOUT / tool gaps) |
| com.ctrip.framework.apollo.configservice.wrapper.CaseInsensitiveMultimapWrapper (server) | registry | `ConcurrentHashMap.compute`/`computeIfPresent` over concurrent hash sets | tests/CaseInsensitiveMultimapWrapperTest.kt |
| com.ctrip.framework.apollo.internals.SimpleConfig | cache | volatile `Properties` + AbstractConfig's caches, `synchronized` update | no: same AbstractConfig code as DefaultConfig; DefaultConfigFactory creates DefaultConfig |
| com.ctrip.framework.apollo.internals.DefaultConfigManager | lazy init, registry | `Tables.synchronizedTable` + per-key lock objects in a `ConcurrentHashMap` (double-checked creation) | no: the unlocked read goes through the synchronized table, so the pattern is correct; a test would need a per-invocation `ConfigFactoryManager` behind the static injector |
| com.ctrip.framework.apollo.internals.RemoteConfigRepository | state machine | `synchronized sync()`, `AtomicReference` config/messages/service, `AtomicBoolean`, static scheduled executor, `RateLimiter` | no: HTTP client and its static scheduled thread pool |
| com.ctrip.framework.apollo.internals.RemoteConfigLongPollService | registry, event bus | CHM of synchronized multimaps, synchronized `Table` of notification ids, CHM of `ApolloNotificationMessages`, one long-poll task per appId on a cached pool | no: every mutation runs inside the HTTP long-poll loop; see Notes (multi-appId observation) |
| com.ctrip.framework.apollo.core.dto.ApolloNotificationMessages | map | plain `TreeMap`, `mergeFrom` check-then-put, `clone()` copies | no: no thread-safety contract (a DTO); its shared use is a RemoteConfigLongPollService question (Notes) |
| com.ctrip.framework.apollo.core.dto.ApolloConfigNotification | lazy init | double-checked locking on volatile `messages` | no: correct pattern |
| com.ctrip.framework.apollo.internals.ConfigServiceLocator | cache | `AtomicReference<List<ServiceDTO>>`, `AtomicBoolean` discovery mark, `synchronized` update, scheduled executor | no: HTTP to the meta server |
| com.ctrip.framework.apollo.internals.AbstractConfigFile (+ PlainTextConfigFile, Json/Xml/Txt/YmlConfigFile) | listeners | `AtomicReference<Properties>`, `synchronized onRepositoryChange`, `CopyOnWriteArrayList` with contains-then-add | no: without PropertiesConfigFile's cache a reader reads one `AtomicReference` |
| com.ctrip.framework.apollo.internals.YamlConfigFile | cache | volatile `cachedProperties` computed in a `synchronized` method | no: computed and invalidated under the same monitor |
| com.ctrip.framework.apollo.internals.PropertiesCompatibleFileConfigRepository | cache | volatile `cachedProperties`, `synchronized sync()` | no: under its monitor |
| com.ctrip.framework.apollo.internals.LocalFileConfigRepository | state machine | volatile `Properties`/upstream, `synchronized` update | no: file system cache |
| com.ctrip.framework.apollo.internals.K8sConfigMapConfigRepository | state machine | volatile `Properties`/upstream, `synchronized` update | no: Kubernetes API |
| com.ctrip.framework.apollo.internals.AbstractConfigRepository | listeners | `CopyOnWriteArrayList` with contains-then-add | no: trivial |
| com.ctrip.framework.apollo.ConfigService | lazy init | static singleton, double-checked locking on volatile fields | no: static singleton (addendum B3) |
| com.ctrip.framework.apollo.build.ApolloInjector / tracer.Tracer / foundation.Foundation | lazy init | static double-checked locking | no: static state |
| com.ctrip.framework.apollo.core.MetaDomainConsts | cache | static CHMs, static volatile provider list, `AtomicBoolean` periodic refresh | no: static state, network |
| com.ctrip.framework.apollo.spring.property.SpringValueRegistry | registry | CHM + double-checked put under a lock, synchronized multimaps, `AtomicBoolean` lazy scheduler | no: the first `register` starts a scheduler thread; needs a Spring `BeanFactory` |
| com.ctrip.framework.apollo.util.OrderedProperties | map | `synchronized` methods + `synchronizedSet` | no: all under one monitor |
| com.ctrip.framework.apollo.monitor.internal.* (DefaultApolloClientNamespaceApi, AbstractApolloClientMonitorEventListener) | counter, registry | CHM, `CopyOnWriteArraySet`, `AtomicBoolean` | no: metrics, off by default |
| com.ctrip.framework.apollo.configservice.controller.NotificationControllerV2 (server) | event bus | register-then-check against the release-message cache; single-thread executor for large batches; Spring `DeferredResult` | no: Spring MVC and DB services; its registry is CaseInsensitiveMultimapWrapper (tested), its cache a CHM |
| com.ctrip.framework.apollo.configservice.wrapper.DeferredResultWrapper (server) | future | Spring `DeferredResult`; plain `HashMap` filled before the wrapper is registered | no: Spring web |
| com.ctrip.framework.apollo.configservice.service.ReleaseMessageServiceWithCache (server) | cache | CHM + `synchronized` merge + volatile `maxIdScanned` + `AtomicBoolean` + own scan thread | no: JPA repository, private scan loop on its own executor; see Notes |
| com.ctrip.framework.apollo.biz.grayReleaseRule.GrayReleaseRulesHolder (server) | cache | Guava synchronized `TreeMultimap`s, merge "use id comparison to avoid synchronization", `AtomicLong` load version, scheduled scan | no: the entities need JPA, Hibernate, Spring Data and apollo-audit, and the merge parses rules with Gson; see Notes |
| com.ctrip.framework.apollo.configservice.service.AccessKeyServiceWithCache (server) | cache | synchronized `ListMultimap` + CHM; both scan tasks on one scheduled thread | no: readers copy under the multimap lock, one writer thread; JPA |
| com.ctrip.framework.apollo.configservice.service.AppNamespaceServiceWithCache (server) | cache | case-insensitive CHM wrappers rebuilt by one scheduled thread | no: one writer thread; JPA |
| com.ctrip.framework.apollo.configservice.util.InstanceConfigAuditUtil (server) | queue | `BlockingQueue` + Guava caches + own thread | no: delegates to a JDK queue; JPA |
| com.ctrip.framework.apollo.biz.message.DatabaseMessageSender / ReleaseMessageScanner (server) | queue, scheduler | `LinkedBlockingQueue` + single-thread executors | no: JDBC; delegates to a JDK queue |
| com.ctrip.framework.apollo.biz.registry.DatabaseDiscoveryClientMemoryCacheDecoratorImpl (server) | cache | CHM refreshed by a scheduled thread | no: whole-entry replacement from the DB, one writer |

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after, 8 scenarios × 1000 invocations. Custom scenarios: up to
5000 invocations. Checker timeout 120 s. Each row is one `hunt-run-class` call (jmm, then sc if jmm did not pass,
then classic if sc did not pass), except the classic run of `CachedCompositePropertySourceTest`, which was a
separate `hunt-run`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| PropertiesConfigFileTest | com.ctrip.framework.apollo.internals.PropertiesConfigFile | getContent, hasContent, change(v) | TIMEOUT (in scenario 3; "cannot reproduce the interleaving" warnings in scenario 2) | TIMEOUT | TIMEOUT (an invalid interleaving in scenario 2, two concurrent changes, minimization unfinished; probably G1) | BUG-SC (F1, from the finding tests) |
| FindingPropertiesConfigFileNullContentTest | com.ctrip.framework.apollo.internals.PropertiesConfigFile | init getContent; getContent ‖ change(2); post getContent | FAIL (102 s) | FAIL (55 s) | FAIL (40 s) | BUG-SC (F1) |
| FindingPropertiesConfigFileStaleContentTest | com.ctrip.framework.apollo.internals.PropertiesConfigFile | read ‖ change(2); post getContent | TIMEOUT | FAIL (52 s) | FAIL (75 s) | BUG-SC (F1) |
| CachedCompositePropertySourceTest | com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource | names, update(v) | FAIL (52 s, scenario 5) | PASS (91 s; 185 invocations, 8 of 8 exhausted, scenario 5 included: G2) | TIMEOUT (scenarios 1-4 passed) | BUG-SC (F2) |
| FindingCachedCompositeStaleNamesTest | com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource | names ‖ update(2); post names | FAIL (18 s) | FAIL (14 s) | FAIL (21 s) | BUG-SC (F2) |
| DefaultConfigTest | com.ctrip.framework.apollo.internals.DefaultConfig | getProperty, getIntProperty, change(v) | TIMEOUT (in scenario 2) | TIMEOUT (an invalid interleaving in scenario 2, minimization unfinished; probably G1) | FAIL: checker crash, `ConcurrentModificationException` in `WritesBeforeOrder.compute` (G3) | TOOL-GAP (no verdict on the library) |
| FindingDefaultConfigReadSkewTest | com.ctrip.framework.apollo.internals.DefaultConfig | init getIntProperty; getProperty, getIntProperty ‖ change(2); post getIntProperty | TIMEOUT | TIMEOUT | TIMEOUT | no verdict (see Notes) |
| DefaultConfigConcurrentChangeTest | com.ctrip.framework.apollo.internals.DefaultConfig | init getIntProperty; change(2) ‖ change(3); post getIntProperty | TIMEOUT | FAIL: "execution has hung" (85 s) | FAIL: "execution has hung" (81 s) | TOOL-GAP (G1) |
| CaseInsensitiveMultimapWrapperTest | com.ctrip.framework.apollo.configservice.wrapper.CaseInsensitiveMultimapWrapper | put, remove, containsKey, get | PASS (66 s; 8000 invocations, none exhausted) | TIMEOUT (scenarios 1-4 passed) | TIMEOUT (scenarios 1-4 passed) | NO-FINDING |

## Findings

### F1. PropertiesConfigFile.getContent() returns null during a release, and its first read can cache the previous release's content until the next one — BUG-SC
- Tests: `tests/FindingPropertiesConfigFileNullContentTest.kt` (classic, sc, jmm FAIL),
  `tests/FindingPropertiesConfigFileStaleContentTest.kt` (sc, jmm FAIL; classic TIMEOUT); logs
  `out/logs/FindingPropertiesConfigFile{NullContent,StaleContent}Test.{classic,sc,jmm}.log`.
- Scenario and observed results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | getContent(): "k=1\n" | |
  | getContent(): **null** | change(2): void |
  | getContent(): "k=2\n" | |

  Sequentially the parallel `getContent()` returns `"k=1\n"` or `"k=2\n"`.
  Second test, sc and jmm: `read() ‖ change(2)`, then `getContent()` returns **`"k=1\n"`**. Sequentially it is
  `"k=2\n"` whatever the order.
- Explanation: `getContent()` checks `m_contentCache` at `PropertiesConfigFile.java:53`, fills it at line 54
  and returns `m_contentCache.get()` at line 56, all without a lock. The background thread's
  `AbstractConfigFile.onRepositoryChange` (lines 105-130) is `synchronized`, but readers do not take that monitor.
  It reads the old text (line 112), then `update()` stores the new properties and clears the cache
  (`PropertiesConfigFile.java:47-48`), then it refills the cache with the new text (line 117). Classic trace:
  T1 line 53 reads `"k=1\n"`, then T2 runs through line 48 (`m_contentCache.set(null)`) and into the rendering of line
  117, then T1's line 56 reads `null`. Stale variant (sc trace): T1 finds the cache empty at line 53 and renders the
  old properties (line 65). T2's whole update runs. Then T1's `set` at line 54 overwrites the new text with the old
  one. Nothing clears the cache again until the next release. By the same interleaving, when T1's store lands
  between line 48 and line 117, the change event sent to the file's listeners (line 127) carries the old text as
  its new value. That consequence follows from the code and was not checked by a test (listeners run on a thread
  pool). All accesses are `AtomicReference` get/set: a plain interleaving, no reordering involved.
- Contract: `ConfigFile.java:26-30`: "Get file content of the namespace / @return file content, {@code null} if
  there is no content". `ConfigFileChangeListener.java`: "Invoked when there is any config change for the
  namespace." One instance per app, namespace and format is shared by all callers (`DefaultConfigManager.java:93-113`)
  and updated by the client's threads (`RemoteConfigRepository.java:169`, `LocalFileConfigRepository.java:145`).
  The user guide (`docs/en/client/java-sdk-user-guide.md:550`, pinned commit): with the API, "configuration
  values are updated in real time (hot release)".
- Hardware: not applicable (interleaving bug).
- Upstream: not found. The code is unchanged on apollo-java `main` (`b2299494`); searches of the apollo-java and
  apollo issues and pull requests for `PropertiesConfigFile`, `getContent null` and `contentCache` find nothing
  related (apollo-java #63 is about `Config` and `ConfigFile` being separate objects).
- Confidence: high for the `null` return (all three checkers, short classic trace). High for the stale cache under
  sc/jmm. The classic checker did not reach that interleaving within 120 s, because every invocation renders the
  properties four times through `Properties.store`.

### F2. CachedCompositePropertySource keeps the property names of the previous release when a change notification lands during getPropertyNames() — BUG-SC
- Test: `tests/FindingCachedCompositeStaleNamesTest.kt`; logs
  `out/logs/FindingCachedCompositeStaleNamesTest.{classic,sc,jmm}.log`; also
  `out/logs/CachedCompositePropertySourceTest.classic.log` (random scenario 5, minimized to the same shape).
- Scenario and observed results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | names(): a | update(2): void |
  | names(): **a** | |

  `update(2)` publishes the key set `a, b` and then calls `onChange`. Sequentially the final `names()` is `a,b`.
- Explanation: `getPropertyNames()` reads the volatile `names` at `CachedCompositePropertySource.java:38`. If it is
  `null`, it computes the names through `CompositePropertySource.getPropertyNames()` (Spring, lines 80-90) and
  stores them at line 40. `onChange()` clears the field at line 64. Classic trace: T1 reads `null` (line 38) and
  computes `[a]` from the source. T2 publishes `a, b` and sets `names = null` (line 64). T1 stores `[a]` (line 40).
  The post read returns `[a]` until the next change. A lost invalidation in a check-then-set; volatile accesses
  only, so no reordering is involved. In production `onChange` runs on the client's notification pool after the
  `Config` has been updated (`AbstractConfig.java:496-513`), and `getPropertyNames()` runs on Spring's threads.
- Contract: the Apollo Java SDK user guide, §1.2.4.6 (`docs/en/client/java-sdk-user-guide.md:339`, pinned commit):
  property-names caching for applications with many `@ConfigurationProperties` "...and the cache will be
  automatically cleared when the configuration changes, default is `false`". Spring's
  `EnumerablePropertySource.getPropertyNames()`: "Return the names of all properties contained by the source object"
  (`EnumerablePropertySource.java:77-81`). The source code comment at line 63: "clear property names cache if any
  sources has changed".
- Test fixture: the namespace is a test `EnumerablePropertySource` (`SnapshotPropertySource`) that publishes an
  immutable key array through a volatile field, the way `ConfigPropertySource` reads `DefaultConfig`'s
  `AtomicReference<Properties>`. A real `ConfigPropertySource` would register the composite as a listener on the
  `Config`, whose notifications run on a thread pool. The race is entirely inside `CachedCompositePropertySource`.
- Hardware: not applicable (interleaving bug).
- Upstream: not found. Unchanged on apollo-java `main`. apollo-java #88 reported the same symptom
  (`@ConfigurationProperties` does not see added and removed keys with the names cache on) with another cause:
  listener de-duplication by `equals`, fixed by PR #121 (identity check, present in 2.5.0). The maintainer's
  workaround there, `apollo.property.names.cache.enable=false`, also avoids this race.
- Confidence: high (all three checkers, short trace). The impact is limited to applications that turn the
  option on (default `false`).

## Tool gaps and limitations met
- **G1. "The execution has hung" for two serialized calls of a synchronized method** (`sc` and `jmm`,
  `tests/DefaultConfigConcurrentChangeTest.kt`). `change(2) ‖ change(3)` on one `DefaultConfig`.
  `onRepositoryChange` is `synchronized` (`DefaultConfig.java:245`), so the two calls cannot block each other for
  long. The thread dumps show the running thread inside Lincheck's own `Injections.lock` (`ArrayList$Itr.next`, sc,
  at `Properties.equals`, line 246) or `Injections.unlock` (`LinkedHashMap.get`, jmm, at line 265), and the other
  thread finished or parked on the monitor. It is the event-structure checker's monitor bookkeeping being too slow
  on this long synchronized method (open part of L26, lock-heavy code), reported as a hang. The "invalid
  interleaving" that `sc`/`jmm` found in random scenario 2 of `DefaultConfigTest` and `PropertiesConfigFileTest`
  (two threads calling `change`) is probably the same; its minimization did not finish within 120 s, so this is not
  confirmed. Effect: false failure (hang). Not reduced further (budget).
- **G2. `sc` passes a scenario that `classic` fails** (`tests/CachedCompositePropertySourceTest.kt`). Random scenario
  5 (init `update(2)`; `names(), names() ‖ names(), update(3)`; post `update(2)`) is reported "exploration exhausted"
  with no failure by `sc` (`.sc.log`), and the classic checker fails it (`.classic.log`). With an update in the post
  part, the only violation this scenario can show is a real-time one: T1's second `names()` returns the stale `a,b`
  after T2's `update(3)` has completed. So `sc` does not check the real-time order of the parallel operations in this
  execution (addendum B2; L23 is listed as fixed in this kit). Effect: false pass. Not reduced to a dedicated
  test (budget). The finding test catches the bug under `sc` through its post part.
- **G3. `jmm` crashes with a `ConcurrentModificationException` of the checker** (`tests/DefaultConfigTest.kt`,
  `out/logs/DefaultConfigTest.jmm.log`, random scenario 2):
  `LinkedHashMap$LinkedHashIterator.nextNode` ← `WritesBeforeOrder.compute(WritesBeforeOrder.kt:99)` ←
  `JmmConsistencyChecker.findInconsistency(JmmConsistencyChecker.kt:112)` ←
  `ExtendedExecutionImpl.checkConsistency(ExtendedExecution.kt:248)`. This is the defect jeecgboot reported under
  `sc` (its G2), here through the JMM consistency checker. Effect: crash. Not reduced.
- Limitation: the client's update paths are heavy for every checker. `PropertiesConfigFile` renders its content
  with `Properties.store` (a `Date`, `BufferedWriter`, synchronized `StringBuffer`). `DefaultConfig`'s
  `onRepositoryChange` runs Guava set views, `ImmutableMap.Builder`, `System.getenv`, and a Guava `LocalCache`
  whose `invalidateAll()` takes four segment locks. Scenarios with one change took 40-100 s, and several runs ended
  at the 120-s timeout with no verdict (table above).
- Warnings in the `sc`/`jmm` logs of the `DefaultConfig` tests: "Failed to get object field offset for field
  arg$1 / arg$2" (captured fields of a lambda class created inside the run). They had no visible effect.

## Notes
- **Not candidates, recorded for the lead** (code reading only, no test evidence):
  - `DefaultConfig` read skew: `onRepositoryChange` publishes the new snapshot (`DefaultConfig.java:288`) before it
    clears the typed caches (line 289). So during an update a thread can get the new value from `getProperty()` and
    then the old one from a cached `getIntProperty()` (`AbstractConfig.java:403-411`). The version check
    (`AbstractConfig.java:414-424`) keeps an old value from being cached after the update, so the window is
    transient. `FindingDefaultConfigReadSkewTest` timed out under all three checkers, and `Config` promises no
    atomicity across getters. Classified as not shown; probably by design.
  - `RemoteConfigLongPollService` with several appIds (supported since 2.4.0, user guide §3.1.5): one long-poll task
    per appId (`RemoteConfigLongPollService.java:123-147`). `m_remoteNotificationMessages` is keyed by namespace name
    only (line 83). So two appIds that both have a namespace called `application` share one
    `ApolloNotificationMessages`, a plain `TreeMap` (`ApolloNotificationMessages.java:30-31`). Two polling threads
    can run `get`-then-`put` on the map (lines 290-295), `mergeFrom` on the `TreeMap`, and `clone()` while the other
    thread merges (line 248). Not testable without the HTTP long-poll loop.
  - `GrayReleaseRulesHolder.mergeGrayReleaseRules` runs on the scan thread and on the release-message thread with a
    snapshot of the rules (`GrayReleaseRulesHolder.java:211`) and "id comparison to avoid synchronization"
    (line 225). Two merges of the same branch from one stale snapshot can both add their rule and both remove the
    same old one (lines 227-229). That leaves two rules for one branch, and lookups return the older release first
    (line 144, ascending rule id). The next scan, every 60 s by default, removes the extra rule. Not tested: the
    entity classes pull in JPA, Hibernate, Spring Data and apollo-audit, and the merge parses rule JSON with Gson
    inside the scenario.
  - `ReleaseMessageServiceWithCache`: `maxIdScanned` can move backwards when the scan thread and `handleMessage`
    merge at the same time (`mergeReleaseMessage` sets it to the merged id). The next message with a gap reloads
    from the database, so no message is lost.
- Classic nondeterminism: in `PropertiesConfigFileTest` scenario 2 (two concurrent changes) the classic checker printed
  "Cannot reproduce the interleaving: cannot walk along the given interleaving path" four times before it timed out.
- A first compile failed: `const val KEY` was declared twice (a copy of `DefaultConfigTest` named
  `DefaultConfigReaderTest`). That test was then deleted without being run, to save the budget for the finding
  tests.
- `upstream/` (sparse clone) was deleted after use. `upstream-dl/` keeps the apollo-core sources jar and the
  apollo-java `main` copies used for the comparison.
