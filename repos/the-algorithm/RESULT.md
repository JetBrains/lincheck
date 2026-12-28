# twitter/the-algorithm — github:twitter/the-algorithm@c54bec0d4e029fe34926ef3258a86ccacc0d0182 (upstream sources) + deps

Third run, rank 5. The repository is a dump of Twitter's recommendation and search services. It is not published as
a library, so the sources of the pinned commit were read from a sparse clone. The head of `main` was still that
commit when cloned. The 15 tested library files were copied **unmodified** into `java-src/` (checked with `cmp`).
They were compiled with `hunt-javac` against guava 32.1.3-jre, failureaccess 1.0.1, jsr305 3.0.2, lucene-core 8.11.4,
commons-lang 2.6 and libthrift 0.13.0 (`HUNT_INTRANSITIVE=1`, see `fetch-commands.txt`).
The rest of the dependencies are Twitter-internal and not published, so 13 small stubs replace them (listed under
Notes). JDK 17. 12 of the 18 `hunt-*` calls were used, and there was no jcstress run.
`upstream/` was deleted at the end. `upstream-files.txt` lists all 5923 JVM source files of the commit.

## Scope

Survey: the grep of `GUIDE-RUN3.md` §2 over all 5923 Java and Scala files of the commit hits 531 production files.
No production file uses a relaxed-access API: no `VarHandle`, `sun.misc.Unsafe`, field updater, `lazySet`,
`setRelease` or `getAcquire`. The only hit, `TweetQueryOptionsExpander.gatedTweetFieldUpdater`, is a name.
Most hits are Finagle/Stitch services (`Future`s, `@volatile` configuration, `ConcurrentHashMap` caches),
static flags, statistics and Kafka/thread-pool plumbing. Twitter's util and Finagle themselves were tested in run 2
(twitter-util).
The code with its own lock-free coordination is the **Earlybird realtime index** (`src/java/com/twitter/search/core/
earlybird/index/inverted/`). One indexing thread writes skip lists into plain `int[]` blocks and many searcher threads
read them without locks. The writer publishes with a volatile store, and a reader re-reads after a volatile read
("Visibility race"). This is category 2 of `GUIDE.md` §3a. The second candidate is the "multithreaded" HNSW index of
`ann/` (per-item `ReentrantReadWriteLock`s, a global `ReentrantLock` and an `AtomicReference`).

Tested (3 structures):

1. **`SkipListPostingList` + `SkipListPostingsEnum`**, the realtime posting list and its reader. The test models the
   index writer: append the postings of a document, then publish `getMaxPublishedPointer()` through a volatile
   field. That is what `EarlybirdRealtimeIndexSegmentWriter` does through `EarlybirdIndexSegmentData.syncData`
   (lines 198-199 and 225-233). Searchers enumerate with that snapshot. → **F1** (interleaving).
2. **`SkipListContainer`** (with `IntBlockPool` and `TermsArray`), the lock-free skip list under the posting list,
   "lock free and thread safe with ONE writer thread and MULTIPLE reader threads" (`SkipListContainer.java:25-26`).
   It is driven through `SkipListPostingList` as above, by random scenarios and by one custom scenario.
   → **F2** (relaxed memory).
3. **`com.twitter.ann.hnsw.HnswIndex`**, "Typed multithreaded HNSW implementation" (`HnswIndex.java:37`).
   Concurrent `insert` and `searchKnn`. → no result: all three checkers time out (see Tool gaps).

Left out:
- `InvertedRealtimeIndex` (its `TermHashTable`, `ByteBlockPool`, `InvertedRealtimeIndexWriter`): the term dictionary
  around the posting list. It needs Earlybird's schema and field types (`EarlybirdFieldType`, which pulls in thrift
  schema classes). It uses the same pattern: plain pools, published by the same `SyncData`.
- `IntBlockPool` publication of a **new block** (the reader sees the new `int[]` in `pool.blocks`): not exercised.
  A new block is 16384 ints filled with `Arrays.fill`, which the experimental checker tracks store by store, so the
  tests stay within the first block (see Notes).
