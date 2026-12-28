# spring-projects/spring-boot — org.springframework.boot:spring-boot:4.2.0, spring-boot-micrometer-metrics:4.2.0 (spring-boot-actuator:4.2.0 fetched for reading)

## Scope
JDK 17 (Spring Boot 4 targets Java 17). Published artifacts of the newest release, 4.2.0 (tag `v4.2.0`, commit
`3a36e91f4d92d2e5986092baf8fa1e4848098f01`), with their Maven dependencies (Spring Framework 7.1.0, Micrometer 1.18.0,
commons-logging 1.3.5). The survey read the sources of the pinned commit `1e2393bdd5d150bbc9b8defdcc8385f798785c3c`
(sparse clone of the production `src/main` trees of `core/`, `module/`, `loader/`, `cli/`, `buildpack/`: 3,680 Java
files). The tested classes are identical in 4.2.0 and at the pinned commit apart from the licence header, which is one
line longer upstream; line numbers below are those of the 4.2.0 sources jar (`sources/`).

Survey: the grep of `GUIDE-RUN3.md` §2 (with `Condition` replaced by `newCondition|\.await\(`, because Spring's
`@Conditional` classes swamp the plain word) over the production trees. Spring Boot is an application framework: almost
all of its concurrency is a `ConcurrentHashMap`, a `volatile` field written once, or a `synchronized` block around
startup-time state. No relaxed access mode (`lazySet`, `setRelease`, `VarHandle`, `Unsafe`) appears anywhere in the
production code, so nothing here can differ between `sc` and `jmm` except through plain fields, and the only plain
shared fields found (`BufferingApplicationStartup.startTime` and `filter`) are configuration written before recording
starts. The classes with their own coordination logic are listed in the inventory. Four were tested, at the class
level, with fakes only where the upstream unit tests use the same ones:

