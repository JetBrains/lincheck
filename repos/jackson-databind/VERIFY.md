# jackson-databind — verification (second run)

Verifier's re-check of the testing agent's candidates for `com.fasterxml.jackson.core:jackson-databind:2.23.0`, JDK 17.
Re-run logs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `LRUMap.clear()` leaves an entry whose `put` has returned (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `put`/`afterWrite`/`tryToDrainBuffers`/`drainWriteBuffer`/`AddTask.run`/`clear` read line by line; interleaving re-derived from the classic trace; real-time order of the failing scenario; contract (`LookupCache`, `LRUMap`, `Map.clear`) and the absence of any weakening in `PrivateMaxEntriesMap` and upstream CLHM; `classic`/`sc`/`jmm` re-run (all FAIL); a control without `-XX:ActiveProcessorCount=1` (classic FAIL with 4 read buffers); Jackson callers; upstream (jackson-databind 2.x/3.x, CLHM, Caffeine). |

Tool gaps of `RESULT.md` (not candidates) are classified in the last section.

## F1. `LRUMap.clear()` leaves an entry whose `put()` has already returned, when that `put` found the eviction lock held by a draining thread

**Verdict: REAL-BUG, BUG-SC, severity high.**

### Source (`sources/com/fasterxml/jackson/databind/util/internal/PrivateMaxEntriesMap.java`)

All line numbers below were read in `sources/`; the agent's numbers are correct.

- `put` (line 646) inserts the node into the `ConcurrentHashMap` `data` at once: `data.putIfAbsent(node.key, node)`
  (655); when there was no prior node it calls `afterWrite(new AddTask(node, weight))` (657) and returns `null` (658).
- `afterWrite` (367-371): `writeBuffer.add(task)` (368, a `ConcurrentLinkedQueue`), `drainStatus.lazySet(REQUIRED)`
  (369), `tryToDrainBuffers()` (370).
- `tryToDrainBuffers` (377-387): only if `evictionLock.tryLock()` succeeds (378) does it drain (380-381); in `finally`
  it CASes `PROCESSING → IDLE` (383) and unlocks (384). A failed `tryLock` returns at once: the task stays queued.
- `drainWriteBuffer` (439-447) stops at the first `writeBuffer.poll()` that returns `null` (441-443), at most 16 tasks.
  A task queued after that `poll` and before the holder's `unlock` (384) is left in the buffer by both threads.
- `clear` (574-597): under `evictionLock.lock()` (575) it removes from `data` only the nodes it polls from
  `evictionDeque` (579-582), nulls the read-buffer slots (585-587), and only then runs the pending write tasks
  (590-593). `AddTask.run` (514-522) links a still-alive node into the deque (518-519); nothing removes it from `data`.
- `get` (617-624) returns the value of whatever node `data` holds (618, 623).

So a node whose `AddTask` is still in `writeBuffer` when `clear` starts is in `data` but not in the deque: the first
loop skips it, the last loop makes it a regular live entry. Every access involved is a CAS, a volatile access or a
lock; no relaxed-memory behaviour is needed.

### The failing execution and its real-time order

`out/logs/FindingLRUMapClearTest.classic.log` (identical in `out/verify-logs/FindingLRUMapClearTest.classic.log`):

| Thread 1 | Thread 2 |
|---|---|
| put(2, 1): null | put(3, 2): null |
| clear(): void | |
| get(2): 1 | |

Both `put`s are in the parallel part; `clear()` and `get(2)` are in the post part, which starts only after both
threads have finished ("All operations above the horizontal line | ----- | happen before those below the line").
So this is the first of the two cases of the brief: **both `put` calls completed before `clear` started**, and
`get(2)` after `clear()` in the same thread must return `null`. No linearization is needed to see the violation.

The classic trace shows the interleaving: Thread 2's `put(3, 2)` takes the lock, runs its own `AddTask` (node 3 into
the deque), polls `null` (441), CASes `PROCESSING → IDLE` (383, `true`) and enters `unlock()` (384); the switch happens
inside `ReentrantLock.Sync.tryRelease` after `getState(): 1`. Thread 1's whole `put(2, 1)` runs there:
`evictionLock.tryLock(): false` (378), `result: null`. Thread 2 then finishes `unlock`. In the post part, `clear()`
polls Node#1 (key 3) from the deque, `data.remove(3, Node#1): true` (580), polls `null`, then
`writeBuffer.poll(): AddTask#2` (591), `task.run()` (592) → `evictionDeque.add(Node#2)` (519). `get(2)`:
`data.get(2): Node#2` (618), `result: 1`.

