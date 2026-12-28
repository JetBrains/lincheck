# spring-projects/spring-boot — verification of the third run

Artifacts: `org.springframework.boot:spring-boot:4.2.0`, `spring-boot-micrometer-metrics:4.2.0` (JDK 17).
All four candidates are plain check-then-act races (all accesses are atomics, `volatile` or concurrent collections),
so nothing here depends on Lincheck's relaxed memory model; herd7 and jcstress do not apply.
The three source files are unchanged on `main` today (raw files diffed against `sources/`: only the licence header
differs).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `BufferingApplicationStartup` buffers more steps than its capacity (BUG-SC) | **BY-DESIGN** (judgement call; if counted: REAL-BUG, BUG-SC, low) | source lines 112–116, 152–161; both classic re-runs FAIL with the same results; commit `73131e99da` that introduced the code names the counter `estimatedSize`; upstream issues |
| F2 two concurrent `drainBufferedTimeline()` both return the same step (BUG-SC) | **REAL-BUG**, BUG-SC, low | source lines 152–161 and the JDK 17 `ConcurrentLinkedQueue.Itr` (lines 751–803); classic re-run FAIL (same trace); caller `StartupEndpoint.java:53-57`; upstream |
| F3 overlapping `Binder.bind` cache overrides leave caching enabled for good (BUG-SC) | **REAL-BUG**, BUG-SC, high | source lines 62–79, 87–113, 130–144; classic re-run FAIL; **new** single-thread test with a real `Binder`: a bound map misses a property added later; corrected the explanation's consequence; upstream |
| F4 `MaximumAllowableTagsMeterFilter` accepts more tag values than its cap (BUG-SC) | **REAL-BUG**, BUG-SC, low | source lines 83–96; Micrometer 1.18.0 `MeterRegistry.java:685-750`; `MeterRegistryPostProcessor.java:87-122`; classic re-run of the two-registry test FAIL; upstream |

## F1. `BufferingApplicationStartup` buffers more steps than its capacity

**Verdict: BY-DESIGN.** The race is real; whether it is a bug is a judgement on the contract.

Source (`sources/org/springframework/boot/context/metrics/buffering/BufferingApplicationStartup.java`):
`record` tests `this.estimatedSize.get() < this.capacity` (line 113), then calls `incrementAndGet()` (line 114) and
`events.add(...)` (line 115). Two `record` calls that both read 0 both add, so capacity 1 holds two steps.
`drainBufferedTimeline` iterates and removes (lines 154–158) and then runs `estimatedSize.set(0)` (line 159): a
`record` that incremented before line 159 and adds its event after the iterator has passed is left in the queue
uncounted, so the next step also passes the check. The agent's explanation matches the source and both classic traces.

Contract: class Javadoc lines 28–30, "Once recording has been started, steps are buffered up until the configured
capacity; after that, new steps are not recorded."; constructor line 64, "capacity the configured capacity; once
reached, new steps are not recorded." Literally violated.

Why BY-DESIGN: the commit that made the class thread safe (`73131e99da`, "Make BufferingApplicationStartup thread
safe", gh-25792, read with `GET /repos/spring-projects/spring-boot/commits/73131e99da`) replaced the strictly bounded
`LinkedBlockingQueue<>(capacity)` by this counter and named it `estimatedSize` from the start: the authors chose an
approximate count on purpose. The capacity is a memory bound of a diagnostic buffer (class Javadoc lines 32–37:
"There are several ways to keep the buffer size low"). The overshoot is bounded by the number of `record` calls that
race the check, or race the last drain, and it never grows past the next drain. This follows the first runs'
practice for capacity overshoots that the implementation knowingly tolerates (cache2k-f1, lettuce-f4); the lead may
weigh the Javadoc wording higher and count it as REAL-BUG (BUG-SC, low: a diagnostic buffer holds a few steps more
than its capacity).

Evidence: classic re-runs FAIL: `FindingStartupCapacityTest` (`step(1) ‖ step(2)`, then `snapshot(): s2,s1`) and
`FindingStartupDrainResetTest` (`step(1) ‖ drain(): ""`, then `step(2)`, `snapshot(): s1,s2`).
Upstream: not found (issue search `BufferingApplicationStartup` (19 results, none on capacity), `drainBufferedTimeline`
(0)); unchanged on `main`.

## F2. Two concurrent `drainBufferedTimeline()` calls both return the same step

**Verdict: REAL-BUG, BUG-SC, low.**

Source: the drain copies `iterator.next()` into its list (line 156) and calls `iterator.remove()` (line 157), lines
152–161. In JDK 17 the `ConcurrentLinkedQueue` iterator captures the next item when it is created or advanced
(`upstream-dl/ConcurrentLinkedQueue-jdk17u.java`, lines 751–769 and 775–793; the field comment, lines 738–743, says
it returns that item "even if it was in the process of being removed") and `remove()` only writes `l.item = null`
(lines 797–803) without telling whether the item was already taken. Two drains whose iterators both captured `s1`
both return it. Confirmed; the agent's explanation is correct (the switch inside `remove()` in the trace is not even
needed).