- `context.metrics.buffering.BufferingApplicationStartup` (spring-boot): the startup-step buffer behind the actuator
  `startup` endpoint. Made thread safe on purpose in 2.4.6 (commit `73131e99da`, "Make BufferingApplicationStartup
  thread safe", gh-25792: request-scoped beans record steps from many threads). CAS loop on an `AtomicReference` for
  the current step, an `AtomicInteger` size counter, a `ConcurrentLinkedQueue` of events. Built with its
  package-private constructor and a fixed `Clock`.
- `context.properties.source.SoftReferenceConfigurationPropertyCache` (spring-boot, package-private): the cache of
  every enumerable property source, overridden ("temporarily enabled") by every `Binder.bind` call. `volatile` fields,
  an override object that saves and restores the settings. Built through a subclass that replaces only the
  soft-reference storage and the clock, exactly like the upstream `SoftReferenceConfigurationPropertyCacheTests`.
- `micrometer.metrics.MaximumAllowableTagsMeterFilter` (spring-boot-micrometer-metrics): the tag-cardinality cap
  installed for `http.server.requests`/`http.client.requests`; a `ConcurrentHashMap` key set and an `AtomicBoolean`.
  Tested on its own and through two real `SimpleMeterRegistry` instances.
- `logging.DeferredLogs` with its `DeferredLog` instances (spring-boot): messages buffered before the logging system is
  ready and replayed at the switch-over; `synchronized` on the shared `Lines` buffer. Destinations are recording fakes
  of commons-logging's `Log`.

Left out (details in the inventory): everything in `spring-boot-loader` (jar-file caches, nested jar resources, the
class loader's connection reference counts) needs real jar files, native zip I/O, `java.lang.ref.Cleaner` and static
URL-handler registries; the web-server `GracefulShutdown` classes need a Tomcat/Jetty/Netty server and start their own
threads; devtools (`Restarter`, `FileSystemWatcher`, `LiveReloadServer`) is threads, sockets and the file system;
`SpringApplicationShutdownHook` locks on its class object and drives real application contexts; the actuator in-memory
repositories (`InMemoryAuditEventRepository`, `InMemoryHttpExchangeRepository`) do every access under one monitor
and lost to the four-structure budget; `CachingOperationInvoker` depends on the wall clock and soft references, and
recomputing a missing cache entry is allowed. Spring Framework (spring-core) was tested in the first run
(`repos/spring`) and is not repeated.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `o.s.b.context.metrics.buffering.BufferingApplicationStartup` | buffer | CAS loop on `AtomicReference` (current step) + `AtomicInteger` size + `ConcurrentLinkedQueue` | `tests/FindingStartupCapacityTest.kt`, `tests/FindingStartupDrainResetTest.kt`, `tests/FindingStartupDoubleDrainTest.kt` |
| `o.s.b.context.metrics.buffering.BufferedStartupStep` | state machine | `AtomicBoolean ended` + plain `ArrayList` of tags | no: one step is tagged and ended by its owner; exercised through `BufferingApplicationStartup` |
| `o.s.b.context.properties.source.SoftReferenceConfigurationPropertyCache` | cache | `volatile` time-to-live, last access and `SoftReference`; override record with `AtomicBoolean` | `tests/FindingCacheOverrideRestoreTest.kt` |
| `o.s.b.context.properties.source.SpringIterableConfigurationPropertySource` (inner `Cache`) | cache | copy-on-update snapshot published through a `volatile` field, retry on `ConcurrentModificationException` | no: idempotent rebuild of an immutable snapshot; its caching policy is the cache above |
| `o.s.b.context.properties.source.ConfigurationPropertySourcesCaching` | other (composite override) | plain list of the sources' overrides | no: delegates to the cache above, per source |
| `o.s.b.logging.DeferredLogs` / `DeferredLog` | buffer, listeners | `synchronized (lines)` around a plain `ArrayList` and the destination field | `tests/DeferredLogsTest.kt` |
| `o.s.b.SpringApplicationShutdownHook` | registry | `synchronized (SpringApplicationShutdownHook.class)`, `AtomicBoolean`, `WeakHashMap`, sleep-polling close | no: static class-level lock, `Runtime` shutdown hooks, real application contexts, `Thread.sleep` loop |
| `o.s.b.bootstrap.DefaultBootstrapContext` | registry, lazy init | `synchronized (instanceSuppliers)` around two `HashMap`s | no: every access under one lock; over the budget |
| `o.s.b.ssl.DefaultSslBundleRegistry` | registry | `ConcurrentHashMap.putIfAbsent`, `CopyOnWriteArrayList`, `volatile` bundle | no: delegates to JDK concurrent collections |
| `o.s.b.system.ApplicationTemp` | lazy init | double-checked locking with `ReentrantLock` + `volatile` path | no: creates directories on disk; correct DCL by reading |
| `o.s.b.env.ConfigTreePropertySource` (property file content) | lazy init | `ReentrantLock` + `volatile byte[]` | no: reads files |
| `o.s.b.convert.ApplicationConversionService` (shared instance) | lazy init | DCL, `synchronized` on the class + static `volatile` | no: static singleton (state survives between executions) |
| `o.s.b.context.properties.ConfigurationPropertiesBinder` | lazy init | racy idempotent `volatile` fields | no: needs an application context |
| `o.s.b.SpringApplication` (`KeepAlive`, `SingleUseSpringApplicationHook`) | state machine | CAS on `AtomicReference` / `AtomicBoolean` | no: starts a thread / a one-shot CAS |
| `o.s.b.builder.SpringApplicationBuilder` | state machine | `AtomicBoolean running`, `volatile` context | no: runs an application |
| `o.s.b.availability.ApplicationAvailabilityBean` | registry | `ConcurrentHashMap` | no: delegates to a JDK map |
| `o.s.b.autoconfigure.preinitialize.BackgroundPreinitializingApplicationListener` | latch | static `AtomicBoolean` + static `CountDownLatch` + own thread | no: static state, starts a thread |
| `o.s.b.autoconfigure.ssl.FileWatcher` | scheduler | `synchronized`, `WatchService` thread, `volatile running`, `ConcurrentHashMap` | no: file system watch service and its own thread |
| `o.s.b.autoconfigure.template.TemplateAvailabilityProviders` | cache | `ConcurrentHashMap` + `synchronized` LRU `LinkedHashMap` | no: needs environment, class loader and resource loader |
| `o.s.b.loader.net.protocol.jar.UrlJarFiles` (inner `Cache`) | cache | `synchronized` pair of `HashMap`s | no: needs real jar files (`JarFile`, native zip I/O) |
| `o.s.b.loader.jar.NestedJarFile` / `NestedJarFileResources` | other (resources) | `synchronized`, `volatile` flags, `Cleaner` | no: real files and `java.lang.ref.Cleaner` |
| `o.s.b.loader.zip.ZipContent` / `FileDataBlock` | cache, counter | static `ConcurrentHashMap` cache, `synchronized` open counts, `FileChannel` | no: static cache and file channels |
| `o.s.b.loader.net.protocol.jar.JarUrlClassLoader` (inner `Connection`) | counter | `synchronized` reference count + `ConcurrentHashMap.compute` | no: a class loader over real jar URLs |
| `o.s.b.loader.net.protocol.jar.LazyDelegatingInputStream`, `UrlJarManifest`, `nested.NestedUrlConnectionResources` | lazy init | `volatile` DCL / racy idempotent init | no: I/O; the DCL is correct by reading |
| `o.s.b.loader.nio.file.NestedFileSystemProvider` / `NestedFileSystem` | registry | `synchronized` maps, `volatile closed` | no: file systems |
| `o.s.b.actuate.audit.InMemoryAuditEventRepository` | buffer | `synchronized` ring buffer, `volatile tail` | no: every access under one monitor; over the budget |
| `o.s.b.actuate.web.exchanges.InMemoryHttpExchangeRepository` | buffer | `synchronized` `LinkedList` | no: every access under one monitor; over the budget |
| `o.s.b.actuate.endpoint.invoker.cache.CachingOperationInvoker` | cache | `ConcurrentReferenceHashMap` + `System.currentTimeMillis` | no: wall clock and soft references; recomputation is allowed for a cache |
| `o.s.b.micrometer.metrics.MaximumAllowableTagsMeterFilter` | rate limiter (cardinality cap) | `ConcurrentHashMap` key set + `AtomicBoolean` | `tests/FindingMaxTagsOvershootTest.kt`, `tests/FindingMaxTagsTwoRegistriesTest.kt` |
| `o.s.b.micrometer.metrics.autoconfigure.MeterRegistryPostProcessor` | other (deferred binding) | `volatile deferBinding` re-checked under `synchronized` | no: needs an application context; the DCL is correct by reading |
| `o.s.b.health.registry.AbstractRegistry` | registry | copy-on-write map under a monitor, published through a `volatile` field | no: correct copy-on-write by reading |
| `o.s.b.tomcat/jetty/reactor.netty.GracefulShutdown` | state machine | `volatile` flags, `CountDownLatch`, own shutdown thread, sleep polling | no: needs a server and starts its own thread |
| `o.s.b.devtools.restart.Restarter`, `filewatch.FileSystemWatcher`, `livereload.LiveReloadServer` | scheduler | threads, `ReentrantLock`, `LinkedBlockingDeque`, `AtomicInteger` | no: threads, sockets, file system (development-time only) |

## Results
Every row is one `hunt-run-class` call with a 120 s checker timeout (jmm first; sc only if jmm did not pass; classic
only if sc did not pass). Finding tests run one custom scenario with up to 10,000 invocations (2,000 for the
two-registry test); times are in seconds.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingStartupCapacityTest | org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup | capacity 1; custom: step(1) ‖ step(2); snapshot() | FAIL (7.7) | FAIL (10.9) | FAIL (9.9) | BUG-SC (F1) |
| FindingStartupDrainResetTest | org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup | capacity 1; custom: step(1) ‖ drain(); step(2), snapshot() | FAIL (8.9) | FAIL (9.9) | FAIL (9.6) | BUG-SC (F1) |
| FindingStartupDoubleDrainTest | org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup | capacity 8; custom: step(1); drain() ‖ drain() | FAIL (7.2) | FAIL (13.4) | FAIL (12.9) | BUG-SC (F2) |
| FindingCacheOverrideRestoreTest | org.springframework.boot.context.properties.source.SoftReferenceConfigurationPropertyCache | custom: cachingDisabled(); bind() ‖ bind(); cachingDisabled() | FAIL (7.4) | FAIL (7.3) | FAIL (7.6) | BUG-SC (F3) |
| FindingMaxTagsOvershootTest | org.springframework.boot.micrometer.metrics.MaximumAllowableTagsMeterFilter | cap 1; custom: accept(uri=/u2) ‖ accept(uri=/u3) | FAIL (12.6) | FAIL (9.9) | FAIL (10.5) | BUG-SC (F4) |
| FindingMaxTagsTwoRegistriesTest | MaximumAllowableTagsMeterFilter in two io.micrometer.core.instrument.simple.SimpleMeterRegistry | cap 1; custom: r1.counter(uri=/u2) ‖ r2.counter(uri=/u3) | FAIL (18.5) | FAIL (19.3) | FAIL (24.7) | BUG-SC (F4) |
| DeferredLogsTest, v1 (`out/logs/v1/`) | org.springframework.boot.logging.DeferredLogs | logA, logB, switchOverAll, delivered (any thread); 8 random × 1000 + 1 custom | FAIL (53.9) | FAIL (45.3) | FAIL (43.4) | WRONG-TEST |
| DeferredLogsTest, v2 | org.springframework.boot.logging.DeferredLogs | logA, logB (any thread), switchOverAll and delivered in one non-parallel group; 8 random × 1000 + 1 custom | not run | not run | PASS (21.9; 9 scenarios, exhausted) | NO-FINDING |

All candidates fail under plain interleavings, so no herd7 or jcstress test applies (nothing is `jmm`-only).

## Findings
All four are ordinary check-then-act races in code that was written to be used from several threads. None needs
relaxed memory.

### F1. `BufferingApplicationStartup` buffers more steps than its capacity — BUG-SC
- Tests: `tests/FindingStartupCapacityTest.kt`, `tests/FindingStartupDrainResetTest.kt`; logs:
  `out/logs/org.springframework.boot.context.metrics.buffering.FindingStartupCapacityTest.{classic,sc,jmm}.log`,
  `...FindingStartupDrainResetTest.{classic,sc,jmm}.log`. Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenarios and results (classic report; sc and jmm report the same results, with the snapshot `s1,s2` in the first):

  | Thread 1 | Thread 2 |
  |---|---|
  | step(1): void | step(2): void |
  | snapshot(): s2,s1 | |

  | Thread 1 | Thread 2 |
  |---|---|
  | step(1): void | drain(): (empty) |
  | step(2): void, snapshot(): s1,s2 | |

  Capacity 1 in both. No sequential order gives two buffered steps.
- Explanation (`sources/org/springframework/boot/context/metrics/buffering/BufferingApplicationStartup.java`):
  `record` checks `this.estimatedSize.get() < this.capacity` (line 113) and increments the counter in a separate call
  (line 114) before adding the event (line 115). In the first trace, thread 1 reads 0 at line 113, thread 2 records
  `s2` completely, and thread 1 then increments to 2 and adds `s1`. In the second trace the drain's loop
  (lines 155–158) finishes on an empty queue, thread 1 records `s1` (size 1), and the drain's
  `this.estimatedSize.set(0)` (line 159) erases that count, so `s2` passes the check too. All accesses are atomics;
  plain interleaving.
- Contract: class Javadoc, lines 28–30: "Once recording has been started, steps are buffered up until the configured
  capacity; after that, new steps are not recorded."; constructor, line 64: "capacity the configured capacity; once
  reached, new steps are not recorded." Thread safety: commit `73131e99da` "Make BufferingApplicationStartup thread
  safe" (gh-25792, 2.4.6), which replaced a `LinkedBlockingQueue<>(capacity)` drained with `drainTo` (a strict bound)
  by this code. Against the classification: the counter is named `estimatedSize`, which suggests the authors accept
  an approximate count; the Javadoc does not say so.
- Impact: the buffer exceeds the capacity by at most the number of steps that race the check (and by one per drain
  that races a recording). A memory bound for a diagnostic buffer, not a correctness property of the application.
- Hardware: not applicable (plain interleaving).
- Upstream: not found (issue/PR search for `BufferingApplicationStartup`, `drainBufferedTimeline`, `estimatedSize`);
  unchanged at the pinned commit of `main`.
- Confidence: high that it happens; medium that the maintainers treat the bound as exact.

### F2. Two concurrent `drainBufferedTimeline()` calls return the same step — BUG-SC
- Test: `tests/FindingStartupDoubleDrainTest.kt`; logs: `out/logs/...FindingStartupDoubleDrainTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | step(1): void | |
  | drain(): s1 | drain(): s1 |

- Explanation: the drain copies each element from the `ConcurrentLinkedQueue` iterator into its list (line 156) and
  removes it with `iterator.remove()` (line 157), lines 152–161. The JDK 17 iterator keeps the next element in
  `nextItem` and returns it "even if it was in the process of being removed" (`ConcurrentLinkedQueue.java`,
  lines 738–744, openjdk/jdk17u); `remove()` only stores `null` into the node's item (lines 797–803) and reports
  nothing. In the classic trace thread 2 has copied `s1` and stops inside `remove()`; thread 1 drains `s1` completely;
  thread 2 finishes and returns `s1` too. Plain interleaving.
- Contract: Javadoc, lines 146–148: "Return the timeline by pulling steps from the buffer. This removes steps from the
  buffer". The actuator calls it on every `POST /actuator/startup` (`StartupEndpoint.java:53-55` in
  spring-boot-actuator 4.2.0), so two requests can drain at once. Before 2.4.6 `drainTo` took each element once
  (commit `73131e99da` replaced it).
- Hardware: not applicable.
- Upstream: not found; unchanged on `main`.
- Confidence: high that it happens; low impact (a step reported in two responses).

### F3. Two overlapping `Binder.bind` calls leave a property source's cache enabled for good — BUG-SC
- Test: `tests/FindingCacheOverrideRestoreTest.kt`; logs:
  `out/logs/org.springframework.boot.context.properties.source.FindingCacheOverrideRestoreTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F3.md`, story: `stories/F3.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | cachingDisabled(): true | |
  | bind(): void | bind(): void |
  | cachingDisabled(): false | |

  `bind()` is what `Binder.bind` does with each source (`Binder.java:353`): `override()`, one lookup, `close()`.
  `cachingDisabled()` is true iff two lookups in a row both refresh the value.
- Explanation (`sources/org/springframework/boot/context/properties/source/SoftReferenceConfigurationPropertyCache.java`):
  `override()` saves the current `timeToLive` and `lastAccessed` into an `ActiveCacheOverride` (lines 67, 133–135),
  clears the last access when the saved time-to-live is `null` (lines 68–71) and sets `timeToLive = UNLIMITED`
  (line 72); `close()` writes the saved values back (lines 76–79, 138–142). Thread 2's override starts after thread 1's
  and saves `UNLIMITED`; thread 1 closes first and restores `null`; thread 2 then restores `UNLIMITED`. All fields are
  `volatile`; the defect is the save/restore protocol, which only works for nested (LIFO) overrides.
- Consequence (by reading, not run): `Binder.get(environment)` creates a new `Binder` each time, and all of them share
  the property sources attached to the environment (`ConfigurationPropertySources.java:108-117`) with one cache per
  source (`SpringConfigurationPropertySources.java:35, 52-63`). For a mutable source (not marked immutable,
  `SpringIterableConfigurationPropertySource.java:191-200`, e.g. `systemProperties` or an application's
  `MapPropertySource`) the property-name mappings are then never refreshed again, and later overrides no longer clear
  them either (line 68), so names added later are missing when a bind lists the source's properties.
- Contract: `ConfigurationPropertyCaching.java`, lines 45–46: "Override caching to temporarily enable it. Once caching
  is no longer needed the returned CacheOverride should be closed to restore previous cache settings." The contract
  does not say whether overrides may overlap across threads; binds on several threads happen, e.g., with Spring
  Framework's background bean bootstrap or `Binder.get(environment)` at runtime.
- Hardware: not applicable.
- Upstream: not found (searches for `CacheOverride`, `SoftReferenceConfigurationPropertyCache`); the override exists
  since 3.5.0 and is unchanged on `main`.
- Confidence: high that the setting is lost; medium on how often binds overlap in practice.

### F4. `MaximumAllowableTagsMeterFilter` accepts more tag values than its cap — BUG-SC
- Tests: `tests/FindingMaxTagsOvershootTest.kt` (filter alone), `tests/FindingMaxTagsTwoRegistriesTest.kt` (one filter in
  two `SimpleMeterRegistry` instances); logs: `out/logs/FindingMaxTagsOvershootTest.{classic,sc,jmm}.log`,
  `out/logs/FindingMaxTagsTwoRegistriesTest.{classic,sc,jmm}.log`. Explanation: `explanations/F4.md`, story:
  `stories/F4.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | accept(uri=/u2): NEUTRAL | accept(uri=/u3): NEUTRAL |

  | Thread 1 | Thread 2 |
  |---|---|
  | register1() (real counter): true | register2() (real counter): true |

  Cap 1: in any order the second value must be denied.
- Explanation (`sources/org/springframework/boot/micrometer/metrics/MaximumAllowableTagsMeterFilter.java`): `accept`
  checks `contains` (line 89), compares `size()` with the cap (line 90) and adds the value afterwards (line 93) on a
  `ConcurrentHashMap` key set (line 44). In the classic trace thread 2's `add` has stored `/u3` but not yet updated the
  map's count when thread 1 runs lines 89–93, so both pass. Micrometer 1.18.0 calls filters under the creating
  registry's own `meterMapLock` (`MeterRegistry.java:711-715`); Spring Boot installs the same filter bean in every
  registry and, for the auto-configured composite, exactly the `MaximumAllowableTagsMeterFilter` beans
  (`MeterRegistryPostProcessor.java:107-114`), and adds every registry to `Metrics.globalRegistry` by default
  (line 119). The two-registry test shows that per-registry locks do not serialize the shared filter.
- Contract: constructor Javadoc, lines 47–51: "maximumTagValues the total number of tag values that are allowable";
  class Javadoc, lines 22–23: "deny a Meter.Id after a number of attempts for a given tag".
- Impact: the cap is exceeded by at most the number of meters with new values that race at the threshold; the filter
  is a safety net against cardinality explosions, so a small overshoot is minor. Micrometer's own
  `MeterFilter.maximumAllowableTags` (1.18.0 `MeterFilter.java:241-254`) has the same code.
- Hardware: not applicable.
- Upstream: not found in spring-boot (`MaximumAllowableTagsMeterFilter`, `maximumAllowableTags`) or micrometer
  (`maximumAllowableTags` with race/thread).
- Confidence: high that it happens; low-to-medium that it matters (bounded overshoot).

## Tool gaps and limitations met
None. All three checkers agreed on every class; no crash, hang or replay error. The logs contain warnings
`[WARN] Failed to get object field offset for field arg$1` (fields of JDK lambda classes captured inside the
scenario) with no effect on the results.

## Notes
- `DeferredLogsTest` v1 was a wrong test: its `delivered()` observer read the recording destination while
  `switchOverAll()` replayed the buffered messages one by one under the `DeferredLogs` lock, which the observer does
  not take, and saw a partial replay (`switchOverAll() ‖ delivered(): b1` after `logB(1); logA(1)`). Any log
  destination sees a replay message by message; that is not a fault. v2 puts the observer and the switch-over in one
  non-parallel group; logging still runs concurrently with the switch-over. v1 logs are in `out/logs/v1/`.
- Not tested in `BufferingApplicationStartup`: `getBufferedTimeline()` concurrent with a drain can return part of the
  buffer (weakly consistent `ConcurrentLinkedQueue` copy); the parent of a step started while another thread's step is
  active is that step (Spring Framework 7.1.0 `StartupStep.java:56-57`: "The parent step is the step that was started
  the most recently when the current step was created."), so
  parent ids were kept out of the results; `addFilter` is a plain read-modify-write of the plain field `filter`
  (configuration before recording).
- `hunt-*` calls: 12 of 18 (1 fetch, 3 compiles — the first failed on a Kotlin visibility error in the test — and 8
  `hunt-run-class`). No jcstress run.
- The story files were checked with the schema function of `publish/build_findings_report.py`
  (`story_problems`, all four OK); the script itself cannot run here because `markdown_it` is not installed, so the
  tables were not rendered.
- The upstream sparse clone (`upstream/`) was deleted after the survey; `upstream-files.txt` lists the repository's
  source files at the pinned commit. `upstream-dl/` holds three reference files fetched with GET (Micrometer 1.18.0
  `MeterRegistry.java` and `Meter.java`, JDK 17u `ConcurrentLinkedQueue.java`) and the upstream unit test of the cache.
