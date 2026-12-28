# apollo — verification (apollo-client 2.5.0 = apollo-java tag v2.5.0, 04176ca6)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `PropertiesConfigFile.getContent()` returns `null` during a release; its first read can cache the old content (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `PropertiesConfigFile`/`AbstractConfigFile` (2.5.0 and apollo-java `main`); production threads; classic re-run of the `null` test: FAIL; new real-thread test of the stale cache: shown, and it lasts until a release with different properties; contract (Javadoc, user guide, maintainer's comment); upstream |
| F2 `CachedCompositePropertySource` keeps the previous release's names (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source (apollo + Spring `CompositePropertySource`); classic re-run: FAIL; contract (user guide §1.2.4.6); apollo-java #88 / PR #121 compared; `main` unchanged; opt-in option |
| G1 sc/jmm "execution has hung" on `change(2) ‖ change(3)` (tool gap) | genuine, L26 | Thread dumps of both logs |
| G2 `sc` passes random scenario 5 of `CachedCompositePropertySourceTest` that `classic` fails (tool gap) | **genuine false pass, L23** (open remainder of the experimental change, not a regression) | Reduced to `tests/ToolGapScRealTimeOrderTest.kt` (that exact scenario): `sc` PASS (exhausted, 23 invocations), `classic` FAIL with a real-time violation; cause found in `lincheck-src` |
| G3 jmm `ConcurrentModificationException` in `WritesBeforeOrder.compute` (tool gap) | genuine, same defect as jeecgboot G2 (new, not catalogued) | Stack and context in the log; no re-run |

Both findings fail under the classic checker, involve only `AtomicReference`/`volatile` accesses and are plain
interleavings. No shape of addendum B1 or B3 is involved: the objects under test are created per invocation, the
racing fields belong to the library classes, and the static singletons the client touches (`ApolloInjector`,
`Tracer` with a null producer) do not influence the results. No log of either finding contains `VerifyError`,
`Failed to retransform` or replay errors.

## F1. PropertiesConfigFile.getContent() returns null during a release, and its first read can cache the previous release's content until the next release

**Source** (`sources/com/ctrip/framework/apollo/`, identical to apollo-java `main` b2299494 except formatting,
checked with a GET of the three files).
- `PropertiesConfigFile.getContent()` (lines 52-57): `m_contentCache.get()` at line 53; if `null`,
  `m_contentCache.set(doGetContent())` at line 54; returns a second `m_contentCache.get()` at line 56. `doGetContent()`
  reads `m_configProperties` in `hasContent()` (line 78) and at line 65, and renders it with
  `PropertiesUtil.toString` (`Properties.store`, then the date comment is cut). No lock.
- `AbstractConfigFile.onRepositoryChange(appId, namespace, props)` (lines 105-130) is `synchronized`: equal properties
  return at line 106; `oldValue = getContent()` (line 112); `update(newProperties)` (line 114) =
  `m_configProperties.set` + `m_contentCache.set(null)` (`PropertiesConfigFile.java:47-48`); `getSourceType()`
  (line 115); `newValue = getContent()` (line 117); `fireConfigChange` (line 127).
- `m_contentCache` is an `AtomicReference`: every access is a volatile `get`/`set`. The agent's test comment and
  explanation called the store at line 54 a "plain set"; it is an unconditional `AtomicReference.set` (corrected in
  `explanations/F1.md`). The race is a check-then-act, not a reordering.
- **Null return**: the reader's line 53 sees the cached text, the release passes line 48, and the reader's line 56
  runs before line 117 has stored the new text → `null`. Possible on every release.
- **Stale cache**: a reader that finds the cache empty and reads the old properties at line 65 before line 47 stores
  its rendering at line 54 after line 48. If that store lands after line 117, it overwrites the new text; if it lands
  between line 48 and line 117, line 117 returns the old text, and the release's change event says old = new = old
  text. Afterwards nothing clears the cache until a release with *different* properties (an equal one returns at
  line 106). The cache is empty before `update()` only before the file's first read: the constructor does not fill it,
  and every `getContent()` and every release (line 117) does. So this half needs the first read of a file to overlap
  the first release; the `null` half needs no such timing.

**Threads in production.** Releases reach the file from the client's own thread: `RemoteConfigRepository` runs
`sync()` on the static single-thread scheduled pool `Apollo-RemoteConfigRepository` (lines 92-93), both for the periodic
refresh (line 144) and for long-poll notifications (`onLongPollNotified`, line 371); `sync()` calls
`fireRepositoryChange` (line 169), `LocalFileConfigRepository.onRepositoryChange` forwards it (line 145), and
`AbstractConfigRepository.fireRepositoryChange` (lines 67-76) calls the file's `onRepositoryChange`. `getContent()`
runs on application threads: `DefaultConfigManager.getConfigFile` (lines 93-113) returns one `PropertiesConfigFile`
per app, namespace and format to every caller (`DefaultConfigFactory.java:107-108` creates it). The tests match this:
one changer, one reader.

