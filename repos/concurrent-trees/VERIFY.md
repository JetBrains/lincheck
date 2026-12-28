# concurrent-trees — verification (run 2)

Artifact `com.googlecode.concurrent-trees:concurrent-trees:2.6.1` (latest release: Maven Central metadata
`<release>2.6.1</release>`, lastUpdated 2017-07-14), JDK 17. The three racing files
(`ConcurrentInvertedRadixTree.java`, `ConcurrentRadixTree.java`, `ConcurrentSuffixTree.java`) are byte-identical,
after CR stripping, to `master` (`curl` of `code/src/main/java/...`, last commit 2019-07-17).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `getLongestKeyPrefixing` returns `"a"` after `remove("a")`, `remove("abc")` (agent: BUG-SC) | **BY-DESIGN** | Source re-derived. `classic` re-run: FAIL, same results. Real-time order from the trace: both removals run inside the scan. Verifier test where `remove("a")` returns before the scan starts: `classic` PASS. Issue #33 fetched and quoted. README and TreeDesign quoted. Upstream checked. |
| F2 `ConcurrentSuffixTree.put`: exact lookup sees the key, `getKeysEndingWith` does not (agent: BY-DESIGN) | **BY-DESIGN** | Source lines. Agent's `classic` trace (switch between `ConcurrentSuffixTree.java:166` and `:168`). This is exactly the anomaly of issue #33, and the maintainer's answer covers it. |
| F3 prefix scan sees a writer's later `put` but not its earlier one (agent: BY-DESIGN) | **BY-DESIGN** | Source lines. Agent's `classic` trace (both puts run inside the scan). Lazy-iterable Javadoc, FAQ, #33. |
| Timeouts of `ConcurrentRadixTreeTest` | tool limitation **L26** | Writes take a `ReentrantLock` (`ConcurrentRadixTree.java:49`, `:67`). `classic` 3×200 PASS in 31.1 s; `sc`/`jmm` 3×200 TIMEOUT at 120 s. |

## F1. `ConcurrentInvertedRadixTree.getLongestKeyPrefixing` returns a key whose removal overlapped the scan, after a longer match was also removed

**Source (re-derived, all lines read in `sources/`).**
The tree `{a, abc, abcd, abd, ae}` is `root → "a"(1) → ["b"(split, no value) → ["c"(1) → ["d"(1)], "d"(1)], "e"(1)]`.
- Reader: `getLongestKeyPrefixing` (`ConcurrentInvertedRadixTree.java:339-341`) → `scanForLongestKeyAtStartOfInput`
  (`:124-165`). It reads the volatile `root` (`:125`; field `ConcurrentRadixTree.java:46`). Each step reads a child slot with
  `AtomicReferenceArray.get` (`:134` → `CharArrayNodeNonLeafNullValue.java:84`, or `CharArrayNodeDefault.java:107` for
  a node with a value). It keeps the last node with a value as the candidate (`:158-161`), stops on an edge mismatch
  (`:147-152`), and returns the candidate (`:164`). No lock is taken.
- `remove("a")`: under the write lock (`ConcurrentRadixTree.java:197`), the node `"a"` has two children (`:211`). It is
  cloned without its value. The clone gets a new `AtomicReferenceArray` that holds the *same* child objects
  (`:217`; constructor `CharArrayNodeNonLeafNullValue.java:49-56`). The clone is written into the root's slot (`:219` →
  `CharArrayNodeNonLeafNullValue.java:97`, volatile `set`). The old `"a"` and the clone share the node `"b"`.
- `remove("abc")`: the node `"c"` has one child (`:221`). It is merged with `"d"` into the leaf `"cd"` with value 1
  (`:225-227`), which is written into the slot of the shared `"b"` (`:229` → `CharArrayNodeNonLeafNullValue.java:97`).
- A reader that took the old `"a"` from the root before `:219` makes it the candidate. If it reads `"b"`'s slot
  after `:229`, it gets `"cd"`. `'d' != 'x'` breaks the loop at `:148-152`, and the scan returns `"a"`.
  Every access involved is volatile or final, so this is a plain interleaving. The agent's explanation is correct.

