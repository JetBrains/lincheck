# clhm — verification (second run)

Verifier's re-check of the candidates for `com.googlecode.concurrentlinkedhashmap:concurrentlinkedhashmap-lru:1.4.2`,
JDK 17, every run with `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1` (as the agent's).
Re-run logs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.
Upstream files fetched with GET for this check are in `out/verify-upstream/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `remove(key, value)` retires before unlinking: `replace` → `null`, later `get` → removed value (BUG-SC) | **REAL-BUG** (BUG-SC, high) | `remove(k, v)`/`tryToRetire`/`replace`/`get`/`ConcurrentHashMapV8.replaceNode` read line by line; the classic trace; the linearization argument; the `pinThreadHash` and CPU-flag workarounds; Javadoc, internal comment, README and design wiki; `classic` re-run (FAIL); upstream issues and `master`. |
| F4 (new, from jackson-databind's F1) `clear()` keeps an entry whose `put` has returned | **REAL-BUG** (BUG-SC, high) | 1.4.2 `clear()` compared with jackson's `PrivateMaxEntriesMap.clear()` (same code); new test `tests/FindingClearKeepsPendingPutTest.kt`; `classic`, `sc`, `jmm` run (all FAIL); contract; upstream; Caffeine's `clear()`. Explanation and story written. |
| F2 lost drain request, reader holds the lock (BY-DESIGN) | **BY-DESIGN** | Source lines and the `jmm` graph events; all three herd files re-run (JAM21 Sometimes, x86-TSO Sometimes, Arm Never, control Arm Sometimes); jcstress counts summed from the HTML report; contract "may exceed it temporarily". |
| F3 lost drain request, holder polls its own task first (JMM-SPEC-ONLY) | **SPEC-ONLY** | herd files re-run (JAM21 Sometimes, x86-TSO Never, Arm Never); the CAS between the release store and the load; contract as F2. |

Tool gaps of `RESULT.md` (not candidates) are classified in the last section.

## F1. `remove(key, value)` retires the entry before unlinking it: `replace` reports no mapping and a later `get` returns the removed value

**Verdict: REAL-BUG, BUG-SC, severity high.**

### Source (`sources/com/googlecode/concurrentlinkedhashmap/`)

All line numbers were read in `sources/`; the agent's are correct.

- `remove(key, value)` (`ConcurrentLinkedHashMap.java:764-790`): `data.get(key)` (766), `node.get()` (771),
  `contains(value)` (773), `tryToRetire(node, weightedValue)` (774), and only then `data.remove(key, node)` (775).
- `tryToRetire` (492-498) CASes `new WeightedValue<V>(expect.value, -expect.weight)` into the node (494-495):
  the retired copy keeps the value.
- `data.remove(key, node)` is `ConcurrentHashMapV8.replaceNode`; the node leaves the table at
  `ConcurrentHashMapV8.java:1138` inside `synchronized (f)` (1120).
- `replace(key, value)` (792-819): finds the node (800), returns `null` when `!oldWeightedValue.isAlive()` (805-807).
- `get(key)` (671-678): finds the node (672) and returns `node.getValue()` (677) = `get().value` (1179), with no
  check of the weight.
- `remove(key)` (752-762) is safe: it unlinks first (754) and retires afterwards (759).

All accesses are CAS or volatile; one thread switch is enough.
The classic trace (`out/logs/…FindingRemoveValueWindowTest.classic.log:236-314`, the same in my re-run) shows
exactly this: `tryToRetire(Node#1, WeightedValue#1): true` (line 774 → 495), the switch inside `replaceNode` after
`e.val ➜ Node#1` (1129, the bin locked), then Thread 2: `Node#1.get(): WeightedValue#2` →
`isAlive(): false` (806) → `null`; `data.get(2): Node#1` (672) → `Node#1.get(): WeightedValue#2` (1179) → `5`;
then Thread 1 unlinks and returns `true`.

### Why no linearization explains it

Results: `put(2, 5): null`, then `removeIf(2, 5): true` ‖ `replace(2, 6): null; get(2): 5`.
The only write of 5 is `put(2, 5)`, which precedes everything. `replace` precedes `get` in program order.

- `remove` before `replace`: the key is unmapped, `replace` → `null` fits, but `get(2)` must then return `null`, not 5.
- `remove` after `replace`: `replace` finds 2 → 5 and must return 5 and store 6 (and then `remove(2, 5)` must
  fail); it returned `null`.

By the `ConcurrentMap` contract `replace` returns `null` only "if there was no mapping for the key"
(it acts as `if (map.containsKey(key)) return map.put(key, value); else return null;` "atomically"), so after the
`null` the mapping 2 → 5 had to be gone, and nothing restores it before `get`. Either `replace`'s `null` or `get`'s 5
is a wrong result.

### Contract

- `ConcurrentLinkedHashMap.java:103-105`: `@ThreadSafe … implements ConcurrentMap<K, V>`;
  `:87-89`: "This class and its views and iterators implement all of the *optional* methods of the `Map` …".
- JDK 17 `java/util/concurrent/ConcurrentMap.java:45` "A Map providing thread safety and atomicity guarantees";
  `:160-171` `remove(key, value)` "… except that the action is performed atomically"; `:223-240` `replace(key, value)`
  "… performed atomically … @return the previous value associated with the specified key, or null if there was no
  mapping for the key" (openjdk/jdk17u, `out/verify-upstream/jdk17-ConcurrentMap.java`).
- The class's own state comment: a retired entry "is not in the hash-table" (`ConcurrentLinkedHashMap.java:135-136`).

What the project says about consistency, and why it does not cover `get`/`replace`:
- Internal comment (not Javadoc), `:108-113`: "a best-effort bounding of a ConcurrentHashMap" and "The page
  replacement algorithm's data structures are kept eventually consistent with the map. An update to the map and
  recording of reads may not be immediately reflected on the algorithm's data structures." This is about the
  eviction policy's deque and buffers.
- `Builder.maximumWeightedCapacity` (`:1517-1519`): "may exceed it temporarily" — the capacity.
- `README.md` (master): no statement about the consistency of map operations.
- Design wiki (`https://raw.githubusercontent.com/wiki/ben-manes/concurrentlinkedhashmap/Design.md`, line 12,
  "Lock Amortization"): "The hash-table must be synchronous from the perspective of the caller so that a read after a
  write returns the expected value. The list, however, does not have any visible external properties."
  This explicitly excludes the map's own operations from the eventual consistency.

### Checker artefacts and workarounds

None of §B1/§B3: a `classic` failure on real classes, no static state read by the scenario, no reflection.
- `pinThreadHash()` (`tests/ClhmSupport.kt:21-26`) sets a fresh `ConcurrentHashMapV8.CounterHashCode` with code
  `0x61c88647` in the thread-local before `put`/`removeIf`. That object is read only by `addCount` (2259-2293) and
  `fullAddCount` (4000-4086), and only to pick a `CounterCell`; the sum (`sumCount`, 3987-3997) and the resize check
  do not depend on which cell is used. Unpinned, `fullAddCount` would draw the same kind of value from the static
  `counterHashCodeGenerator` (4005: the first draw is exactly `0x61c88647`). The failing operations `replace` and
  `get` never touch the counter, and `removeIf`'s size update comes after them. So the pinning only removes
  nondeterminism (static generator, `ThreadLocal` left from earlier invocations) and cannot create the outcome.
- `-XX:ActiveProcessorCount=1` changes only `NUMBER_OF_READ_BUFFERS` (153) and, in `ConcurrentHashMapV8`, the transfer
  stride (2351) and the counter-cell growth limit (4043); none is on the failing path.

### Upstream (GET, 2026-12-08)

- `master` `ConcurrentLinkedHashMap.java` is byte-identical to the 1.4.2 sources (`out/verify-upstream/`); the
  repository is in maintenance mode ("Projects should prefer Caffeine", README), last push 2020-10-01.
- Issue search: "remove" (25 hits), "replace" (9), "retired" (0): none about this window. #10 ("Identity problem")
  asks whether `remove(key, value)` compares by identity; #9 is a 2009 hang in an old `appendToTail`.
  Not reported. The micronaut verifier of this run confirmed the same pattern in micronaut-core's copy.

### Severity

High: a core operation returns a wrong result (`replace` reports "no mapping" and does not store, while the entry is
still readable; `putIfAbsent`/`containsKey` see it too, by code reading 725-731). The window lasts only while a
`remove(key, value)` is in flight; nothing is corrupted afterwards.

## F4. `clear()` keeps an entry whose `put()` has already returned, when that `put` found the eviction lock held by a draining thread

**Verdict: REAL-BUG, BUG-SC, severity high.** New candidate, from jackson-databind's F1
(`PrivateMaxEntriesMap.clear()`); checked here on the original.

### Is the code the same?

Yes. `ConcurrentLinkedHashMap.java:626-651` and jackson's `PrivateMaxEntriesMap.java:574-597` have the same three
steps in the same order: under `evictionLock.lock()` (627) remove from `data` only the nodes polled from
`evictionDeque` (631-634), clear the read-buffer slots (637-641; CLHM has `AtomicReference[][]`, jackson an
`AtomicReferenceArray`), and only then run the pending write tasks (644-647).
The rest of the window is also the same: `put` inserts into `data` at once (725) and leaves the link into the deque to
an `AddTask` (727); `afterWrite` queues it and gives up when `tryLock` fails (401-406, 412-422);
`drainWriteBuffer` stops at the first `poll()` that returns `null` (474-482); `AddTask.run` links a live node into
the deque and never touches `data` (557-565).

### Test and runs

`tests/FindingClearKeepsPendingPutTest.kt`: a map of capacity 16 whose table is initialized in the constructor
(`initTable`), `put(2, 5)` ‖ `put(3, 6)`, then a post part `clear(); get(2); get(3)`. `put` and `clear` pin the counter
hash (both change the size). The loop bound is raised to 500 because `clear()` walks 128 read-buffer slots (L32).

| Checker | Result | Log |
|---|---|---|
| `classic` | FAIL, 16.4 s: `put(2, 5): null` ‖ `put(3, 6): null`; `clear(): void`, `get(2): 5`, `get(3): null` | `out/verify-logs/…FindingClearKeepsPendingPutTest.classic.log` |
| `sc` | FAIL, 32.4 s: the mirror image, `get(2): null`, `get(3): 6` | `…sc.log` |
| `jmm` | FAIL, 23.3 s: `get(2): null`, `get(3): 6` | `…jmm.log` |

The classic trace: Thread 2's `put(3, 6)` takes the lock (413), polls and runs its own `AddTask` (476, 480; node 3
into the deque at 562), polls `null` (476), CASes `PROCESSING → IDLE` (418, `true`) and enters `unlock()` (419); the
switch is inside `ReentrantLock.Sync.tryRelease` after `getState(): 1`. Thread 1's whole `put(2, 5)` runs there:
`writeBuffer.add(AddTask#2)` (402), `lazySet(REQUIRED)` (403), `evictionLock.tryLock(): false` (413), `result: null`.
Post part: `evictionDeque.poll(): Node#1` (631), `data.remove(3, Node#1): true` (632), `poll(): null`,
`loop(129 iterations)` over the slots (638), `writeBuffer.poll(): AddTask#2` (645), `task.run()` (646) →
`evictionDeque.add(Node#2)` (562), unlock (649); `get(2)`: `data.get(2): Node#2` (672), `result: 5`.

Both `put`s are in the parallel part and `clear()` is in the post part, which starts after both threads finished: no
linearization is needed, `get` after `clear()` in the same thread must return `null`.

### Contract

- JDK 17 `java/util/Map.java:332-333`: `clear()` "Removes all of the mappings from this map (optional operation).
  The map will be empty after this call returns." (`out/verify-upstream/jdk17-Map.java`)
- `ConcurrentLinkedHashMap.java:87-89` (implements all optional `Map` methods), `:103-105` (`@ThreadSafe`,
  `ConcurrentMap`); `clear()` has no Javadoc of its own (626).
- Nothing weakens it: the "best-effort" / "eventually consistent" comment (108-113) concerns the eviction policy, and
  the design wiki says the hash table "must be synchronous from the perspective of the caller" (Design.md:12).
  The bug is that `clear()` uses the eventually consistent deque to decide what to delete from the table.

### Checker artefacts

None: `classic` on real classes, one ordinary thread switch inside the lock holder's `unlock`. The `pinThreadHash`
argument of F1 applies (the counter cell does not decide what `clear` removes). `-XX:ActiveProcessorCount=1` gives
one read buffer of 128 slots (147-168); read buffers play no part (no read is recorded before `clear`).
Keys start at 2 (L31).

### Upstream (GET, 2026-12-08)

- `master` `clear()` is identical (the whole file is). Issue search "clear": 5 hits (#5, #9, #18, #21, #45), none about
  `clear()` keeping entries. Not reported.
- Caffeine `master` `BoundedLocalCache.clear()` (`:2214-2256`, `out/verify-upstream/caffeine-BoundedLocalCache.java`)
  runs the pending writes first (`:2227-2230`) and then removes every node of `data.values()` (`:2241-2248`): the fix.
- Same code in jackson-databind `PrivateMaxEntriesMap` (its verifier: REAL-BUG, high).

### Severity

High: a core operation does not do what it promises — the removal of a completed `put`'s entry is lost, and the entry
stays as a normal live entry until it is removed or evicted. Not critical: the map stays internally consistent
(`weightedSize` 1, the node in both the deque and `data`).

Written: `explanations/F4.md`, `stories/F4.json` (`--check-story`: 10 steps, 0 problems).

## F2. A write's drain request can be lost while a reader holds the eviction lock

**Verdict: BY-DESIGN** (agrees with the agent).

- Source: writer `writeBuffer.add` (402, a CLQ CAS of `next`), `drainStatus.lazySet(REQUIRED)` (403), `tryLock`
  fails (413); lock holder `lazySet(PROCESSING)` (415), `slot.lazySet(null)` (453), `lazySet` (457, unconditional),
  `writeBuffer.poll()` (476) misses the append, `compareAndSet(PROCESSING, IDLE)` (418) succeeds. The `jmm` graph
  has these events: `T0:569` CAS of `next` (CLQ:361), `T0:574` Release (403), `T1:67` Release (415), `T1:134` Release
  (457), `T1:142` volatile read of `next` `read=null` (CLQ:394), `T1:151` CAS (418). `sc` and `classic` pass.
- Shape: the "R" pattern (store → load reordering in the lock holder). The stale read is inside
  `ConcurrentLinkedQueue`, but it is not a §B1.4 artefact: the x86 model allows the same outcome.
- herd re-run: `DrainLostReader.java.litmus` JAM21 Sometimes; `DrainLostReader.x86-litmus` x86-TSO Sometimes;
  `DrainLostReader.litmus` AArch64 Never (the `DMB ISH` that C2 emits before the `lazySet` store of line 457 orders the
  `PROCESSING` store before the `LDAR`); control `DrainLostNoBarrier.litmus` Sometimes. The AArch64 file matches
  `herd/README.md` (`lazySet` = `DMB ISH; STR`, volatile load = `LDAR`, CAS = `CASAL`); no allocation between the
  racing stores matters here.
- jcstress (`out/jcstress/results/hunt.ClhmDrainLostReader.html`): 56 configurations, 11,516,826 samples, all `1, 0`;
  the lost signal `2, 1` was not observed.
- Contract: `Builder.maximumWeightedCapacity` "Specifies the maximum weighted capacity to coerce the map to and may
  exceed it temporarily" (`:1517-1519`). The effect is a delayed eviction until the next write or 32 reads of one
  read buffer (`:159`, `:388-392`): a temporary overflow, as documented.

## F3. The same lost drain request when the lock holder polls its own task first

**Verdict: SPEC-ONLY** (the agent's JMM-SPEC-ONLY).

- herd re-run: `DrainLostOwnTask.java.litmus` JAM21 Sometimes; `DrainLostOwnTask.x86-litmus` x86-TSO Never (the
  `lock cmpxchg` of `casItem` drains the store buffer); `DrainLostOwnTask.litmus` AArch64 Never (`CASAL`). The AArch64
  file omits the `DMB ISH; STR` of line 457 between the `PROCESSING` store and the `CASAL`; adding it only
  strengthens the Never. JAM21 allows, neither hardware model does: SPEC-ONLY, not a checker error.
- Contract: as F2; even if it happened, it would be the documented temporary overflow.

## Tool gaps and limitations of `RESULT.md`

1. **`sc`/`jmm` TIMEOUTs** — **L26** (lock-based code: every write takes `ReentrantLock` and drains a CLQ, all explored
   as events). Logs: `out/logs/ClhmMapTest-8x1000/…ClhmMapTest.{sc,jmm}.log` (120 s), `out/logs/…ClhmMapScenariosTest.
   {sc,jmm}.log` (150 s), `out/logs/…FindingDrainStatusLostTest.sc.log` (120 s); the smaller reruns pass (bounded).
2. **Counter hash in a static `ThreadLocal` / static `AtomicInteger`** (`ConcurrentHashMapV8.java:3972`, `:3983-3984`,
   `:4003-4007`) — **L20** (static state and `ThreadLocal` values survive between executions). Avoided by
   `pinThreadHash`, not demonstrated; the workaround is sound (F1, "Checker artefacts").
3. **`[WARN] Failed to get object field offset for field arg$1/arg$2`** — the hidden-lambda-class warning described
   under **L16**; no effect here.
4. **Keys from 2** — **L31** avoided.
5. Verifier's F4 test: the default `loopBound = 50` would cut `clear()`'s 128-slot loop — **L32** avoided by
   `loopDetection { loopBound = 500 }`; not demonstrated.

## Runs (verifier)

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/clhm` (adds `tests/FindingClearKeepsPendingPutTest.kt`) | compiled 8 files |
| 2 | `bin/hunt-run … FindingRemoveValueWindowTest classic 120` | FAIL, 15.6 s, `replace(2, 6): null`, `get(2): 5` |
| 3 | `bin/hunt-run … FindingClearKeepsPendingPutTest classic 120` | FAIL, 16.4 s, `get(2): 5` |
| 4 | `bin/hunt-run … FindingClearKeepsPendingPutTest sc 120` | FAIL, 32.4 s, `get(3): 6` |
| 5 | `bin/hunt-run … FindingClearKeepsPendingPutTest jmm 120` | FAIL, 23.3 s, `get(3): 6` |

All with `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1 HUNT_LOG_DIR=repos/clhm/out/verify-logs`, classes given by FQN
(`com.googlecode.concurrentlinkedhashmap.…`). Free: `bin/hunt-herd` on the five Java/AArch64 files and `herd7 -model
x86tso-mixed.cat` on the two x86 files (results above). No jcstress run.
