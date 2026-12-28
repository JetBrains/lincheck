# FasterXML/jackson-databind — com.fasterxml.jackson.core:jackson-databind:2.23.0

JDK 17. Every run after the first `FindingLRUMapClearTest` run used `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1`
(see Tool gaps). 10 `hunt-*` calls in total: 1 fetch, 3 compiles, 6 `hunt-run-class`.

## Scope
The repository's only hand-written concurrent structure is `util.internal.PrivateMaxEntriesMap`, a copy of
ConcurrentLinkedHashMap 1.4. It has a `ConcurrentHashMap` for the data, `lazySet`-written read buffers,
a `ConcurrentLinkedQueue` write buffer and a drain status, and its eviction deque is guarded by a `tryLock`.
`util.LRUMap` wraps it, and Jackson's type, deserializer, serializer and root-name caches are LRUMaps.
Tested:

- `LRUMap` through the API Jackson uses (`put`/`putIfAbsent`/`get`/`clear`). Contract: "Is thread-safe and does NOT
  require external synchronization" (`LRUMap.java:22`).
- `PrivateMaxEntriesMap` through the rest of its `ConcurrentMap` API (`remove`, `remove(k, v)`, `replace`,
  `replace(k, old, new)`). These walk the alive → retired → dead states of an entry. The class Javadoc says it
  implements "all of the *optional* methods of the Map" (`PrivateMaxEntriesMap.java:72-74`), and the package Javadoc calls it
  "thread-safe".
- `ser.SerializerCache` with its lock-free read-only snapshot `ser.impl.ReadOnlyClassToSerializerMap`, published
  through an `AtomicReference`.

The capacity was never reached in any test. When entries are evicted, the map is not linearizable even
under SC. Eviction is amortised over later drains, and a `get` returns the value of an entry that it evicts during
its own drain. So eviction was left out (BY-DESIGN by code reading, not run). By code reading, under the relaxed
model the drain-status protocol (`lazySet(REQUIRED)` at line 369 against `lazySet(PROCESSING)` and the `poll` at
lines 380 and 441) can also leave a task waiting with status `IDLE`. That only delays eviction until a later write
or a few reads later (`READ_BUFFER_THRESHOLD = 4`), and the class promises nothing about eviction timing, so it is not a candidate.

Left out:
- `deser.DeserializerCache` needs a `DeserializationContext` and a `DeserializerFactory`, i.e. a whole `ObjectMapper`
  with static singletons. Its own concurrency is a `ReentrantLock` around a `HashMap` plus an LRUMap, and F1
  affects its `flushCachedDeserializers()`.
- `util.RootNameLookup` is a get-compute-put wrapper over an LRUMap that needs a `MapperConfig`. A duplicate
  computation is harmless.