- The rest of the inventory below: fully `synchronized`, delegating to JDK concurrent collections, statistics,
  static flags, or code that needs Finagle timers, Kafka, thread pools or a running service.

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.twitter.search.core.earlybird.index.inverted.SkipListContainer` | other (skip list) | one writer; plain stores into `IntBlockPool` blocks, `volatile int maxPoolPointer` written after the node and after the links; readers re-read after a volatile read | `tests/SkipListPostingListTest.kt`, `tests/FindingSkipListStaleForwardPointerTest.kt` |
| `com.twitter.search.core.earlybird.index.inverted.SkipListPostingList`, `SkipListPostingsEnum` | other (posting list + snapshot reader) | `maxPublishedPointer` snapshot (pool length) published through the volatile `SyncData` | `tests/FindingPostingsEnumOffByOneTest.kt`, `tests/SkipListPostingListTest.kt` |
| `com.twitter.search.core.earlybird.index.inverted.IntBlockPool` | buffer | plain `int[]` blocks, final field of an immutable `Pool` holder for publication | indirectly (through the two tests above); new-block publication not exercised (16384-int fill) |
| `com.twitter.search.core.earlybird.index.inverted.TermsArray` | other | plain arrays; "The writer must ensure that all updates are visible to readers with an external memory barrier" (`TermsArray.java:16-17`) | indirectly (through the tests above) |
| `com.twitter.ann.hnsw.HnswIndex` | other (graph index) | `ConcurrentHashMap` of per-item `ReentrantReadWriteLock`s, global `ReentrantLock`, `AtomicReference<HnswMeta>` | `tests/HnswIndexTest.kt`, `tests/HnswIndexSmallTest.kt` (TIMEOUT) |
| `com.twitter.search.core.earlybird.index.inverted.InvertedRealtimeIndex` (+ `TermHashTable`, `ByteBlockPool`) | map | plain pools and hash table, published by `SyncData` | no: needs the Earlybird schema and field types; same pattern as the tested skip list |
| `com.twitter.search.core.earlybird.index.EarlybirdIndexSegmentData` (`SyncData`) | other | immutable snapshot in a `volatile` field | no: correct by construction; modelled by the `published` field of the tests |
| `com.twitter.search.earlybird.index.AbstractInMemoryTimeMapper`, `RealtimeTimeMapper` | map | plain arrays + `volatile int reverseMapLastIndex` | no: plain volatile-index message passing, no gap found |
| `com.twitter.search.earlybird.index.OutOfOrderRealtimeTweetIDMapper` | id generator | fastutil maps, no synchronization | no: not documented as thread-safe; written by the indexing thread |
| `com.twitter.search.core.earlybird.index.inverted.DeletedDocs.Default` | map | fastutil `Int2IntOpenHashMap`, no synchronization | no: not documented as thread-safe |
| `com.twitter.ann.hnsw.Hnsw` (`DefaultLockedAccess`) | lock | `ConcurrentHashMap.computeIfAbsent` of `ReentrantLock`s | no: delegates; wrapper of `HnswIndex` |
| `com.twitter.ann.hnsw.JMapBasedIdEmbeddingMap` | map | delegates to `ConcurrentHashMap` | no: only delegates |
| `com.twitter.ann.common.Task` | scheduler | `@volatile` task loop, `AtomicInteger`, `synchronized`, Finagle `DefaultTimer` | no: timer thread |
| `com.twitter.ann.service.query_server.common.RefreshableQueryable` | cache | reloads indexes from the file system on a thread pool | no: file system, thread pool |
| `com.twitter.ann.service.query_server.common.throttling.WindowedThrottlingInstrument` | rate limiter | sliding-window statistics | no: statistics, wall clock |
| `com.twitter.servo.forked.QueueExecutor` | work queue | starts its own worker thread, `@volatile` flags | no: own thread |
| `com.twitter.servo.util.BatchExecutor` | work queue | deprecated; `synchronized` + util-core `Timer` | no: locked, timer thread |
| `com.twitter.servo.util.FrequencyCounter` | counter | `synchronized` | no: fully locked |
| `com.twitter.servo.util.WindowedAverage`, `RecentAverage` | counter | statistics | no: statistics |
| `com.twitter.servo.util.EwmaSuccessRateTracker` | counter | `synchronized` decaying rate, clock function | no: locked, clock |
| `com.twitter.servo.util.RateLimitingLogger` | rate limiter | `AtomicLong` CAS on a wall-clock timestamp | no: best effort by design, wall clock |
| `com.twitter.servo.cache.MutableMapCache` | cache | wraps a `mutable.Map` | no: thin wrapper |
| `com.twitter.search.ingester.pipeline.util.BatchingClient` | work queue | `synchronized` `HashSet` + `ConcurrentHashMap` of `Promise`s | no: read, no gap found; needs util-core `Future`s; budget |
| `com.twitter.search.earlybird.common.CaughtUpMonitor` | lock | `AtomicBoolean` + `synchronized` + `wait`/`notifyAll` | no: blocks until a future event; locked |
| `com.twitter.search.earlybird.partition.InstrumentedQueue` | queue | `ConcurrentLinkedDeque` + `AtomicLong` statistic | no: delegates |
| `com.twitter.search.earlybird.partition.SegmentInfo`, `SegmentSyncInfo` | state machine | independent `volatile` flags, atomics | no: independent flags |
| `com.twitter.search.earlybird.EarlybirdStatus` | state machine | static fields, static `AtomicBoolean`s | no: static state (addendum B3) |
| `com.twitter.product_mixer.core.service.component_registry.ComponentRegistry` | registry | `ConcurrentHashMap` + `synchronized`, filled at startup | no: startup only, locked |
| `com.twitter.recos.hose.common.UnifiedGraphWriter`, `BufferedEdgeWriter` | work queue | Kafka consumers, threads, `Semaphore` | no: Kafka, threads |
| `com.twitter.search.common.relevance.classifiers.TweetTrendsExtractor` | lazy init | static `volatile` singleton + `synchronized` init | no: static state |
| `com.twitter.search.earlybird.common.config.EarlybirdConfig`, `com.twitter.search.earlybird.util.EarlybirdDecider` | other | static `volatile` configuration | no: static configuration |

## Results

`SkipListPostingListTest`: random scenarios, 2 threads × 2 operations, 1 before, 1 after, 8 scenarios × 1000
invocations. All writes are in one non-parallel group ("writer"), as Earlybird has one indexing thread.
`HnswIndexTest`: 6 random scenarios × 500 invocations plus one custom scenario. `HnswIndexSmallTest`: two custom
scenarios × 5000 invocations. `Finding…` classes: one custom scenario, 20000 invocations.
Every test sets `loopDetection { loopBound = 100; loopIterationsBeforeThreadSwitch = 100 }` for the 10-level towers
(L24 b). Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc`
fails too. The `classic` run of F2 was started separately.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingPostingsEnumOffByOneTest | com.twitter.search.core.earlybird.index.inverted.SkipListPostingsEnum (via SkipListPostingList) | index(5) ‖ search() (two terms, no positions) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSkipListStaleForwardPointerTest | com.twitter.search.core.earlybird.index.inverted.SkipListContainer (via SkipListPostingList) | index(5) ‖ search() (one term, positions) | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |
| SkipListPostingListTest | com.twitter.search.core.earlybird.index.inverted.SkipListPostingList | index(doc) (writer group), search() | TIMEOUT | TIMEOUT | FAIL | BUG-JMM-WEAK (F2) |
| HnswIndexTest | com.twitter.ann.hnsw.HnswIndex | insert, search (searchKnn) | TIMEOUT | TIMEOUT | TIMEOUT | TOOL-GAP (no result) |
| HnswIndexSmallTest | com.twitter.ann.hnsw.HnswIndex | insert(3) ‖ insert(5), then search(4); insert(5) ‖ search(4) | TIMEOUT | TIMEOUT | TIMEOUT | TOOL-GAP (no result) |