**Contract.** `ConfigFile.java:26-30`: "Get file content of the namespace / @return file content, {@code null} if
there is no content" — `k=1` and `k=2` are both content. User guide
(`docs/en/client/java-sdk-user-guide.md:550`, apolloconfig/apollo@8e025b1d): "The API approach is flexible, fully
functional, configuration values are updated in real time (hot release)". In apollo-java #63 the maintainer
(nobodyiam, 2024-05-12) tells a user that `Config` and `ConfigFile` are updated independently and to read
`ConfigFile.getContent()` from the `ConfigFileChangeListener` to get consistent data; the stale cache breaks exactly
that.

**Evidence.**
- `FindingPropertiesConfigFileNullContentTest.classic` re-run: FAIL in 102.2 s (`out/verify-logs/`), the agent's result.
  Trace (also in `out/logs/…classic.log`): T1's line 53 reads `"k=1\n"`; T2 runs lines 106-114 and, at line 117, reads
  the empty cache and starts rendering; T1's line 56 reads `null`; T2 then stores `"k=2\n"`; the post `getContent()`
  returns `"k=2\n"`.
- The stale half: the agent's `sc`/`jmm` traces (`FindingPropertiesConfigFileStaleContentTest`) show T1 reading the
  empty cache and the old properties, T2's whole release (old text cached, `update()`, `"k=2\n"` cached), then T1's
  `set("k=1\n")`; the post read returns `"k=1\n"`. Its `classic` run timed out at 120 s. Instead of a longer classic
  run I wrote `tests/FindingPropertiesConfigFileStaleRealThreadsTest.kt`: real threads, no Lincheck. The interleaving
  is forced through two callbacks the test owns and the library calls inside the racing methods: the repository's
  `Properties` object holds the reader at the start of `store()` (after line 65, before line 54, outside the
  `Properties` monitor), and the repository's `getSourceType()` holds the changer at line 115. A pause there is what a
  preemption does; no library code is changed. Run `realThreads`: PASS in 2.6 s — the test asserts the stale values
  and prints them:
  - A (release completes during the reader's rendering): right after the release `getContent()` = `"k=2\n"`; the
    reader returns `"k=1\n"`; the listener gets `k=1\n -> k=2\n`; then `getContent()` = `"k=1\n"` three times while
    `asProperties().k` = `2`; the same release delivered again: still `"k=1\n"`; release `k=3`: `"k=3\n"`.
  - B (reader's store between line 48 and line 117): the reader returns `"k=1\n"`, the listener gets
    `k=1\n -> k=1\n`, later `getContent()` = `"k=1\n"`, `asProperties().k` = `2`.

**Upstream.** Not found. Searches of apolloconfig/apollo and apollo-java issues and pull requests for
`PropertiesConfigFile`, `getContent`, `ConfigFile concurrent` return apollo#4545 and apollo-java#63, both about the
separate update of `Config` and `ConfigFile`, not this race. Unchanged on apollo-java `main` (b2299494, 2026-11-28).

**Severity: high.** The core read of a `.properties` namespace file returns `null` during a release, and after a race
with the first read returns the previous release's content until the next release with different properties, while
the change event already announced the new content (or, in B, announced the old content as the new one).

## F2. CachedCompositePropertySource keeps the property names of the previous release when a change notification lands during getPropertyNames()

**Source.** `CachedCompositePropertySource.java`: `private volatile String[] names` (line 30); `getPropertyNames()`
(lines 37-43) reads `names` (line 38) and, if `null`, stores `super.getPropertyNames()` (line 40), Spring's
`CompositePropertySource.getPropertyNames()` (`CompositePropertySource.java:80-90`, the union of the sources' names);
`addPropertySource` registers the composite as a `ConfigChangeListener` on every `ConfigPropertySource` (lines 46-51);
`onChange` sets `names = null` (line 64). A notification between the computation and the store at line 40 is lost:
the store writes the old names after the clearing. Volatile accesses only, a plain interleaving.

**Threads in production.** The option `apollo.property.names.cache.enable` (default `false`, `ConfigUtil.java:71`)
makes `PropertySourcesProcessor.java:99-100` and `ApolloApplicationContextInitializer.java:145-146` build this class.
`DefaultConfig.onRepositoryChange` publishes the new properties (`DefaultConfig.java:288`) before it fires the change
(line 262), and `AbstractConfig.notifyAsync` runs `onChange` on the static `Apollo-Config` pool
(`AbstractConfig.java:496-514`). `getPropertyNames()` runs on Spring's threads (Spring Boot's binder enumerates the
names for `@ConfigurationProperties`, the use case the option exists for). The test's `SnapshotPropertySource`
publishes the key set and then calls `onChange`, the same order; `ConfigPropertySource.getPropertyNames()` likewise
reads the `Config`'s current snapshot (`ConfigPropertySource.java:44-50`). The race is entirely in the class under test.

**Contract.** User guide §1.2.4.6 (`docs/en/client/java-sdk-user-guide.md:339`, apolloconfig/apollo@8e025b1d): "This
configuration can be turned on to significantly improve startup speed, and the cache will be automatically cleared
when the configuration changes, default is `false`." Spring `EnumerablePropertySource.java:77-81`: "Return the names of
all properties contained by the {@linkplain #getSource() source} object". The source comment at line 63: "clear
property names cache if any sources has changed".

**Evidence.** `FindingCachedCompositeStaleNamesTest.classic` re-run: FAIL in 23.5 s (`out/verify-logs/`). Trace: T1
reads `names` → `null`, computes `[a]`, switch; T2's `update(2)` (keys `[a, b]`, `names = null`); T1 stores `[a]`;
results `names(): a ‖ update(2)`, then `names(): a` (sequentially `a,b`). The agent's `sc` and `jmm` runs fail the
same way; the agent's `CachedCompositePropertySourceTest.classic` fails random scenario 5 and minimizes to this shape.

**Upstream.** Not found. apollo-java #88 reported the same symptom (`@ConfigurationProperties` misses added and removed
keys with the names cache on); the maintainer found another cause (listener de-duplication by `equals` in the Spring
Cloud bootstrap's double context) and fixed it in PR #121 (merged 2026-02-19), which 2.5.0 contains
(`containsListenerInstance`, `AbstractConfig.java:104`). His workaround there, turning the cache off, also avoids
this race. `CachedCompositePropertySource` is unchanged on apollo-java `main` (b2299494).

**Severity: high**, with the option on (it is off by default). A change notification's invalidation is lost and the
class's one operation returns the previous release's names until the next change: an added key stays invisible to
name enumeration and a removed one is still listed. Values of known keys are still read live
(`CompositePropertySource.getProperty`).

`explanations/F2.md` and `stories/F2.json` were checked against the source and the log; no change was needed.

## Tool gaps

### G1. sc/jmm "The execution has hung" on two serialized calls of a long synchronized method — genuine, L26

Dumps only. `DefaultConfigConcurrentChangeTest.sc.log`: thread 0 has finished and idles (`LockSupport.park` in
`Thread.run`); thread 1 runs `ArrayList$Itr.next` inside `Injections.lock`, called at the monitor of `Properties.equals`
(`DefaultConfig.java:246`). `…jmm.log`: thread 0 runs `HashMap.getNode` inside `Injections.unlock` at the end of the
synchronized method (`DefaultConfig.java:265`); thread 1 waits in `Injections.lock` for that monitor. No thread waits
for something that cannot come: the 30 s invocation timeout (`DEFAULT_INVOCATION_TIMEOUT_MS`,
`LincheckSettings.kt:947`) fires while a thread is in the checker's lock bookkeeping, where each non-reentrant
acquisition copies the graph and runs a full consistency check (`canAppendLockResponse`, `EventStructure.kt:1297-1306`).
Same signature as jeecgboot G1; no `retransformClasses` frame, so not L33. The agent's placement is right.

### G2. sc passes a scenario that classic fails — genuine false pass, L23 (open remainder of the experimental change)

**Reduction.** `tests/ToolGapScRealTimeOrderTest.kt`: random scenario 5 as one custom scenario
(`update(2)`; `names(), names()` ‖ `names(), update(3)`; `update(2)`), the same fixture, minimization off.
- `sc`: PASS in 36.8 s, "No failure found: 1 scenario, 23 invocations …; exploration exhausted"
  (`out/verify-logs/ToolGapScRealTimeOrderTest.sc.log`).
- `classic`: FAIL in 19.4 s (`…classic.log`): T1 `names(): a,b`, `names(): a,b [1,2]`; T2 `names(): a,b`,
  `update(3)`. The `[1,2]` clock says T1's second call started after T2's two operations had completed. Interleaving:
  T1 reads `names = null` and computes `[a, b]`; T2 runs `names()` (computes and stores `[a, b]`) and `update(3)`
  (keys `[a, c]`, `names = null`); T1 stores its stale `[a, b]` and its second `names()` returns it. Without the
  real-time constraint the results have a witness (T1's two calls and T2's `names()` before `update(3)`); with it they
  have none. This is a false pass of `sc`, and the bug it misses is F2.

**What Lincheck does** (`lincheck-src/`, the kit's experimental build). Since the experimental change (`experimental build`),
`patchResultsClock` (`EventStructureStrategy.kt:369-414`, called at line 184 after each consistent execution) sets
each actor's clock to its causality clock joined with the actors that completed before it started in **one** witness
order of the execution: `eventStructure.sequentialConsistencyWitness()` (line 388; `RealTimeOrder.kt:29-42`: under SC
the consistency check's execution order, i.e. the order of the run or a topological sort of it
(`ExecutionOrder.compute`, `ExecutionOrder.kt:171`); `null`, hence causal clocks only, when none is found) and
`completedActorsOnStart` (`RealTimeOrder.kt:55-71`). The exploration, though, branches only on reads-from choices: a
response is created for each pair of a read request and a write it can read (`addBinarySynchronizedEvents`,
`EventStructure.kt:980`), while a write is added without alternatives (`addWriteEvent` → `addSendEvent` → `addEvent`,
lines 1434, 1104, 1092). The failing interleaving above and a benign one — T1's store and T1's second `names()` before
T2's `names = null` — have the same reads-from graph (T1 reads the initial `null` and keys `[a, b]`, then its own
store; T2's `names()` reads the initial `null` and keys) and differ only in the coherence order of two writes to
`names` that no read observes. Each explored execution runs once and is checked with one witness, so the real-time
order of the failing interleaving is never checked.

**Catalogue.** L23 is listed as fixed in `GUIDE-RUN3.md` §1, but the fix's own record says "fixed; only one
interleaving per execution is checked under jmm" (`the experimental run`); under `sc` it is the same, since
there too each execution has one witness. So this is L23's open remainder, not a regression and not a new defect.
Addendum B2 ("an `sc` PASS is weaker than a `classic` PASS") still holds. `jmm` was not run.

### G3. jmm ConcurrentModificationException in WritesBeforeOrder.compute — genuine, same defect as jeecgboot G2

From the log (`out/logs/DefaultConfigTest.jmm.log`), no re-run: `LinkedHashMap$LinkedHashIterator.nextNode` ←
`WritesBeforeOrder.compute(WritesBeforeOrder.kt:99)` ← `JmmConsistencyChecker.findInconsistency(JmmConsistencyChecker.kt:112)`
(the call `execution.writesBeforeOrder.compute()`) ← `ExtendedExecutionImpl.checkConsistency(ExtendedExecution.kt:248)` ←
`EventStructure.checkConsistency(EventStructure.kt:388)` ← `EventStructureStrategy.runNextExploration(EventStructureStrategy.kt:181)`,
the check that follows `super.runInvocationImpl()`. Below the checker this is jeecgboot G2's stack (there through the SC
checker). As established there, nothing in that loop modifies `relations`, so the modification comes from a test thread
that outlived the invocation timeout and still adds events. The context fits: random scenario 2 (two concurrent
`change()` calls on `DefaultConfig`, the slow lock path of G1), 116.7 s into the run with the 30 s default invocation
timeout; the `sc` run of the same scenario ended in an unfinished minimization. The same family as zxing G1 (there in
`SnapshotTracker.restoreValues`). Not in `data/lincheck-issues.json`.

## Runs (6 `hunt-*` calls, logs in `out/verify-logs/`)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/apollo` | compiled 12 files (the agent's 10 + the two new tests) |
| 2 | `hunt-run … FindingPropertiesConfigFileStaleRealThreadsTest realThreads 120` | PASS, 2.6 s (stale values asserted and printed) |
| 3 | `hunt-run … FindingCachedCompositeStaleNamesTest classic 120` | FAIL, 23.5 s |
| 4 | `hunt-run … ToolGapScRealTimeOrderTest sc 120` | PASS, 36.8 s (23 invocations, exhausted) |
| 5 | `hunt-run … ToolGapScRealTimeOrderTest classic 120` | FAIL, 19.4 s (real-time violation) |
| 6 | `hunt-run … FindingPropertiesConfigFileNullContentTest classic 120` | FAIL, 102.2 s |

Files written or changed: `tests/FindingPropertiesConfigFileStaleRealThreadsTest.kt`, `tests/ToolGapScRealTimeOrderTest.kt`,
`explanations/F1.md` (store at line 54 is an `AtomicReference.set`, not a plain one; real-thread results added),
`VERIFY.md`, `verdicts.json`. `stories/F1.json` and `stories/F2.json` pass `--check-story` unchanged (0 problems).