Contract: Javadoc lines 146–148, "Return the timeline by pulling steps from the buffer. This removes steps from the
buffer". The class was made thread safe on purpose (commit `73131e99da`, gh-25792: request-scoped beans record steps
from many threads), and the actuator calls the drain on every `POST /actuator/startup` (`StartupEndpoint.java:53-57`
in spring-boot-actuator 4.2.0), so two requests can drain at once. Before 2.4.6, `drainTo` handed each step to one
caller.

Evidence: classic re-run FAIL, `step(1)`, then `drain(): s1 ‖ drain(): s1`, same interleaving as the agent's log.
Severity low: the duplicated item is diagnostic data (a startup step shown in two responses of the `startup`
endpoint); no application state is affected. Upstream: not found; unchanged on `main`. Fix: drain with `poll()`.

## F3. Overlapping `Binder.bind` cache overrides leave a mutable property source's cache enabled for good

**Verdict: REAL-BUG, BUG-SC, high.**

Source (`SoftReferenceConfigurationPropertyCache.java`): `override()` builds an `ActiveCacheOverride` that saves
`timeToLive` and `lastAccessed` (lines 67, 133–135), clears `lastAccessed` if the saved time-to-live is `null`
(lines 68–71) and sets `timeToLive = UNLIMITED` (line 72); `close()` restores the saved pair (lines 138–142, 76–79).
`Binder.bind` wraps every bind in such an override for all sources (`Binder.java:353`). With
`T1.override, T2.override, T1.close, T2.close` (the classic trace), T2 saved T1's temporary `UNLIMITED` and restores
it last. This is deterministic once the four calls run in that order; the record's final fields that Lincheck warns
about ("Failed to get object field offset") do not matter, and the single-thread test below reproduces the effect
without Lincheck.

