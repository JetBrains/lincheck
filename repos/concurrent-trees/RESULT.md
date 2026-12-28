# npgall/concurrent-trees — com.googlecode.concurrent-trees:concurrent-trees:2.6.1

## Scope
2.6.1 is the latest release (Maven Central metadata), and the default branch has the same
`ConcurrentRadixTree.java`, `ConcurrentInvertedRadixTree.java` and `ConcurrentSuffixTree.java` (compared with
`curl` against `master`). JDK 17.

Every tree in the library is a `ConcurrentRadixTree` underneath.
The class Javadoc states the threading contract:
"supports lock-free concurrent reads, and allows items to be added to and to be removed from the tree
*atomically* by background thread(s), without blocking reads" (`ConcurrentRadixTree.java:33-34`; the same words in
`ConcurrentInvertedRadixTree.java:31-32` and `ConcurrentSuffixTree.java:32-33`).
`put`/`putIfAbsent` are "performed atomically" (`RadixTree.java:37,49`, `SuffixTree.java:37,49`), and the README
promises that "Reading threads always see a consistent *version* of the tree" (`README.md:30` on `master`).
Writers serialise on one `ReentrantLock`. Each write builds a new node and installs it with a single volatile write,
into `root` (`volatile`, `ConcurrentRadixTree.java:46`) or into a parent's `AtomicReferenceArray` child slot
(`CharArrayNodeDefault.java:120`, `CharArrayNodeNonLeafNullValue.java:97`). Readers walk down with
`AtomicReferenceArray.get`. Every node field is `final` (checked across all 18 node classes).
So the library has no plain or relaxed-order shared accesses at all (GUIDE §3a class 4). `jmm` cannot differ from
`sc` here, and the interesting question is whether a lock-free *multi-node* read sees one version of the tree.