`SkipListPostingListTest`: `jmm` failed in 84 s with `index(4): void ‖ search(): ArrayIndexOutOfBoundsException`,
the pattern of F2. `sc` timed out in scenario 1. `classic` finished scenarios 1-6 without failure and timed out in
scenario 7. `HnswIndexTest`: `classic` finished scenarios 1 and 2 of 7 without failure. `HnswIndexSmallTest`:
`classic` did not finish the first scenario. `sc` and `jmm` did not finish the first scenario of either class.

## Findings

### F1. An Earlybird searcher returns the first posting of a document that is still being indexed — BUG-SC
- Test: `tests/FindingPostingsEnumOffByOneTest.kt`, logs:
  `out/logs/com.twitter.search.core.earlybird.index.inverted.FindingPostingsEnumOffByOneTest.{classic,sc,jmm}.log`
  (classic 6.7 s, sc 9.4 s, jmm 12.7 s). Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers):

  | Thread 1 (indexing thread) | Thread 2 (searcher) |
  |---|---|
  | index(5): void | search(): [[5, 10], [10]] |

  The constructor indexes document 10 into terms 0 and 1 of a field without positions or payloads and publishes the
  pool length (26). `index(5)` appends document 5 to both terms and publishes the new length (31).
  `search()` takes one snapshot of the published pointer and returns the documents of term 0 and of term 1.
  Only `[[10], [10]]` (snapshot before the publication) and `[[5, 10], [5, 10]]` (after) are possible sequentially.