My control run without the CPU flag (`out/verify-logs/VerifyLRUMapClearLoopBoundTest.classic.log`) switches one step
earlier, right after Thread 2's `writeBuffer.poll(): null` (441); there Thread 1's `REQUIRED` makes Thread 2's CAS at
383 return `false`. The same window, the same result.

The random `LRUMapTest` (`out/logs/LRUMapTest.classic.log`, lines 356-363) shows a concurrent variant that is also
non-linearizable: `put(3, 1): null` ‖ `get(3): 1; clear(): void`, then `putIfAbsent(3, 1): 1`. `get(3)` saw the key,
so `put(3, 1)` linearizes before it, `clear()` follows `get(3)` in program order, and `putIfAbsent` runs after both
threads: it must return `null`. The trace (lines 374-392) switches after Thread 1's `writeBuffer.add` (368), before
its `tryLock`; `clear()` finds the deque empty (`loop(1 iterations)` at 579) and runs the pending `AddTask` itself.

### Contract

- `LookupCache.java:64-67`: `clear()` is the "Method for removing all contents this cache has."
- `LRUMap.java:22`: the implementation "Is thread-safe and does NOT require external synchronization".
- `PrivateMaxEntriesMap.java:72-74` ("implement all of the *optional* methods of the `Map` … interfaces") and
  `:89-90` (`implements ConcurrentMap<K, V>`); `util/internal/package-info.java:25-26` calls it a "thread-safe,
  bounded map".
- `java.util.Map.clear()` (JDK 17, `java/util/Map.java:332-333`, openjdk/jdk17u): "Removes all of the mappings from
  this map (optional operation). The map will be empty after this call returns."

Nothing weakens `clear()`. The only hedges are `LookupCache.size()` ("may be approximate", `LookupCache.java:48-49`)
and the internal comment of `PrivateMaxEntriesMap.java:92-111`: "best-effort bounding" and "The page replacement
algorithm's data structures are kept eventually consistent with the map". Both concern the eviction policy (capacity,
LRU order), not the content of the map. The original ConcurrentLinkedHashMap (upstream master,
`ConcurrentLinkedHashMap.java:52-102` and `:107-144`) has the same public Javadoc and the same internal comment, with
no Javadoc on `clear()`; its approximation does not extend to `clear()`. The bug is precisely that `clear()` uses the
eventually-consistent deque to decide what to delete from `data`.

### Checker artefacts

None. The failure is an ordinary interleaving shown by `classic`, which runs the real classes and only chooses thread
switches; the interleaving (a `tryLock` that fails while the holder is between its last `poll` and its `unlock`) is
plainly possible on a real JVM. No objects outside the scenario, no static state touched by the scenario
(`NCPU`/`NUMBER_OF_READ_BUFFERS` are constants), no reflection, no unmodelled API. Keys start at 2 (L31 avoided).

### `-XX:ActiveProcessorCount=1`

`NCPU = Runtime.getRuntime().availableProcessors()` (132) is used only by
`NUMBER_OF_READ_BUFFERS = Math.min(4, ceilingNextPowerOfTwo(NCPU))` (141); with 1 CPU,
`ceilingNextPowerOfTwo(1) = 1 << (32 - numberOfLeadingZeros(0)) = 1`, so one read buffer of 16 slots instead of four
(64 slots on this 8-CPU machine). Read buffers are not involved in the failing execution (no read is recorded before
`clear`); the flag only shortens the slot loop of `clear()` (585-587) below the checker's loop bound. The JDK classes
involved do not change semantics with the processor count (JDK 17 `ConcurrentHashMap` uses it only for the resize stride and
the counter-cell expansion limit, `ConcurrentHashMap.java:2426`, `:2621`). Confirmed by a run: `VerifyLRUMapClearLoopBoundTest` is the same scenario with
`loopBound = 500` and no CPU flag; `classic` FAILs with the same results, and its trace shows
`readBuffers.length(): 64` and `loop(65 iterations) at PrivateMaxEntriesMap.clear(PrivateMaxEntriesMap.java:585)`.
Recorded as `jvm_args: "-XX:ActiveProcessorCount=1"` for the finding's own test.