**Evidence without Lincheck's memory model.**
`classic` re-run: FAIL in 29.7 s with `longest(): a | removeA(): true, removeAbc(): true`
(`out/verify-logs/FindingInvertedLongestPrefixTest.classic.log`, identical to the agent's log).

**Real-time order (the point the contract turns on).**
In the failing trace (agent's and mine), Thread 1 starts `longest()`. It reads `root`, takes `CharArrayNodeDefault#1`
(the old `"a"`, value 1) as the candidate, and enters the old `"a"`'s binary search for `'b'`. Then the thread switches.
`removeA()` runs completely: `outgoingEdges[0].set(CharArrayNodeNonLeafNullValue#3)` at `CharArrayNodeNonLeafNullValue.java:97`
via `ConcurrentRadixTree.java:219`, then unlock at `:287`. `removeAbc()` runs completely:
`outgoingEdges[0].set(CharArrayNodeLeafWithValue#3)` via `:229`. Then the scan continues. It reads the old `"a"`'s slot,
gets `"b"` (`CharArrayNodeNonLeafNullValue#2`), reads `"b"`'s slot, gets `CharArrayNodeLeafWithValue#3` (`"cd"`),
and returns `"a"`.
So **both removals start after the scan started and finish before it returned**. Both overlap the read.
Neither finished before the read started, and none can in any failing execution.
The root object is never replaced in this scenario. A node with children is removed by a slot write; the root is
replaced only at `:272`, when a leaf child of the root is removed, and at `:515`, when `put` adds an edge to the root. A read that starts after `remove("a")` returned therefore reads the
clone without a value from the root's slot, and it can never take `"a"` as its candidate.
In general, a scan starts from the current volatile `root`. All child reads are volatile. Writers change, under the
lock, only nodes they reached from the current root. So every write that returned before a scan started shows in
every node the scan visits. Only writes that overlap the scan can be missed, and they can be missed in any combination.
Verifier test `tests/VerifyLongestPrefixAfterRemoveTest.kt` checks this. It uses the same tree. Thread 1 runs
`removeA(); longest()`, so the removal returns before the scan starts. Thread 2 runs `removeAbc()`.
`classic` PASS in 110.4 s (`out/verify-logs/VerifyLongestPrefixAfterRemoveTest.classic.log`), so `"a"` never came back.

**Contract.**
- For a violation: `README.md:30` (master) "Reading threads always see a consistent _version_ of the tree".
  `ConcurrentInvertedRadixTree.java:31-32`: "allows items to be added to and to be removed from the tree
  <i>atomically</i> by background thread(s), without blocking reads". `InvertedRadixTree.java:110`: "Returns the
  longest key in the tree which is a prefix of the given document."
  `documentation/TreeDesign.md:18` (and `README.md:43`): "Reading threads traversing the tree while the patch above
  is being applied, will either see the _old version_ or the _new version_ of the (sub-)tree". This sentence is about
  one patch, and F1 respects it for each patch: the scan sees the old version of patch 1 and the new version of
  patch 2. Each removal is atomic (one slot write).
- Against: the maintainer, issue #33 (https://github.com/npgall/concurrent-trees/issues/33#issuecomment-675121908,
  2020-08-17, still open): "The concurrency model of the suffix tree is that writes are guaranteed to be visible to
  reading threads, after the `put()` method has returned. However, if a reading thread accesses the tree before the
  `put()` method has returned, then the behavior is undefined as to whether or not it will see the new data." and
  "it is permitted to occur in terms of API when t < 4. But it should never occur when t >= 4"
  (t4 = "put() method returns").

**Decision: BY-DESIGN.** F1 is a reader that misses one overlapping write (`remove("a")`) and sees a later
overlapping write (`remove("abc")`). The maintainer states the visibility contract per write: a write is guaranteed
visible after it returns, and it is undefined whether a reader that accesses the tree before then sees it. Nothing
in that statement requires overlapping writes to be seen in the writer's order. The key `"a"` returned by the scan
was in the tree when the scan started. The stronger shape cannot happen in this code: no scan returns a key whose
removal completed before the scan started (source argument above, verifier test PASS). By the rule of the brief,
the outcome is covered by #33's permission.
What remains is a tension with `README.md:30`. The combined state the scan reports (`"a"` present, `"abc"` absent)
never existed, so a strict snapshot reading of "a consistent _version_" is broken.
If the lead takes README:30 over #33, this is `BUG-SC`, severity high: a core query returns a wrong result, only
while two writes overlap the read, and nothing is corrupted.
`explanations/F1.md` and `stories/F1.json` were checked against the source and the log. One line reference was
corrected: the old `"a"`'s child slot is read at `CharArrayNodeDefault.java:107`. The story passes `--check-story`
(7 steps, 0 problems). They are kept in case the lead overrules.

**Upstream.** Not reported. I listed all 42 issues and PRs with GET: #2, #5, #17 and #30 are about the longest-prefix
API, #6 is an old single-threaded bug of `getKeyValuePairsForKeysPrefixing`, and #41 is a question about complexity.
#33 is the maintainer's general statement on readers that overlap writes. The code is unchanged on master.

## F2. `ConcurrentSuffixTree.put`: the key is found by exact lookup, then not among the keys ending with itself

**Source.** `put` takes the write lock (`ConcurrentSuffixTree.java:87`) and stores the value in `valueMap` first
(`:94`). Then `addSuffixesToRadixTree` (`:160-170`) publishes an empty set for a new suffix (`radixTree.put(suffix,
originalKeyRefs)`, `:166`) and adds the key to it afterwards (`:168`). `getValueForExactKey` reads only `valueMap`
(`:210`). `getKeysEndingWith` reads the radix tree (`:218`) and returns the (still empty) set. The agent's `classic`
trace switches after `radixTree.put("ab", SetFromMap#1)` returned and before `originalKeyRefs.add("ab")`. Both reads
run inside `put` (`out/logs/FindingSuffixTreePutVisibilityTest.classic.log`: `putAb(): null | getAb(): 2,
keysEndingWithAb(): []`).
**Contract.** For: `SuffixTree.java:37` "This operation is performed atomically." and the class Javadoc
(`ConcurrentSuffixTree.java:32-33`). Against: #33 is this same anomaly (`put(aa, 4) | getValueForExactKey(aa): 4,
getValuesForKeysEndingWith(a): []`). The maintainer answered that "the behavior you observed would be expected
always when 1 < t < 2, and it is permitted to occur in terms of API when t < 4". The reads here overlap the `put`,
so this is the case he permits. **BY-DESIGN**, known upstream (#33, open). Not re-run: the agent's three logs show it,
and the verdict does not depend on it.

## F3. A prefix scan of `ConcurrentRadixTree` sees a writer's later put but not its earlier one

**Source.** `getKeyValuePairsForKeysStartingWith("")` (`ConcurrentRadixTree.java:167-187`) iterates
`lazyTraverseDescendants` (`:779-810`). It reads a node's child slots only when it pops that node (`:795-804`).
`put("a", 2)` swaps a replacement node into the root's slot (`:472-473`) after the scan has read the root's slots.
`put("bc", 2)` swaps a replacement into the slot of `"b"` before the scan pops `"b"`. Result: `[a=1, b=1, bc=2]`.
In the agent's `classic` trace both puts run inside the scan, so they overlap it, as in F1.
**Contract.** `RadixTree.java:104`: "Returns a lazy iterable which returns the set of {@link KeyValuePair}s ...".
`documentation/FrequentlyAskedQuestions.md:31` (master): "It is only when the application starts iterating through
the Iterable, that each next element in turn is computed". #33's per-write permission also applies, because both
writes overlap the read. Against: `README.md:30`, as for F1. **BY-DESIGN**. Not reported upstream.

## Tool gaps and limitations of `RESULT.md`

1. **`sc`/`jmm` TIMEOUTs of `ConcurrentRadixTreeTest`**: **L26** (lock-based code: every write takes the tree's
   `ReentrantLock`, `ConcurrentRadixTree.java:49`, `:66-72`, and the AQS internals are explored as events).
   With 3×200, `classic` PASSes in 31.1 s, while `sc` (1 scenario done) and `jmm` (2 done) hit the 120 s timeout
   (`out/logs/ConcurrentRadixTreeTest.{classic,sc,jmm}.log`).
   The 8×1000 `classic` TIMEOUT (`ConcurrentRadixTreeTest-8x1000.classic.log`, 7 of 8 scenarios started) is a budget
   overrun, not L26. The "0.2–0.25 s per explored execution" in `RESULT.md` cannot be checked: no log prints
   exploration statistics (L26/L27).
2. **`[WARN] Failed to get object field offset for field arg$1/arg$2`** in every `sc`/`jmm` log: the hidden-lambda
   warning of **L16**. It had no visible effect: `sc`/`jmm` results equal `classic`'s.
3. No relaxed-memory candidate is possible. All shared accesses are volatile (`root`, `AtomicReferenceArray`) or
   final, and writers serialise on the lock. I confirmed this for the classes on the paths of F1–F3.

## Runs made by the verifier (3 `hunt-*` calls)

| Call | Result | Log |
|---|---|---|
| `HUNT_LOG_DIR=repos/concurrent-trees/out/verify-logs bin/hunt-run repos/concurrent-trees FindingInvertedLongestPrefixTest classic 120` | FAIL, 29.7 s, `longest(): a`, `removeA(): true`, `removeAbc(): true` | `out/verify-logs/FindingInvertedLongestPrefixTest.classic.log` |
| `HUNT_LOG_DIR=… bin/hunt-compile repos/concurrent-trees` (adds `tests/VerifyLongestPrefixAfterRemoveTest.kt`) | compiled 7 files | — |
| `HUNT_LOG_DIR=… bin/hunt-run repos/concurrent-trees VerifyLongestPrefixAfterRemoveTest classic 120` | PASS, 110.4 s | `out/verify-logs/VerifyLongestPrefixAfterRemoveTest.classic.log` |

GitHub, GET only: issue #33 and its comments, the issue list, #6 and #41, the last commits, and the raw `README.md`,
`documentation/TreeDesign.md`, `documentation/FrequentlyAskedQuestions.md` and the three source files on `master`.