- Explanation: the published pointer is `SkipListPostingList.getMaxPublishedPointer()` = `getPoolSize()` =
  `IntBlockPool.length()` (`SkipListPostingList.java:141-143`, `SkipListContainer.java:597-599`,
  `IntBlockPool.java:113-115`), the index of the **next free slot**. `SkipListContainer.insert` stores payload,
  position (both only if the field has them), then the document ID with `blockPool.add` (`SkipListContainer.java:
  362-374`), and `add` returns the slot it wrote (`IntBlockPool.java:104-110`). So in a field without positions and
  payloads, the first posting of the next document is stored exactly at index == published pointer.
  `SkipListPostingsEnum.isPointerPublished` accepts `pointer <= maxPublishedPointer` (`SkipListPostingsEnum.java:
  133-135`) and returns that document (line 154). The classic trace: the searcher reads `published` = 26, the writer
  stores doc 5 of term 0 at index 26 and doc 5 of term 1 at index 28 and publishes 31, the searcher returns doc 5 for
  term 0 (26 ≤ 26) and skips it for term 1 (28 > 26). With positions, the position takes index `length`, and the
  document ID lies one slot further, so text fields are not affected. Fix: `pointer < maxPublishedPointer`.
  This is correct with and without positions and payloads.
- Contract: "maxPublishedPointer exists to prevent us from returning documents that are partially indexed. These
  pointers are safe to follow, but the documents should not be returned." (`SkipListPostingsEnum.java:24-28`);
  "@param maxPublishedPointer used by the skip list to enable atomic document updates." (`InvertedIndex.java:64`);
  the `SyncData` comment, "to distinguish the documents in the skip lists that are fully indexed, and safe to return
  to searchers and those that are in progress and should not be returned to searchers"
  (`EarlybirdIndexSegmentData.java:45-50`).
- Impact: fields indexed with `IndexOptions.DOCS` (no positions, `EarlybirdFieldType.java:318-321`;
  `InvertedRealtimeIndex.java:168-175`), such as the numeric fields (`NumericField.java:16`), for terms that already
  have a posting list. Newer tweets get smaller doc IDs (`OutOfOrderRealtimeTweetIDMapper.java:25-28`), and the
  searcher starts at the snapshot's smallest doc ID (`EarlybirdSingleSegmentSearcher.java:145-148`). That hides an
  in-order tweet in progress. It does not hide a late (out-of-order) tweet, whose doc ID is larger, or a partial
  update of an existing document (`appendOutOfOrder`, forced sync at `EarlybirdRealtimeIndexSegmentWriter.java:236`).
- Hardware: not needed. It is an ordinary interleaving and needs no reordering.
- Upstream: not found. GitHub issue search (GET, unauthenticated) for `SkipListContainer`, `maxPublishedPointer`,
  `SkipListPostingsEnum`, `IntBlockPool` and `earlybird ArrayIndexOutOfBounds` in twitter/the-algorithm: 0 results.
  `SkipListPostingsEnum`, `SkipListPostingList` and `SkipListContainer` each have one commit, the initial dump
  `ef4c5eb65e` (2023-03-31). The pinned commit is the head of `main`.