### Effect on Jackson's callers, severity

- `TypeFactory` reads and fills `_typeCache` without any lock (`TypeFactory.java:1529`, `:1594`).
  `TypeFactory.clearCache()` (`:285-297`) exists for "retention of `Class` instances via `JavaType` reference".
- `DeserializerCache` adds entries under `_incompleteDeserializersLock` (`DeserializerCache.java:266`, `:354`) but reads
  without it (`:242`, `:261`), so a reader whose `get` started a drain can be the lock holder that leaves a `put`'s task
  behind. `flushCachedDeserializers()` (`:128-137`) takes no lock; its Javadoc names "force re-construction of
  deserializers after configuration changes".
- `ObjectMapper.clearCaches()` (`ObjectMapper.java:4877-4890`) calls both and "may be useful to avoid class-loader
  memory leaks when reloading applications".
- `SerializerCache` is not affected: every access to its `LRUMap` holds the `SerializerCache` monitor
  (`SerializerCache.java:83-233`), so no `put` can meet a drain of another thread.

After the last such `put`, `drainStatus` stays `REQUIRED` and the task waits for the next write or the next `get` hit
on that cache; a `clearCaches()` in that quiescent state keeps the entry, and it then stays as a normal live entry until
LRU eviction. The map itself stays consistent (`weightedSize` 1 = one node in deque and `data`), so nothing is
corrupted. Severity **high**: a core operation does not do what it promises (a removal is lost), and for
`clearCaches()`/`clearCache()` the surviving entry is the `Class` retention, a resource leak, the method exists to
prevent. Not critical: no data is lost, duplicated or corrupted.

### Upstream (GET only, 2026-12-08)