- `type.TypeFactory._typeCache` is an LRUMap that needs reflective type resolution. F1 affects its `clearCache()`.
- `introspect.POJOPropertiesCollector`/`BasicBeanDescription` use volatile `_collected` and `synchronized` (fixed for
  databind#6227). `AnnotatedClass._fields/_memberMethods/_creators` are lazily set plain fields. All of them need a
  full `MapperConfig` and reflection, so they were not tested.
- Racy plain fields that hold immutable objects were checked by reading, and are safe by final-field semantics:
  `PropertyName._encodedSimple` (a `SerializedString` with a final `_value`; its caches are volatile since
  jackson-core 2.18) and `BeanPropertyWriter._dynamicSerializers` (a `PropertySerializerMap` with final fields).
  `EnumDeserializer._lookupByToString` and the key-deserializer resolvers are volatile or synchronized.
- Not tested: `DateTimeSerializerBase._reusedCustomFormat` (`AtomicReference` borrowing of a `DateFormat`) needs a
  `JsonGenerator`.

First-run copies: Caffeine finding F05 (a release store under a biased `synchronized`) is absent here.
`PrivateMaxEntriesMap` changes values only by CAS on the `Node` (`AtomicReference`) and through
`ConcurrentHashMap`. The second-run `clhm` repository tests the original ConcurrentLinkedHashMap, which has the same
`clear()` as F1 (ben-manes/concurrentlinkedhashmap master cc3e11603e).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LRUMapTest | com.fasterxml.jackson.databind.util.LRUMap | put, putIfAbsent, get, clear; 8 random scenarios × 1000 (2×2, +1, +1) | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| FindingLRUMapClearTest | com.fasterxml.jackson.databind.util.LRUMap | custom: put(2,1) ‖ put(3,2); clear(); get(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| PrivateMaxEntriesMapTest | com.fasterxml.jackson.databind.util.internal.PrivateMaxEntriesMap | put, get, remove, remove(k,v), replace(k,v), replace(k,o,n); 4 custom scenarios × ≤500 | not run | not run | PASS | NO-FINDING |
| SerializerCacheTest | com.fasterxml.jackson.databind.ser.SerializerCache (+ ser.impl.ReadOnlyClassToSerializerMap) | typed/untyped add, shared lookup, snapshot lookup, flush; `SerializerCache(8)`; 2 custom scenarios × ≤500 | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `LRUMap.clear()` leaves an entry whose `put` has already returned — BUG-SC
- Test: `tests/FindingLRUMapClearTest.kt`, logs: `out/logs/FindingLRUMapClearTest.{classic,sc,jmm}.log`.
  The random `LRUMapTest` found a two-thread variant: `out/logs/LRUMapTest.classic.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (`LRUMap(4, 100)`, the same table in all three reports):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 1): null | put(3, 2): null |
  | clear(): void | |
  | get(2): 1 | |

  Both `put` calls returned before `clear()` started, so `get(2)` must return `null`.
  The `LRUMapTest` variant: `put(3, 1): null` ‖ `get(3): 1; clear()`, then `putIfAbsent(3, 1): 1`.
  The `get` saw key 3 before `clear()`, and the key is still there afterwards.
- Explanation (`PrivateMaxEntriesMap.java`):
  1. `put` stores the node in the `ConcurrentHashMap` `data` at once (line 655). It then calls `afterWrite`, which
     queues an `AddTask` in `writeBuffer` and calls `tryToDrainBuffers` (lines 367-371).
  2. If another thread holds `evictionLock`, the `tryLock` fails (line 378) and the task stays queued.
  3. The holder's drain stops at its last `writeBuffer.poll()` returning `null` (line 441) before `unlock()`
     (line 384). So a task queued in that window outlives both `put` calls. In the classic trace, Thread 1's whole
     `put(2, 1)` runs after Thread 2's `compareAndSet(PROCESSING, IDLE)` (line 383), inside its `unlock()`.
  4. `clear()` takes the lock and removes from `data` only the nodes it polls from the eviction deque (lines
     579-581). Only after that does it run the pending write tasks (lines 591-592).
  5. `AddTask.run` links the node into the deque (line 519), and nothing removes it from `data`.

  No relaxed-memory behaviour is involved: one thread switch inside the drain is enough, and `classic` shows it on
  the real classes.
- Contract: `LookupCache.java:64-67` says `clear()` is the "Method for removing all contents this cache has".
  `LRUMap.java:22` says it "Is thread-safe and does NOT require external synchronization".
  `PrivateMaxEntriesMap` implements `ConcurrentMap` (lines 72-74 and 89-90), and `Map.clear()` says "The map will be
  empty after this call returns."
  Jackson calls it without external locking from `TypeFactory.clearCache()` (`TypeFactory.java:285-297`, to drop
  types that retain `Class` objects) and from `DeserializerCache.flushCachedDeserializers()`
  (`DeserializerCache.java:128-137`). Both are called by `ObjectMapper.clearCaches()`, which "may be useful to avoid
  class-loader memory leaks when reloading applications" (`ObjectMapper.java:4877-4890`). That is the quiescent case
  of the minimized scenario: the task left by the last unlucky `put` waits until the next `put`, or the next `get`
  that finds an entry, so a `clearCaches()` at that point keeps the entry.
  `SerializerCache.flush()` is not affected, because every access to its LRUMap holds the `SerializerCache` monitor.
- Hardware: not needed, because this is an interleaving bug. `classic` runs the real classes on the JVM and
  reproduces it, and so do `sc` and `jmm`.
- Upstream: not found in jackson-databind issues or PRs (searched "PrivateMaxEntriesMap", "LRUMap clear",
  "clearCache", "flushCachedDeserializers"; #4953 added `clearCaches()` for class-loader leaks).
  The ConcurrentLinkedHashMap tracker (52 issues and PRs) has nothing on `clear()`.
  `clear()` is unchanged on `2.x` (9b133b41bf) and `3.x` (82ae517864) as of 2026-12-08.
  Caffeine's `BoundedLocalCache.clear()` runs the pending writes first and then removes every node of `data`, which
  is the obvious fix.
- Confidence: high that the behaviour is real; the impact is limited. The window is short: between a drain's last
  `poll` and its `unlock`, or between a concurrent `put`'s queueing and `clear()`. The entry that survives is a
  correct, live entry, which stays until it is evicted.

## Tool gaps and limitations met
- **Bounded loops of more than about 50 iterations are reported as hangs.** On this 8-CPU machine
  `PrivateMaxEntriesMap` has 4 read buffers of 16 slots (`NUMBER_OF_READ_BUFFERS = Math.min(4, ceilingNextPowerOfTwo(NCPU))`, line 141), and
  `clear()` sets all 64 slots to null (lines 585-587). In the first run of `FindingLRUMapClearTest`, all three
  checkers reported `clear(): <hung>` ("livelock due to non-terminating loops" after 51 iterations); `sc` and `jmm`
  added "Non-determinism found". Those logs were overwritten by the rerun with `-XX:ActiveProcessorCount=1`
  (1 buffer, 16 slots), which found F1 with all three checkers.
  The same limit stopped the first `SerializerCacheTest` (`SerializerCache(100)`): `ConcurrentHashMap.Traverser`
  walked a 64-slot table while `ReadOnlyClassToSerializerMap` built its snapshot. `classic` reported a hang in the
  single-threaded initial part, and so did `sc` (`out/logs/SerializerCacheTest.{classic,sc}.log` are from that run).
  `SerializerCache(8)` (8 slots) passed `jmm`. This matches the loop detector's "stuck" bound of 50 noted under L26.
- **`jmm` crash while reporting that hang:** `IllegalStateException: Inconsistent executions must be filtered before
  reporting` (`Reporter.kt:368`, from `ManagedStrategy.tryCollectTrace`), in the first `SerializerCacheTest` run.
  The log was overwritten by the passing rerun.
- **Timeouts:** `LRUMapTest` `sc` and `jmm` hit the 120 s limit while still in the first of 8 random scenarios.
  Every operation runs `ConcurrentHashMap`, `ConcurrentLinkedQueue` and `ReentrantLock` internals, and `clear()`
  loops (L26). `classic` finished in 68 s. That is why the other classes use custom scenarios only.

## Notes
- Keys start at 2 because of the hash-code-1 pitfall. Class keys in `SerializerCacheTest` are class literals, and
  their names are warmed up in a static initialiser so that `Class.name` is not filled in by native code during a
  scenario.
- `FindingLRUMapClearTest.jmm` fails as an invalid result, not by an assertion. The guide asks for an assertion only
  for relaxed-memory findings, and this one fails under all three checkers.
- The `jmm` passes of `PrivateMaxEntriesMapTest` and `SerializerCacheTest` cover only their custom scenarios, with at
  most 500 executions each; `sc` and `classic` were not run for them (a `jmm` pass needs neither).