- Confidence: high that the behaviour is real (all three checkers, one-line cause). Medium that it matters in
  production: the visible effect needs a non-positional field, an existing term and a late tweet or partial update,
  and Twitter's internal code may differ from the dump.

### F2. An Earlybird searcher reads a skip-list forward pointer before it is visible and throws `ArrayIndexOutOfBoundsException` — BUG-JMM-WEAK
- Test: `tests/FindingSkipListStaleForwardPointerTest.kt`, logs:
  `out/logs/com.twitter.search.core.earlybird.index.inverted.FindingSkipListStaleForwardPointerTest.{jmm,sc,classic}.log`
  (jmm FAIL 23 s; sc PASS in 6 invocations, space exhausted; classic PASS, 20000 invocations, 82 s).
  First found by the random `SkipListPostingListTest` (jmm). Plain-language write-up: `explanations/F2.md`,
  `stories/F2.json`.
- Scenario and results (jmm):

  | Thread 1 (indexing thread) | Thread 2 (searcher) |
  |---|---|
  | index(5): void | search(): ArrayIndexOutOfBoundsException |

  `Index 262143 out of bounds for length 16` at `IntBlockPool.getBlock(IntBlockPool.java:132)` ←
  `IntBlockPool.get:119` ← `SkipListContainer.getValue:489` ← `SkipListPostingsEnum.readNextPostingInfo:154` ←
  `readNextPosting:130` ← `<init>:82`. A text field (with positions) whose one term holds document 10.
  Sequentially `search()` returns `[10]` or `[5, 10]`.