- jackson-databind issue/PR search: "PrivateMaxEntriesMap clear" (4 hits: #5823, #3675, #3665, #3531), "LRUMap clear"
  (12, none about `clear()` keeping entries), "clearCaches" (#4953, which added `clearCaches()`). Not reported.
- `clear()` is unchanged on `2.x` (`PrivateMaxEntriesMap.java:574-597`; last change to the file 2c94ecc197,
  2025-02-13, "Fix Javadoc errors") and on `3.x` (`tools/jackson/databind/util/internal/PrivateMaxEntriesMap.java:575-598`).
- ConcurrentLinkedHashMap master: the same `clear()` (`ConcurrentLinkedHashMap.java:626-651`); its issue search for
  "clear" gives 5 unrelated issues (#5, #9, #18, #21, #45). Not reported.
- Caffeine master `BoundedLocalCache.clear()` (`:2214-2256`) applies the pending writes first (`:2227-2230`) and then
  removes every node of `data.values()` (`:2238-2248`): the fix.

### Runs (verifier)

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/jackson-databind` (adds `tests/VerifyLRUMapClearLoopBoundTest.kt`) | compiled 5 files |
| 2 | `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1 bin/hunt-run … FindingLRUMapClearTest classic 120` | FAIL, 7.8 s, `get(2): 1` |
| 3 | `bin/hunt-run … VerifyLRUMapClearLoopBoundTest classic 120` (no CPU flag, `loopBound = 500`) | FAIL, 14.6 s, `get(2): 1`, 64 read-buffer slots |
| 4 | `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1 bin/hunt-run … FindingLRUMapClearTest sc 120` | FAIL, 48.8 s, `get(2): 1` |
| 5 | `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1 bin/hunt-run … FindingLRUMapClearTest jmm 120` | FAIL, 45.1 s, `get(2): 1` |
| 6 | `HUNT_LOG_DIR=…/verify-logs/no-cpu-flag bin/hunt-run … FindingLRUMapClearTest jmm 120` (no CPU flag) | FAIL as a false hang, 18.8 s (tool gap below) |

All with `HUNT_LOG_DIR=repos/jackson-databind/out/verify-logs` (run 6 in its subdirectory `no-cpu-flag/`).

### Corrections to the agent's write-up

`explanations/F1.md`: the window is not only for "many concurrent writers"; the lock holder can be a reader whose `get`
started a drain (that is how `DeserializerCache`, whose writes are serialized, is reached); added the CPU-flag note and
the `TypeFactory`/`DeserializerCache` locking facts. `stories/F1.json`: the write buffer column is `text`, not `pending`
(it is not a CPU store buffer); the lock holder in the post part is `T1`; the final `get(2)` resets `drainStatus` to
`IDLE` through its drain. `--check-story`: 9 steps, 0 problems.

## Tool gaps reported by the agent

1. **A terminating loop of more than 50 iterations is reported as a hang** (all three checkers).
   Not one of L01–L31: **new** (also met in this run by tomcat, `RESULT.md` T4). The cause is the default
   `loopBound = 50` ("Loop-iteration bound after which execution is considered stuck",
   `lincheck-src/.../LincheckSettings.kt:767-772`, default `:846`), which L26 cites only as a cause of slowness and
   L24(b) only as the classic initial-part cut (a false PASS). Here it produces a false failure whose report says
   "non-terminating loops" without naming the bound. Log lines:
   `out/verify-logs/no-cpu-flag/FindingLRUMapClearTest.jmm.log:18` `= The execution has hung =`, `:24`
   `| clear(): <hung> |` (the 64-slot loop at `PrivateMaxEntriesMap.java:585`);
   `out/logs/SerializerCacheTest.classic.log:38` `All unfinished threads are in livelock due to non-terminating loops`,
   with the cut loop at `:260` `loop(51 iterations) at ConcurrentHashMap.Traverser.advance(ConcurrentHashMap.java:3362)`.
   Workaround: `loopDetection { loopBound = …; loopIterationsBeforeThreadSwitch = … }` (used in
   `VerifyLRUMapClearLoopBoundTest`) or fewer slots.
2. **"Non-determinism found" after that hang** (`sc`/`jmm`): **L29**. The trace-collecting replay runs the loop to its
   end and completes, so the two executions disagree:
   `out/verify-logs/no-cpu-flag/FindingLRUMapClearTest.jmm.log:16`
   `java.lang.IllegalStateException: Non-determinism found. …`, first execution `clear(): <hung>`, second execution
   (`:33`) `clear(): void`, `get(2): null`, with `loop(65 iterations) at PrivateMaxEntriesMap.clear(…:585)` (`:712`).
3. **`jmm` crash `IllegalStateException: Inconsistent executions must be filtered before reporting`** (`Reporter.kt:368`
   from `ManagedStrategy.tryCollectTrace`): **L29, a variant with a new symptom**. By code reading:
   `tryCollectTrace` builds its "Non-determinism found" message with `loggedResults.failureForReporting().toString()`
   (`ManagedStrategy.kt:329-334`); `LincheckFailure.toString()` calls `appendFailure` (`LincheckFailure.kt:32-33`), which
   throws for an `InconsistentExecutionFailure` (`Reporter.kt:368`). So when the trace replay of a failing execution ends
   inconsistent, the report itself crashes. No log line: the agent's log was overwritten by its passing re-run, and I did
   not reproduce it (it needs the first `SerializerCache(100)` configuration).
4. **`sc`/`jmm` TIMEOUT of the random `LRUMapTest`** in scenario 1 of 8: **L26** (every operation explores
   `ReentrantLock`/AQS, `ConcurrentLinkedQueue` and `ConcurrentHashMap` internals event by event).
   `out/logs/LRUMapTest.sc.log:17` and `LRUMapTest.jmm.log:17`: `status=TIMEOUT millis=120000`.

The structures the agent passed (`PrivateMaxEntriesMapTest`, `SerializerCacheTest`, `jmm` only, custom scenarios) were
not re-run; they carry no candidate.