Correction to the agent's consequence: caching is not "never refreshed again" right away. With `timeToLive =
UNLIMITED` the cache still refreshes while `lastAccessed` is `null` (lines 109–110), and T2's restore leaves it
`null`. The first read outside a bind (line 98), e.g. a lookup of a missing name that `Environment.getProperty`
makes through the attached source (`SpringIterableConfigurationPropertySource.java:101`), stores an access time that
no later override clears (they save `UNLIMITED`, line 68). From then on the cached names are never refreshed and new
property names map to `null` (`SpringIterableConfigurationPropertySource.java:165`, line 328). I corrected
`explanations/F3.md` accordingly.

New evidence, `tests/FindingCacheOverrideImpactTest.kt` (plain JUnit, one thread, real `Binder`, no Lincheck):
`MapPropertySource` with `app.map.a=1`; the four override calls; one lookup of `app.missing`; `app.map.b=2` added;
`binder.bind("app.map", Bindable.mapOf(String, String))`. Log `out/verify-logs/FindingCacheOverrideImpactTest.impact.log`:
`nested overrides: before={a=1} after={a=1, b=2}`, `overlapping overrides: before={a=1} after={a=1}`.

Contract: `ConfigurationPropertyCaching.java:45-46`, "Override caching to temporarily enable it. Once caching is no
longer needed the returned CacheOverride should be closed to restore previous cache settings." After both overrides
are closed, caching is permanently enabled, and a user's `disable()` or `setTimeToLive(...)` is lost too. Concurrent
binds are supported use: Spring Boot aliases `applicationTaskExecutor` as the `bootstrapExecutor` for Spring
Framework's background bean initialization (`TaskExecutorConfigurations.java:203-218` at commit `1e2393b`), every
`@ConfigurationProperties` bean is bound through the one `Binder` that `ConfigurationPropertiesBinder` keeps in a
`volatile` field (`ConfigurationPropertiesBinder.java:71, 173-181`), and all `Binder.get(environment)` instances share
the attached sources' caches (`ConfigurationPropertySources.java:108-117`, `SpringConfigurationPropertySources.java:35, 52-65`).
Against: in 2017 (gh-10460) a maintainer described binding as main-thread only; the override API dates from 3.5.0
(gh-44860), when background initialization already existed.

Evidence: classic re-run FAIL (`cachingDisabled(): true`; `bind() ‖ bind()`; `cachingDisabled(): false`) and the
single-thread `Binder` test above. Severity high: `Binder.bind` returns a map without a property the source contains,
for good, and the configured caching settings are lost.
Upstream: not found (issue search `CacheOverride` (0), `SoftReferenceConfigurationPropertyCache` (0),
`ConfigurationPropertyCaching` (7, none on this)); code unchanged on `main` since gh-44860 (3.5.0).

## F4. `MaximumAllowableTagsMeterFilter` accepts more tag values than its cap

**Verdict: REAL-BUG, BUG-SC, low.**

Source: `accept` checks `contains` (line 89) and `size() >= maximumTagValues` (line 90) and then calls `add` (line 93)
on a `ConcurrentHashMap` key set (line 44). Two new values that both pass line 90 before either reaches line 93 are
both accepted. The classic trace switches inside `ConcurrentHashMap.addCount` (the key is stored, the count not yet
updated), but the plain interleaving of lines 90 and 93 gives the same outcome.

Reachability: Micrometer 1.18.0 calls `accept` only inside `synchronized (meterMapLock)` of the registry that creates
the meter (`upstream-dl/MeterRegistry-1.18.0.java`, lines 711–715), so a filter in one registry is serialized.
Spring Boot installs the same filter bean in every `MeterRegistry` bean, and only the `MaximumAllowableTagsMeterFilter`
beans in the auto-configured composite (`MeterRegistryPostProcessor.java:107-114`), and adds each registry to
`Metrics.globalRegistry` (line 119). With two or more registries, meters created through the global registry reach
the filter under a child registry's lock while meters created through the composite reach it under the composite's
lock. `FindingMaxTagsTwoRegistriesTest` (one filter in two `SimpleMeterRegistry` instances) models that wiring; the
filter-alone test calls `accept` concurrently, which a single registry never does, so it only illustrates the race.
The `uri` filters are beans, e.g. `metricsHttpServerUriTagFilter` (`WebMvcObservationAutoConfiguration.java:94-100`
at commit `1e2393b`).

Contract: constructor Javadoc line 51 (and 62), "maximumTagValues the total number of tag values that are
allowable"; class Javadoc lines 22–23, "deny a Meter.Id after a number of attempts for a given tag". No hedge.

Evidence: classic re-run of `FindingMaxTagsTwoRegistriesTest` FAIL, `register1(): true ‖ register2(): true` (both
real counters with cap 1). Severity low: the cap is exceeded by one value per racing registration and still bounds
the growth; the effect is one extra meter, metrics only. Micrometer's own `MeterFilter.maximumAllowableTags` has the
same check-then-add (agent's reading of 1.18.0 `MeterFilter.java:241-254`, not re-read).
Upstream: not found (spring-boot `MaximumAllowableTagsMeterFilter` (0); micrometer `maximumAllowableTags` (16, none on
a race)); unchanged on `main`.

## Runs made by the verifier

7 `hunt-*` calls of 10, no jcstress, no herd7 (nothing is `jmm`-only). Logs in `out/verify-logs/`.

| Call | Result |
|---|---|
| `hunt-compile` (adds `FindingCacheOverrideImpactTest.kt`) | compiled 8 files |
| `hunt-run FindingCacheOverrideImpactTest impact 120` | FAIL (expected): nested `{a=1, b=2}`, overlapping `{a=1}` |
| `hunt-run ...source.FindingCacheOverrideRestoreTest classic 120` | FAIL, same results and trace as the agent's |
| `hunt-run ...buffering.FindingStartupDoubleDrainTest classic 120` | FAIL, `drain(): s1 ‖ drain(): s1` |
| `hunt-run FindingMaxTagsTwoRegistriesTest classic 120` | FAIL, `register1(): true ‖ register2(): true` |
| `hunt-run ...buffering.FindingStartupCapacityTest classic 120` | FAIL, `snapshot(): s2,s1` |
| `hunt-run ...buffering.FindingStartupDrainResetTest classic 120` | FAIL, `snapshot(): s1,s2` |

Explanations and stories: `explanations/F3.md` corrected (consequence, new test); `F2.md`, `F4.md` and the stories
re-read against the sources and logs, unchanged; `--check-story` passes for F2, F3 and F4. `explanations/F1.md` and
`stories/F1.json` are left in place for the lead in case F1 is counted.