- Explanation: `SkipListContainer.insert` writes the node's position, document ID and forward pointer with plain
  stores (`SkipListContainer.java:370, 374, 379`; `IntBlockPool.java:108`), then `sync()`, a volatile store of
  `maxPoolPointer` (lines 382, 553; field at 114), then links the node with a plain store (`setForwardPointer`,
  lines 386, 648, 657; `IntBlockPool.java:139`). The volatile store does not order the later link store. The
  searcher reads the link with a plain load (`getForwardPointer`, line 624). It reads the node's forward pointer
  (slot 17) and gets the fill value `INITIAL_VALUE` = -2 (line 74; `IntBlockPool.java:183`). Its recovery
  (lines 626-634) reads `maxPoolPointer` and gets the old 15. That is allowed, because nothing orders that volatile
  read after the plain link store. The `assert isSafe` at line 630 is off without `-ea`, so the re-read returns -2
  again. The enumerator then treats -2 as published (`-2 <= maxPublishedPointer`, `SkipListPostingsEnum.java:134,
  143`) and `getValue(-2)` asks for block `-2 >>> 14` = 262143. In the execution graph: T1 reads `published` = 15,
  slot 2 = 16 (from the writer's link store), slot 17 = -2 (from the constructor's fill), `maxPoolPointer` = 15
  (from the constructor's `sync`), slot 17 = -2 again. Message passing through a plain store placed after the
  release.
- Contract: "This implementation is lock free and thread safe with ONE writer thread and MULTIPLE reader threads."
  (`SkipListContainer.java:25-26`); "These pointers are safe to follow" (`SkipListPostingsEnum.java:24-28`); "The
  returned pointer is guaranteed to be memory safe to follow to its target. The data structure it points to will be
  consistent and safe to traverse." (`TermsArray.java:111-114`). The `assert isSafe` in `getForwardPointer` and
  `getValue` states the assumption that fails.
- herd7: `herd/SkipListStaleForwardPointer.java.litmus` (writer: plain slot, volatile maxp, plain link, volatile maxp;
  reader: plain link, plain slot, volatile maxp, plain slot): JAM21 **Sometimes**.
  `herd/SkipListStaleForwardPointer.litmus` (AArch64 as HotSpot C2 emits it: `STR; STLR; STR; STLR` against
  `LDR; address-dependent LDR; LDAR; LDR`): Arm **Sometimes**. `herd/SkipListStaleForwardPointer.x86-litmus`:
  x86-TSO **Never**. There is no allocation between the forward-pointer store and the link store (addendum B1
  allocation barrier) unless the insert opens a new block: `getRandomTowerHeight` (line 377) runs before the
  forward-pointer stores.
- Hardware: not reproducible on x86 (TSO keeps the stores in order). It needs ARM or POWER and a C2-compiled writer:
  the interpreter and C1 put a full `dmb ish` after a volatile store, which orders the link store. No jcstress run:
  jcstress runs on x86 here, and this is not store buffering.
- Upstream: not found (same searches as F1).
- Confidence: medium. The pattern is a textbook message-passing failure, and both JAM21 and the Arm model allow
  it. It was not observed on hardware. The window is a few instructions, and whether Earlybird ever ran on ARM is
  unknown.

## Tool gaps and limitations met

- **HNSW: no result under any checker.** `HnswIndexTest` and the reduced `HnswIndexSmallTest` (two inserts into an
  index of two items, then a search) time out under `sc` and `jmm` within the first scenario. This matches L26
  (lock-heavy code is slow under `sc`/`jmm`): every operation takes several `ReentrantReadWriteLock`s through
  `ConcurrentHashMap.computeIfAbsent`, plus a global `ReentrantLock`. `classic` is too slow at 500-5000 invocations
  per scenario too. Both experimental runs print `[WARN] Failed to get object field offset for field arg$1` (and
  `arg$2`), lambda capture fields. I reasoned through the code instead (per-level lock ordering in `insert`/`search`,
  the global lock around entry-point updates) and found no deadlock and no linearizability gap. That is unverified.
- **Large tracked fills.** The first version of F1 indexed document 10 in the scenario's initial part. The first
  posting allocates a 16384-int block and `Arrays.fill`s it with -2 (`IntBlockPool.java:182-183`). The experimental
  checker tracked every store: `sc` took 98 s and `jmm` timed out (logs in `out/logs/first-version/`). All tests now
  index their first document in the test constructor, which runs before tracking starts. As a consequence, the
  publication of a second block is not exercised.
- `sc` and `classic` time out on the random posting-list scenarios (`SkipListPostingListTest`), where `jmm` finished
  with a failure in 84 s.

## Notes

- **Stubs** (all under `java-src/`, each with a "STUB, not upstream code" header). Twitter-internal, unpublished
  dependencies that only flushing, serialization, logging or statistics use. The tested code paths do not call them,
  apart from the no-op logger and the gauge holder:
  `com.twitter.search.common.util.io.flushable.{Flushable, FlushInfo, DataSerializer, DataDeserializer}` (methods
  throw), `com.twitter.search.common.metrics.SearchLongGauge` (value holder),
  `com.twitter.search.core.earlybird.index.EarlybirdRealtimeIndexSegmentData` (empty class, only a Javadoc import),
  `com.twitter.logging.Logger` (no-op), `com.twitter.bijection.Injection`,
  `com.twitter.mediaservices.commons.codec.ArrayByteBufferCodec`, `com.twitter.search.common.file.AbstractFile`,
  `com.twitter.ann.common.IndexOutputFile`, `com.twitter.ann.common.thriftjava.HnswInternalIndexMetadata` (public
  fields), and `com.twitter.ann.hnsw.HnswIndexIOUtil` (a sibling of `HnswIndex` used only for serialization; real
  signatures, every method throws).
- The tests model Earlybird's publication (`EarlybirdIndexSegmentData.syncData`) with one `@Volatile` field
  `published` in the test, written after each document. In Earlybird it is a volatile `SyncData` built after each
  document (`EarlybirdRealtimeIndexSegmentWriter.java:198-199`, `EarlybirdIndexSegmentData.java:75, 220-233`). The
  searcher snapshot is `EarlybirdIndexSegmentAtomicReader` (line 41).
- Document IDs start at 2 or higher (`GUIDE-RUN2.md` §6, hash code 1). The HNSW distance is
  `|t - q| + (t + q) / 100`, so that distances are distinct, with `FixedRandomProvider(Random(42))` for the levels.
- JDK 17 (the class files need nothing newer). Neither finding needs a `ToolGap…Test`. No defect of the kit
  regressed.
- Hunt calls: 12 of 18 (fetch 1, `hunt-javac` and test compiles, 7 checker runs). No `hunt-jcstress`.
