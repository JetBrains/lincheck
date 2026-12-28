# twitter/the-algorithm — verification of the third run

Repository: `github:twitter/the-algorithm@c54bec0d4e029fe34926ef3258a86ccacc0d0182` (still the head of `main`,
checked with `git ls-remote`). JDK 17. 4 `hunt-*` calls of 10, no `hunt-jcstress` run, 4 `hunt-herd` runs (free).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `SkipListPostingsEnum` returns the first posting of a document still being indexed (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines in `java-src/` and the upstream writer/reader path (`EarlybirdIndexSegmentData`, `EarlybirdRealtimeIndexSegmentWriter`, `InvertedRealtimeIndex`, `RealtimeIndexTerms`); contract quotes; the classic trace; re-ran `classic` (FAIL); stubs; upstream |
| F2 `SkipListContainer` reader reads a forward pointer before it is visible and throws `ArrayIndexOutOfBoundsException` (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | Source lines and access modes; the jmm execution graph (rf of every racing read); addendum B1/B3 shapes; re-ran `jmm` (FAIL), `sc` (PASS, exhausted), `classic` (PASS); re-ran herd7 (JAM21, AArch64, x86-TSO) and added a fenced AArch64 control; stubs; upstream |

Tool gap of the testing agent: the `HnswIndex` timeouts (presented as L26, a catalogued defect) — not demonstrated
as a Lincheck defect, see the last section.

## Stubs and copied files

The 15 upstream files in `java-src/` were downloaded again from `raw.githubusercontent.com` at the pinned commit and
compared with `cmp`: all are byte-identical (`IntBlockPool`, `PayloadUtil`, `SkipListComparator`, `SkipListContainer`,
`SkipListPostingList`, `SkipListPostingsEnum`, `SkipListSearchFinger`, `TermsArray`, and the seven `ann/hnsw` files).
The 13 stubs were read one by one. None lies on a path the findings depend on:

- `SearchLongGauge` (value holder): `IntBlockPool` only sets and reads it for statistics. Its static instance is
  locked in `Pool`'s constructor (`IntBlockPool.java:41`), which runs in `IntBlockPool`'s constructor and on a resize of
  the block array; both happen only in the test constructor here, not in the scenario.
- `EarlybirdRealtimeIndexSegmentData` (empty class): imported by `SkipListPostingsEnum.java:8` only for the `{@link}`
  at line 27.
- `Flushable`, `FlushInfo`, `DataSerializer`, `DataDeserializer`: used only by the flush handlers, which no test calls.
- `Logger`, `Injection`, `ArrayByteBufferCodec`, `AbstractFile`, `IndexOutputFile`, `HnswInternalIndexMetadata`,
  `HnswIndexIOUtil`: used only by `HnswIndex` (logging and serialization), not by the Earlybird classes.

The tests model Earlybird's publication faithfully. In upstream, the writer builds a new `SyncData` after every
document (`EarlybirdRealtimeIndexSegmentWriter.java:198-199`, `EarlybirdIndexSegmentData.java:220-223`) whose
pointer for a field is `index.getMaxPublishedPointer()` (`EarlybirdIndexSegmentData.java:225-233`) =
`postingList.getMaxPublishedPointer()` (`InvertedRealtimeIndex.java:293-294`), stored in the volatile `syncData`
(line 75). The reader passes that value unchanged to `SkipListPostingList.postings`
(`EarlybirdRealtimeIndexSegmentAtomicReader.java:41`, `RealtimeIndexTerms.java:76, 210`). The tests' `published`
field and `searchTerm` helper do the same with one volatile int.

## F1. An Earlybird searcher returns the first posting of a document that is still being indexed

**Verdict: REAL-BUG, BUG-SC, severity high.**

**Source.** Confirmed as the agent wrote it:

- `SkipListPostingList.getMaxPublishedPointer()` returns `skipListContainer.getPoolSize()`
  (`SkipListPostingList.java:141-143`), which is `blockPool.length()` (`SkipListContainer.java:597-599`), i.e.
  `currBlockOffset + currBlockIndex * BLOCK_SIZE` (`IntBlockPool.java:113-115`): the index of the next free slot.
- `SkipListContainer.insert` adds the payload ints (only with payloads, lines 354-365), the position (only with
  positions, lines 367-371) and then the document ID with `blockPool.add(value)` (line 374), which writes at
  `currBlockOffset` and returns that index (`IntBlockPool.java:104-110`). In a field without positions and payloads
  the next document's ID therefore lands exactly at the published pointer, for a term that already has a list
  (a new term first gets a sentinel and a header tower, lines 522-539).
- `SkipListPostingsEnum.isPointerPublished` is `pointer <= maxPublishedPointer` (`SkipListPostingsEnum.java:133-135`);
  `readNextPostingInfo` skips only pointers that fail it (lines 143-149) and returns the document at line 154.

So a pointer equal to the snapshot counts as published although it belongs to the document indexed after it.
With positions or payloads the ID lies at least one slot higher, so text fields are not affected. Earlybird's
numeric fields use `IndexOptions.DOCS` (`NumericField.java:16`), and `InvertedRealtimeIndex` creates a posting list
without positions for them (`InvertedRealtimeIndex.java:168-175`, `EarlybirdFieldType.java:318-321`).

**Contract.**
- "maxPublishedPointer exists to prevent us from returning documents that are partially indexed. These pointers are
  safe to follow, but the documents should not be returned." (`SkipListPostingsEnum.java:25-26`)
- "The posting list may contain doc IDs that the current reader should not see, and the reader should skip over these
  doc IDs to ensure that the readers provide an immutable view of the doc IDs in a posting list."
  (`TermsArray.java:112-114`)
- `SyncData` holds "a snapshot of max published pointers, to distinguish the documents in the skip lists that are fully
  indexed, and safe to return to searchers and those that are in progress and should not be returned to searchers"
  (`EarlybirdIndexSegmentData.java:46-48`); "@param maxPublishedPointer used by the skip list to enable atomic
  document updates." (`InvertedIndex.java:64`).

**Evidence.** The classic trace (agent's `out/logs/...FindingPostingsEnumOffByOneTest.classic.log` and my
`out/verify-logs/...FindingPostingsEnumOffByOneTest.classic.log`) is a plain interleaving: the searcher reads
`published` = 26, the writer runs the whole of `index(5)` (doc 5 of term 0 stored at index 26, line 374; doc 5 of term 1
at 28; `published` = 31), then the searcher accepts `isPointerPublished(26)` and rejects `isPointerPublished(28)`:
`search() = [[5, 10], [10]]`. Sequentially only `[[10], [10]]` and `[[5, 10], [5, 10]]` are possible. My re-run failed
the same way with the indices shifted by one (snapshot 27, doc 5 at 27 and 29), because `SkipListContainer` draws
tower heights from an unseeded `java.util.Random` (line 131). The failure needs no memory-model reasoning at all:
the snapshot is simply taken before the document, and the enumerator runs after it.

**Checker artefacts.** None: a classic interleaving, results compared by value, every object of the scenario created
in the test constructor, no static state on the path, no reflection, lambdas or JDK-internal racing reads.

**Impact in Earlybird.** A searcher starts at the snapshot's smallest doc ID (`EarlybirdSingleSegmentSearcher.java:
145-148`), and newer tweets get smaller doc IDs "no matter in which order the tweets are added"
(`OutOfOrderRealtimeTweetIDMapper.java:25-26`). So an in-order new tweet stays hidden; a tweet that arrives late gets
a larger doc ID inside the searched range and can show half-indexed (in the DOCS-only fields where its terms already
exist). Severity is judged on the effect the reproducer shows: a search returns a document that is only partly
indexed, i.e. a core operation returns a wrong result.

**Upstream.** Not found: unauthenticated GitHub issue search in twitter/the-algorithm for `SkipListContainer`,
`maxPublishedPointer`, `SkipListPostingsEnum`, `IntBlockPool`, `isPointerPublished`, `earlybird ArrayIndexOutOfBounds`:
0 results. `SkipListContainer.java` and `SkipListPostingsEnum.java` have a single commit, the initial dump
`ef4c5eb65e` (2023-03-31); the pinned commit is the head of `main`.

**Explanation and story.** `explanations/F1.md` and `stories/F1.json` checked line by line against the sources and the
agent's classic log (all numbers match). Corrected: the fix sentence (also covers payloads), added a short section on
where it shows in Earlybird and a note that the indices depend on the random tower heights.
`--check-story`: 7 steps, 0 problems.

## F2. An Earlybird searcher reads a skip-list forward pointer before it is visible and throws `ArrayIndexOutOfBoundsException`

**Verdict: REAL-BUG, BUG-JMM-WEAK, severity high.**

**Source.** Confirmed. `SkipListContainer.insert` (one writer thread):
- plain stores of the new node into the current block: position (line 370), document ID (line 374), forward
  pointers (lines 378-380), each `currBlock[currBlockOffset++] = value` (`IntBlockPool.java:108`);
- `sync()` (line 382): the volatile store `maxPoolPointer = blockPool.length()` (line 553, field at line 114);
- the link: `setForwardPointer(lastPointers[l], l, insertedPointer)` (line 386) → `setPointer` (line 648) →
  `blockPool.set` (line 657) → plain store `pool.blocks[b][o] = value` (`IntBlockPool.java:139`);
- `sync()` again (line 389).

The reader (`SkipListPostingsEnum` → `getNextPointer` → `getForwardPointer`, lines 621-637) loads the link with a plain
load (line 624). If the slot holds `INITIAL_VALUE` = -2 (line 74; new blocks are filled at `IntBlockPool.java:183`), it
does a volatile read of `maxPoolPointer` (`isPointerSafe`, lines 629 and 563), an `assert` that is off without `-ea`
(line 630), and a plain re-read (line 633). The volatile store orders the node stores before it, but not the link
store after it, and the reader's plain load of the link does not order its later volatile read after the writer's
volatile store. When the volatile read returns the old value, the re-read can return -2 again; the enumerator then
treats -2 as published (`-2 <= maxPublishedPointer`, `SkipListPostingsEnum.java:134, 143`) and `getValue(-2)`
(line 154) asks for block `-2 >>> 14` = 262143 (`IntBlockPool.java:131-132`). `MAX_NUM_BLOCKS` is
`Integer.MAX_VALUE >> 14` = 131071 (line 27), so the block array can never be that long: the exception is certain
once -2 is used.

**Execution graph** (agent's `out/logs/...FindingSkipListStaleForwardPointerTest.jmm.log`): the reader T1 reads
`published` = 15, slot 2 = 16 (rf `T0:602`, the writer's link store at `IntBlockPool.set:139`), slot 17 = -2 (rf the
block's initial state, written by the constructor's fill before the threads started), `maxPoolPointer` = 15 (rf the
constructor's state, not the writer's `T0:589` store of 18), slot 17 = -2 again. The writer stored slot 17 = 13 at
`T0:578`, before its volatile store `T0:589` and its link store `T0:602`. The reader thread starts after the
constructor (`T1:1` hb `T0:22`), so the initial values are what it would see in a real run. My jmm re-run shows the
same pattern with indices shifted by one (slot 2 = 17, slot 18 = -2, `maxPoolPointer` = 16).

**Contract.**
- "This implementation is lock free and thread safe with ONE writer thread and MULTIPLE reader threads."
  (`SkipListContainer.java:25-26`)
- "The returned pointer is guaranteed to be memory safe to follow to its target. The data structure it points to will
  be consistent and safe to traverse." (`TermsArray.java:111-112`)
- Pointers past the snapshot "are safe to follow, but the documents should not be returned"
  (`SkipListPostingsEnum.java:26`). The test respects the one-writer protocol (the single `index` operation, in the
  non-parallel group `writer`).

**Checker artefacts (addendum B1/B3).** None found. Two threads only, so no relayed visibility (B1.1). No plain
read-back incoherence (B1.2): the reader's two reads of slot 17 return the same initial value and the writer never
reads it back. The reader's plain reads around its volatile read (B1.3) are reproduced in the litmus tests below, and
JAM21 allows the outcome with them ordered. The racing reads are in `IntBlockPool.get`/`SkipListContainer`, not in a
JDK class (B1.4); no fences are involved (B1.5). The objects were created in the test constructor and are read
through their initial state with the correct values; no static state, records, clones, reflection, method handles
or lambdas on the path (B3).

**Evidence independent of Lincheck's memory model.**
- `classic`: PASS (my re-run, 20000 invocations, 105 s; agent: PASS, 82 s). `sc`: PASS (my re-run: exploration
  exhausted after 6 executions). Six executions is small, but it matches the SC space: under SC the reader's only
  racing reads with a choice are `published`, `postingsPointers[0]`, `documentFrequency[0]` and slot 2, which allow
  about five consistent combinations; a reader that sees the link also sees slot 17 = 13. `jmm`: FAIL (my re-run, 15 s).
- herd7, `herd/SkipListStaleForwardPointer.java.litmus` (writer: plain `D`, volatile `M`, plain `P`, volatile `M`;
  reader: plain `P`, plain `D`, volatile `M`, plain `D`): **JAM21 Sometimes**.
- `herd/SkipListStaleForwardPointer.litmus`, the AArch64 code of C2 (`STR; STLR; STR; STLR` against
  `LDR; address-dependent LDR; LDAR; LDR`, per `herd/README.md`): **Arm Sometimes**. Checked against addendum B1:
  there is no allocation (`dmb ishst`) between the forward-pointer store and the link store (only `sync()` lies
  between lines 379 and 386; `getRandomTowerHeight` and the only possible `newBlock()` come earlier or at a block
  boundary); the reader's slot address is computed from the loaded link (`pointer + level + 1`), which the address
  dependency models.
- Control added by the verifier, `herd/SkipListStaleForwardPointerFence.litmus` (the same with `DMB ISH` after the
  first `STLR`, as the interpreter and C1 emit a volatile store): **Arm Never** — the outcome needs C2-compiled code.
- `herd/SkipListStaleForwardPointer.x86-litmus`: **x86-TSO Never**, so no jcstress run (not store buffering, and
  jcstress runs on x86 here).

JAM21 and the Arm model for HotSpot's instructions both allow it: REAL-BUG under addendum §D, observable only on
ARM/POWER with a C2-compiled writer. The writer's own code ("Visibility race" handling at lines 491-499 and 626-634)
shows that the authors expected this window and believed the volatile re-read closes it; it does not.

**Upstream.** Not found (same searches as F1; files unchanged since the initial dump).

**Explanation and story.** `explanations/F2.md` and `stories/F2.json` checked against the sources and the agent's jmm
log: every line number and value matches. Added one sentence that only C2-compiled code can do this, the fenced
control result, and the note about random tower heights. `--check-story`: 10 steps, 0 problems.

## Tool gap: `HnswIndex` timeouts

The agent reports that `HnswIndexTest` and `HnswIndexSmallTest` time out under all three checkers and attributes the
`sc`/`jmm` part to L26 (lock-heavy code slow under the experimental strategy), a catalogued, open defect — not a new
defect and not a regression of one that `GUIDE-RUN3.md` §1 lists as fixed, so no reducer was required and none was
run. Reading the logs: `classic` times out too (`HnswIndexSmallTest.classic.log`: first scenario of 5000 invocations
not finished in 120 s; `HnswIndexTest.classic.log`: two of seven scenarios of 500 invocations finished). L26's effect
is a timeout "where the classic strategy finishes in seconds"; here neither strategy finishes, so the runs show an
expensive scenario rather than a demonstrated gap between the strategies. The `[WARN] Failed to get object field offset
for field arg$1/arg$2` lines appear only under `sc`/`jmm` of the HNSW tests (fields of a lambda's hidden class) and
did not lead to a failure. Recorded as `defect: L26, genuine: false` (not demonstrated); `HnswIndex` remains untested.

## Runs made by the verifier

All with `HUNT_LOG_DIR=repos/the-algorithm/out/verify-logs`, checker timeout 120 s, the existing `out/classes`
(newer than every test source):

| # | Class | Method | Result |
|---|---|---|---|
| 1 | `com.twitter.search.core.earlybird.index.inverted.FindingPostingsEnumOffByOneTest` | classic | FAIL, 8.3 s, `search(): [[5, 10], [10]]` |
| 2 | `com.twitter.search.core.earlybird.index.inverted.FindingSkipListStaleForwardPointerTest` | jmm | FAIL, 15.2 s, `ArrayIndexOutOfBoundsException: Index 262143 out of bounds for length 16` |
| 3 | `com.twitter.search.core.earlybird.index.inverted.FindingSkipListStaleForwardPointerTest` | sc | PASS, 17.5 s, exhausted after 6 executions |
| 4 | `com.twitter.search.core.earlybird.index.inverted.FindingSkipListStaleForwardPointerTest` | classic | PASS, 105 s, 20000 invocations |

herd7 (free): the three litmus files of the agent (JAM21 Sometimes, Arm Sometimes, x86-TSO Never) and the new
`herd/SkipListStaleForwardPointerFence.litmus` (Arm Never). The upstream files read for the verification were
downloaded into `upstream/` and deleted afterwards.