Tested: `ConcurrentRadixTree` (single-key operations, and a prefix scan), `ConcurrentInvertedRadixTree`
(longest-prefix scans), `ConcurrentSuffixTree` (exact lookup against suffix lookup). All with
`DefaultCharArrayNodeFactory`.
Left out: `ConcurrentReversedRadixTree` (a key-reversing wrapper of `ConcurrentRadixTree`),
`LCSubstringSolver` (a solver on the same tree), the other node factories (same publication scheme, only the
edge encoding differs), `size()` (documented as an O(n) traversal, no snapshot promised), and the lazy
`getKeysPrefixing`/`getKeysContainedIn` iterables (same mechanism as F1 and F3).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ConcurrentRadixTreeTest | com.googlecode.concurrenttrees.radix.ConcurrentRadixTree | put, putIfAbsent, remove, getValueForExactKey; 3 random scenarios × 200 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (partial: jmm finished 2 of 3 scenarios, sc 1, no failure) |
| RadixTreeExactLookupTest | com.googlecode.concurrenttrees.radix.ConcurrentRadixTree | custom: getValueForExactKey ×3 against remove("a"), remove("abc") | not run | not run | PASS | NO-FINDING |
| RadixTreePrefixScanTest | com.googlecode.concurrenttrees.radix.ConcurrentRadixTree | custom: getKeyValuePairsForKeysStartingWith("") against put, put | FAIL | FAIL | FAIL | BY-DESIGN (F3) |
| ConcurrentInvertedRadixTreeTest | com.googlecode.concurrenttrees.radixinverted.ConcurrentInvertedRadixTree | put, remove, getValueForExactKey, getLongestKeyPrefixing, getValueForLongestKeyPrefixing; 2 random scenarios × 100 | not run | not run | PASS | NO-FINDING (the random scenarios did not hit F1) |
| FindingInvertedLongestPrefixTest | com.googlecode.concurrenttrees.radixinverted.ConcurrentInvertedRadixTree | custom: getLongestKeyPrefixing against remove, remove | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSuffixTreePutVisibilityTest | com.googlecode.concurrenttrees.suffix.ConcurrentSuffixTree | custom: put against getValueForExactKey, getKeysEndingWith | FAIL | FAIL | FAIL | BY-DESIGN (F2, upstream #33) |

## Findings

### F1. `ConcurrentInvertedRadixTree.getLongestKeyPrefixing` returns a removed key although a longer match existed while it was present — BUG-SC
- Test: `tests/FindingInvertedLongestPrefixTest.kt`; logs: `out/logs/FindingInvertedLongestPrefixTest.{classic,sc,jmm}.log`
  (all three fail with the same results).
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (tree {a, abc, abcd, abd, ae}, all = 1, built in the constructor):

  | Thread 1 | Thread 2 |
  |---|---|
  | longest(): a | removeA(): true |
  |  | removeAbc(): true |

  `longest()` is `getLongestKeyPrefixing("abcx")`. While `"a"` is present, `"abc"` is present too and is the longer
  match. After both removals no key starts `"abcx"`. So every order gives `"abc"` or `null`, never `"a"`.
- Explanation: `scanForLongestKeyAtStartOfInput` (`ConcurrentInvertedRadixTree.java:124-165`) reads the root's child
  `"a"` (line 134, volatile `AtomicReferenceArray.get`, `CharArrayNodeNonLeafNullValue.java:84`) and keeps it as the
  candidate (lines 158-161). `remove("a")` then installs a value-less copy of `"a"` in the root
  (`ConcurrentRadixTree.java:211-219`). The copy shares the child `"b"`. `remove("abc")` merges `"c"` with its only
  child into the leaf `"cd"` and writes it into the slot of the shared `"b"` (lines 221-229, volatile
  `AtomicReferenceArray.set`). The reader goes on from its old `"a"` to `"b"`, finds `"cd"`, which does not match
  `"cx"` (lines 147-152), and returns the stale candidate (line 164). Each write is atomic, but the scan combines a
  value read before the first write with an absence read after the second. Plain interleaving, no relaxed memory:
  the classic trace (`out/logs/FindingInvertedLongestPrefixTest.classic.log`) shows the switch inside
  `getOutgoingEdge('b')`, and the `jmm` graph shows only volatile and final accesses.
  Exact lookups are not affected: they depend only on the last node reached. `RadixTreeExactLookupTest` runs the
  same two removals against three exact lookups and passes `jmm`.
- Contract: `README.md:30` "Reading threads always see a consistent *version* of the tree".
  `documentation/TreeDesign.md:18`: reading threads "will either see the *old version* or the *new version* of the
  (sub-)tree, but both versions are consistent views of the tree".
  Class Javadoc, `ConcurrentInvertedRadixTree.java:31-32`: items are added and removed "*atomically* ... without
  blocking reads". `InvertedRadixTree.java:110`: "Returns the longest key in the tree which is a prefix of the given
  document". The returned `"a"` is the answer for no version of the tree.
  Against: in issue #33 (about the suffix tree, see F2) the maintainer described the model as "writes are guaranteed
  to be visible to reading threads, after the put() method has returned ... if a reading thread accesses the tree
  before the put() method has returned, then the behavior is undefined as to whether or not it will see the new
  data". Read per write, that would allow F1 too. But F1 is not about one write being half-visible. It returns a
  combination of two writes that no version had, which the README sentence excludes.
- Hardware: not applicable. An ordinary interleaving (two thread switches), reproduced by `classic`.
- Upstream: not found (issue list and issue search for "longest" checked with GET requests: #2, #5, #17, #30 are
  about the API or its documentation). Code unchanged on `master`.
- Confidence: high that the behaviour is real; medium that the maintainer counts it as a bug, given the #33
  statement. A maintainer statement on lock-free reads of the radix tree, not of the suffix tree, would settle it.

### F2. `ConcurrentSuffixTree.put`: the key is found by exact lookup, then not found among the keys ending with itself — BY-DESIGN (known upstream, #33)
- Test: `tests/FindingSuffixTreePutVisibilityTest.kt`; logs: `out/logs/FindingSuffixTreePutVisibilityTest.{classic,sc,jmm}.log`.
- Scenario and results (empty tree):

  | Thread 1 | Thread 2 |
  |---|---|
  | putAb(): null | getAb(): 2 |
  |  | keysEndingWithAb(): [] |

- Explanation: `put` stores the value in `valueMap` first (`ConcurrentSuffixTree.java:94`), then adds the suffixes
  one by one (`addSuffixesToRadixTree`, lines 160-170). For a new suffix it publishes an empty set
  (`radixTree.put(suffix, set)`, line 166) and only then adds the key to it (line 168).
  `getValueForExactKey` reads `valueMap` (line 210), while `getKeysEndingWith` reads the radix tree (line 218).
  The classic trace has the reader run between lines 166 and 168. A reader between lines 94 and 166 gets `[]` too.
- Contract: `SuffixTree.java:37` "This operation is performed atomically", and the class Javadoc says the same as
  above. But in issue #33 (2020, the same anomaly found with Lincheck) the maintainer answered that a reader
  overlapping `put()` may or may not see the new data, and that this one ("expected always when 1 < t < 2")
  "is permitted to occur in terms of API". Issue #33 is still open. So: by design per the maintainer.
- Hardware: not applicable (interleaving).
- Upstream: known, #33 (open). The code is unchanged on `master`.
- Confidence: high that it happens. The classification follows the maintainer's answer.

### F3. A prefix scan of `ConcurrentRadixTree` sees a later put of a writer but not its earlier one — BY-DESIGN
- Test: `tests/RadixTreePrefixScanTest.kt`; logs: `out/logs/RadixTreePrefixScanTest.{classic,sc,jmm}.log`.
- Scenario and results (tree {a=1, b=1, bc=1}):

  | Thread 1 | Thread 2 |
  |---|---|
  | scan(): [a=1, b=1, bc=2] | putA2(): 1 |
  |  | putBc2(): 1 |

  `scan()` iterates `getKeyValuePairsForKeysStartingWith("")` to the end at once.
- Explanation: `lazyTraverseDescendants` (`ConcurrentRadixTree.java:779-810`) reads all child slots of a node when
  it pops the node (lines 795-804), and the slots of each child only when it pops that child later.
  `put("a", 2)` replaces the node `"a"` in the root's slot (lines 472-473), after the scan has read it.
  `put("bc", 2)` replaces `"c"` in the slot of `"b"`, before the scan pops `"b"`. Same root cause as F1:
  a lock-free read of several nodes is not a snapshot.
- Contract: the result iterables are documented as lazy (`RadixTree.java`: "Returns a lazy iterable which returns
  the set of {@link KeyValuePair}s ..."). The FAQ says "It is only when the application starts iterating through
  the Iterable, that each next element in turn is computed" (`documentation/FrequentlyAskedQuestions.md:31`).
  A weakly consistent lazy iteration is therefore by design.
  If the lead reads `README.md:30` ("a consistent *version* of the tree") as a snapshot promise for iterations
  too, this is the same violation as F1.
- Hardware: not applicable (interleaving).
- Upstream: not reported. #33 has the maintainer's general statement on overlapping reads.
- Confidence: high that it happens. BY-DESIGN is a judgement on lazy iteration.

## Tool gaps and limitations met
- **Slow exploration of lock-heavy writes (known, L26).** With three or more writes per scenario, `sc` and `jmm` need
  roughly 0.2–0.25 s per explored execution (each write takes the `ReentrantLock` and allocates several nodes).
  `ConcurrentRadixTreeTest` with 8 random scenarios × 1000 timed out after 120 s under all three checkers
  (`out/logs/ConcurrentRadixTreeTest-8x1000.*.log`: classic finished 7 of 8 scenarios without failure, `sc`/`jmm`
  were still in scenario 1). With 3 × 200, `classic` passed, and `jmm`/`sc` timed out after 2/1 completed scenarios
  (`out/logs/ConcurrentRadixTreeTest.*.log`). The other random test was cut to 2 × 100 for this reason.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` appears in every `sc`/`jmm` log.
  It had no visible effect (the same scenarios pass `jmm` or fail identically under all three checkers).
- No false failures: every `sc`/`jmm` failure is reproduced by `classic` with the same results.

## Notes
- No relaxed-memory candidate is possible in this library: there are no plain, opaque or release/acquire shared
  accesses. All `jmm` results equal the `sc`/`classic` results.
- Issues #35/#36 report `IllegalStateException: Unexpected failure to classify SearchResult` from
  `searchTree` (`ConcurrentRadixTree.java:989`), on Android, with consistent numbers in the printed state.
  They were not reproduced here. `classify` can only throw if the key's length or the node's edge changes between
  the search loop and `classify`. Edges are final arrays, so a key the caller mutates (a `StringBuilder`) is the
  likely cause. Not a tree bug as far as the JVM code shows. Not tested.
- Test keys are strings, so the "hash code of 1 becomes 0" pitfall (GUIDE-RUN2 §6) does not apply.
- `hunt-*` calls used: 12 of 18 (1 fetch, 4 compiles, 7 `hunt-run-class`).
