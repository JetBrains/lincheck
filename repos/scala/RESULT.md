# scala/scala — org.scala-lang:scala-library:2.13.18

## Scope
Scout pass: 9 of the 10 allowed `hunt-*` calls, three structures, no jcstress, JDK 17.
2.13.18 is the newest 2.13.x release (GitHub releases of scala/scala, 2025-11-17; `v2.13.19-M1` is a milestone);
the brief named 2.13.16 "or the newest 2.13.x release".

Chosen, in the order of GUIDE §3a:

1. `scala.Enumeration` — the lazily built cache behind `values` (and `withName`). Here the library itself
   passes an object whose state is a non-final field to another thread through a data race:
   `vset` is a plain field, `vsetDefined` is volatile, there is no mutual exclusion (Enumeration.scala:108–109,
   117–123), and `ValueSet` keeps its bits in the non-final field `nnIds` (line 286).
   (The other racy caches seen, `BigInt.bigInteger` and `StructuralCallSite.cache`, publish JDK objects:
   a `BigInteger` with final fields, a `SoftReference`.)
   Contract (Scaladoc, lines 34–37): "Values SHOULD NOT be added to an enumeration after its construction;
   doing so makes the enumeration thread-unsafe. If values are added to an enumeration from multiple threads
   (in a non-synchronized fashion) after construction, the behavior of the enumeration is undefined."
   The documentation names adding values after construction as what makes an enumeration thread-unsafe;
   it does not say in so many words that a constructed enumeration is thread-safe.
2. `scala.collection.concurrent.TrieMap` — the library's concurrent map. Contract (TrieMap.scala:678–683):
   "A concurrent hash-trie or TrieMap is a concurrent thread-safe lock-free implementation of a hash array mapped
   trie. […] It supports O(1), atomic, lock-free snapshots which are used to implement linearizable lock-free
   size, iterator and clear operations."; `readOnlySnapshot` (862–863): "This operation is lock-free and
   linearizable." Every field shared between threads is volatile or final (checked in the class files:
   `INodeBase.mainnode`, `MainNode.prev`, `CNodeBase.csize`, `TrieMap.root`, `RDCSS_Descriptor.committed` are
   volatile, the node payload fields are final; `TrieMap.hashingobj/equalityobj/rootupdater`, lines 696–699, are
   plain but written only in the constructor), so `jmm` cannot differ from `sc` here (§3a item 4).
3. `scala.collection.immutable.LazyList` — hand-rolled lazy initialisation, in the implementation that is new
   in 2.13.17 (scala/scala#10937): volatile `_head` (line 286), plain `_tail` (295), `synchronized initState`
   (303–324), readers outside the monitor (326–333, 347–355). Contract (lines 29–31, 116–117): "Elements are
   memoized; that is, the value of each element is computed at most once. Elements are computed in order and
   are never skipped." and "`LazyList` is considered an immutable data structure, even though its elements are
   computed on demand. Once the values are memoized they do not change." The Scaladoc does not mention threads;
   the implementation synchronises ("used to synchronize lazy state evaluation", line 282).

Left out:
- `scala.concurrent.impl.Promise` (`DefaultPromise`, `Transformation`, `Link`): the cap of three structures.
  All state transitions are CASes on an `AtomicReference` (Promise.scala:61, 104); the plain fields `_fun`,
  `_ec`, `_arg` (445–447) are handed over through `ExecutionContext.execute` ("Safe publication of _arg, _fun,
  _ec", line 462) and `CompletionLatch._result` (35) is guarded by AQS acquire/release, so no difference
  between `sc` and `jmm` was expected.
- `scala.concurrent.SyncVar`, `Channel`, `SyncChannel`, `DelayedLazyVal`: deprecated since 2.13.0; `SyncVar`
  ("All methods are synchronized", SyncVar.scala:18) and `Channel` do every access under one monitor and block.
- `scala.collection.mutable.*`: not thread-safe by contract. The immutable collections: immutable; their mutable
  internals rely on `Statics.releaseFence()` (e.g. List.scala:642–646), see G5.
- `JavaCollectionWrappers.JConcurrentMapWrapper`: a wrapper. `scala.Symbol`'s `UniquenessCache`: weak references.

## Results
The 9 calls: `hunt-fetch`; `hunt-compile`; `hunt-run-class FindingEnumerationValuesTest`; `hunt-run-class
TrieMapTest`; `hunt-run-class LazyListTest` (first version); `hunt-compile`; `hunt-run-class LazyListTest`
(second version); the same with `HUNT_JVM_ARGS=-Dlincheck.instrumentAllClasses=true`; `hunt-run-class
EnumerationValuesOutcomesTest`. `hunt-run-class` stops after `jmm` when it passes, hence the "not run" cells.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingEnumerationValuesTest | scala.Enumeration | custom scenario: `values.knownSize` ‖ `values.knownSize` | not run | not run | PASS | NO-FINDING by the checker, not conclusive: TOOL-GAP G1 hides the behaviour C1 is about (C1: JMM-SPEC-ONLY, provisional) |
| EnumerationValuesOutcomesTest | scala.Enumeration, outcome set of the same program | 2 × `values.knownSize` (litmus runner) | — | not run | PASS (exhaustive, 18 executions, only (2, 2)) | as above |
| TrieMapTest | scala.collection.concurrent.TrieMap | put, get, remove, putIfAbsent, size, clear, readOnlySnapshot + 2 gets; 5 custom scenarios and 4 random ones (2 threads × 2, 1 before, 1 after), ≤ 500 executions each | not run | not run | PASS (161 s) | NO-FINDING |
| LazyListTest (second version, the one in `tests/`) | scala.collection.immutable.LazyList | `tail`…`head` walk, `drop(i).head`; 2 custom scenarios and 6 random ones, ≤ 1000 executions each | PASS | FAIL: checker internal error (G3), no verdict | FAIL: checker internal error (G3), no verdict | TOOL-GAP: no `sc`/`jmm` result; NO-FINDING under `classic` |
| LazyListTest, same test with `-Dlincheck.instrumentAllClasses=true` | as above | as above | PASS | FAIL: checker internal error (G4), no verdict | FAIL: checker internal error (G4), no verdict | TOOL-GAP |
| LazyListTest, first version (`tests-archive/LazyListTest.v1.kt`) | scala.collection.immutable.LazyList | `tail`…`head` walk on the list and on `list.drop(1)`; 2 custom scenarios and 6 random ones | PASS | FAIL: checker internal error (G2), no verdict | FAIL: checker internal error (G2), no verdict | TOOL-GAP (test changed afterwards) |

None of the `sc`/`jmm` failures of `LazyListTest` is a linearizability failure: in all six runs the checker
died with an internal exception in the first custom scenario ("Wow! You've caught a bug in Lincheck" or
"Expected to replay event …"). So for `LazyList` there is only the `classic` result (three passing runs).

## Findings
No failure of the `jmm` checker points at the library. One candidate comes from reading the source;
the checker could not confirm it.

### C1 (candidate, not confirmed by the checker). `Enumeration.values` can return the other thread's `ValueSet` through a data race, with its `nnIds` field unset — JMM-SPEC-ONLY (provisional)
- Test: `tests/FindingEnumerationValuesTest.kt` (`FindingEnumerationValuesTest`, `EnumerationValuesOutcomesTest`);
  logs `out/logs/FindingEnumerationValuesTest.jmm.log`, `out/logs/EnumerationValuesOutcomesTest.jmm.log`;
  model check `herd/EnumValuesPublish*.litmus`, `out/logs/herd.log`.
- Scenario: a fully constructed enumeration with two values; two threads call `values.knownSize` for the first
  time.

  | Thread 1 | Thread 2 |
  |---|---|
  | valuesSize(): 2 | valuesSize(): 2 |

  This is the only result the checker produced: `jmm` PASS, and the outcome exploration under `jmm` is
  exhaustive with 18 executions, all (2, 2). The suspected result — a `NullPointerException` in one of the
  threads (`nnIds.size`, Enumeration.scala:298) — was **not** observed.
- Explanation, from the library's source and class files:

  ```scala
  def values: ValueSet = {                                       // Enumeration.scala:117-123
    if (!vsetDefined) {                                           // volatile read  (field: line 109)
      vset = (ValueSet.newBuilder ++= vmap.values).result()       // plain write    (field: line 108)
      vsetDefined = true                                          // volatile write
    }
    vset                                                          // plain read
  }
  ```

  Both threads can find `vsetDefined == false` and build a set each. The final read of `vset` (line 122) by
  thread A races with thread B's write (line 119), so A can return B's `ValueSet`. A's last synchronisation
  action before that read is its own volatile *write* (line 120), which gives it no happens-before edge to
  B's construction of that set; in particular not to the store of `nnIds` in the constructor, a plain store to
  a non-final field (`class ValueSet private[ValueSet] (private[this] var nnIds: immutable.BitSet)`, line 286;
  in the class file the field is `private`, not `final`). The JLS therefore lets A read the default `null` and
  throw in `knownSize`, `contains`, `iterator` (lines 298–303) or in `withName`, which goes through
  `values.byName` (lines 158, 326). Pattern: unsafe publication through a plain field. A third thread that
  sees `vsetDefined == true` and reads the other builder's `vset` is in the same position.
- Why the checker passes (G1): `nnIds` is a constructor parameter, and scalac stores constructor parameters
  before the call of the super constructor (`ValueSet.<init>`: `putfield nnIds` at pc 2, `invokespecial
  AbstractSet.<init>` at pc 17). The checker does not record stores to an uninitialised `this`, so in its model
  `nnIds` has no write and its initial value is the value the constructor stored: `null` cannot be read.
- Model cross-check with herd7 (no JVM involved):

  | Litmus test | Model | Outcome "reference of the other thread's set seen, `nnIds` still 0" |
  |---|---|---|
  | `EnumValuesPublish.java.litmus` (plain `vset`, plain `nnIds`, volatile `vsetDefined`) | JAM21 | Sometimes |
  | `EnumValuesPublishVolatileCache.java.litmus` (twin with a volatile `vset`) | JAM21 | Never |
  | `EnumValuesPublish.litmus` (STR, STR, STLR ‖ STR, STLR, LDR, dependent LDR) | AArch64 | Sometimes |
  | `EnumValuesPublish-hotspot-c2.litmus` (with the `DMB ISH` HotSpot C2 emits at the constructor exit) | AArch64 | Never |
  | `EnumValuesPublish-hotspot-interpreter.litmus` (`DMB ISHST`, interpreter and C1) | AArch64 | Never |

- Contract: the Scaladoc sentence quoted in Scope. It promises thread-safety only by implication, and the
  maintainers' position when the race was discussed was "this is now just a documentation issue. we can
  document the thread-unsafety in the Scaladoc and leave it at that" (scala/bug#10747).
- Hardware: not reproducible on x86 (total store order). On AArch64 the bare access pattern is allowed, but
  HotSpot excludes it for this class: `ValueSet.<init>` also writes the final field `$outer` (pc 13), and
  HotSpot puts a store barrier at the exit of every constructor that wrote a final field — C2:
  `Parse::do_exits`, parse1.cpp:1000–1004, `MemBarRelease`, which is `dmb ish` (aarch64.ad:8619–8628);
  C1: c1_GraphBuilder.cpp:1486–1491 and 1560–1561; interpreter: templateTable_aarch64.cpp:2202–2206
  (openjdk/jdk17u; the three .cpp files fetched into `upstream/hotspot17/`, aarch64.ad from
  `$H/herd/hotspot/`). With that barrier between the two stores herd says `Never`. So HotSpot does not exhibit
  the outcome; it is what the JLS permits, not what this JVM does.
  No jcstress run (not part of this pass, and x86 could not show it).
- Upstream: known as a race, not with this consequence. scala/bug#5571 (2012) made `vsetDefined` volatile.
  scala/bug#10747 "Enumeration is not thread-safe" (2018) lists "`Enumeration.values` does not use the
  double-check idiom, and thus may be initialized multiple times. Though the results of the initializations
  should be equivalent, they may be different `ValueSet`s" and was closed as documentation only; the fix with
  double-checked locking (scala/scala#6471) was closed unmerged with the remark "`ValueSet` is backed by an
  `immutable.BitSet`, so I think once it's constructed, it should be safe". The non-final `nnIds` is not
  mentioned anywhere. The code is the same on the 2.13.x branch today (`upstream/Enumeration-2.13.x.scala`).
- Verified: the source lines, the field flags and the order of the stores in the class files; the herd
  results; the constructor barrier in the HotSpot sources; the upstream history.
  Not verified: no execution of the checker shows the outcome (`jmm` PASS; `sc` and `classic` not run, because
  `jmm` passed); nothing was run on hardware; JVMs other than HotSpot and weakly ordered ports other than
  AArch64 were not looked at.
- Confidence: high that the JLS allows the outcome and that HotSpot does not produce it, hence JMM-SPEC-ONLY
  and not a bug report. Re-running `FindingEnumerationValuesTest` once G1 is fixed should give `jmm` FAIL,
  `sc` PASS; that would confirm the first half.

## Tool gaps and limitations met
- **G1 — field stores before the super-constructor call are invisible** (new; false negative, hit in C1).
  A `putfield` on an uninitialised `this` is instrumented with a placeholder owner
  (`SharedMemoryAccessTransformer.kt:248–256`, `Injections.UNINITIALIZED_THIS`), which the trackers skip
  (`ObjectTracker.kt:544–545`, `ManagedStrategy.kt:1446–1449`). The initial value of a field is read from
  memory at the first tracked access (`EventLabel.kt:273–276`, `EventStructureStrategy.kt:52–56`), i.e. after
  the constructor, so such a field never has its default value in the model. scalac stores constructor
  parameters this way (checked in the class files for `Enumeration$ValueSet.nnIds`, `Enumeration$Val.i/name`,
  `BigInt._bigInteger`); javac does the same for `this$0` (visible in
  `repos/guava/out/logs/FindingImmutableNetworkUnsafeCacheTest.jmm.log`: the read of `…ElementSet.this$0`
  takes the non-null value from `rf: T1:43`, an `Alloc` event). Explained from the checker's source;
  no reproducer written (scout mode).
- **G2 — objects reachable only through a lambda's captured variables are never registered** (seen before in
  `memory/eventstructure-litmus-parameter-capture.md`). First version of `LazyListTest`: the element function
  passed to `LazyList.continually` in the test's constructor; first field read on it →
  `NullPointerException` at `MemoryLocationKt.getFieldAccessMemoryLocation(MemoryLocation.kt:61)`, "Wow! You've
  caught a bug in Lincheck", under `sc` and `jmm`; `classic` passes
  (`out/logs/LazyListTest.v1-lambda-capture.*.log`; the logs also show `[WARN] Failed to get object field
  offset for field arg$1`).
- **G3 — replay divergence in a lambda body of a Scala module class.** Second version of `LazyListTest`
  (function object registered by a field read first): `Expected to replay event with label [0, 28]
  Read^req(CountingElement@5::evaluations) but got Read^req(scala.collection.immutable.LazyList$::MODULE$)`
  (`EventStructure.kt:1024`), then `IllegalMonitorStateException` and "The execution has hung", under `sc` and
  `jmm`; `classic` passes (`out/logs/LazyListTest.v2-replay-divergence.*.log`). The diverging event is the
  static read at the first instruction of the lambda body `LazyList$.$anonfun$continually$1`
  (LazyList.scala:1286): the recorded execution has no event for it, the replay has one, and so has the fully
  instrumented run of G4 (events T0:28–29 there). So that lambda body ran uninstrumented in the first
  execution and instrumented afterwards. The lambda was created in the test's constructor; classes are
  instrumented on request (`LincheckClassFileTransformer.kt:116–128`). Why the request for `LazyList$` came
  too late was not established, and whether the class pre-loading in `ScalaWarmUp` plays a part is not known.
- **G4 — eager instrumentation breaks `invokedynamic` linkage inside the tracked code.** The same test with
  `-Dlincheck.instrumentAllClasses=true`: `NullPointerException` at `MemoryLocation.kt:61` from
  `ConcurrentHashMap.get` ← `MethodHandles$Lookup.linkMethodHandleConstant` ←
  `LazyList$.$anonfun$continually$1`, then the same exception while a `BootstrapMethodError` is built; under
  `sc` and `jmm`; `classic` passes (`out/logs/LazyListTest.v2-eager-instrumentation.*.log`).
- **G5 — not met, predicted from the sources only:** `scala.runtime.Statics.releaseFence()` calls
  `VarHandle.releaseFence` through a `MethodHandle` (Statics.java:147–161), and the checker recognises fences
  only at direct call sites (`AtomicMethods.kt:726–727`). Tests of Scala's immutable collections under racy
  publication (`::`, `ListMap`, `HashMap`, `HashSet`, `RedBlackTree`) would therefore see them weaker than they
  are. No such test was written.
- Limitation of the passing runs: `TrieMapTest` caps every scenario at 500 executions and the log does not say
  whether a scenario was explored exhaustively.

## Notes
- `TrieMapTest` and `LazyListTest` check their scenarios in parts and print one `HUNT_PART` line per part
  (helper `runHuntParts` in `tests/ScalaHuntSupport.kt`); a part is skipped when the earlier ones used up its
  time budget. No part was skipped in any run. TrieMap parts under `jmm`: snapshot-vs-updates 12.5 s,
  tomb-vs-insert 7.7 s, clear-vs-put 6.9 s, size-vs-updates 8.7 s, putIfAbsent-vs-remove 1.3 s, random 123 s.
- `out/logs/LazyListTest.{jmm,sc,classic}.log` are copies of the `v2-replay-divergence` logs (the run of the
  test in `tests/` with default settings); the eager-instrumentation run, which came last, is kept under its
  own name. `tests-archive/LazyListTest.v1.kt` describes the first version; it is not compiled.
- `ScalaWarmUp` (in `ScalaHuntSupport.kt`) runs a few operations of the three structures on the plain JVM
  before the model checker starts, so that the library's module classes are initialised outside it.
- The header comment of `tests/FindingEnumerationValuesTest.kt` was extended after the last compile (it now
  states the result); the code is unchanged. The class keeps its "Finding" name as the minimal scenario of C1,
  although `jmm` passes.
- `tools/classinfo.py` and `tools/disasm.py` read field flags and instruction order from the class files in
  the jar without starting a JVM; all statements about `final`/`volatile` flags and store order come from them.
- `LazyList`, reading only (no test result under `sc`/`jmm`, see G2–G4): with a safely published list every
  plain read of `_tail` follows a volatile read of `_head` that saw the value written after `_tail`
  (lines 321–322, 326–333), or happens under the monitor, so no relaxed behaviour was found on paper.
  A reference passed through a data race is a different matter and is outside any documented promise:
  both constructors store the plain `_tail` after the volatile `_head` (lines 276–280, 286–296), the class has
  no final field and no `releaseFence()`, and `_head == null` with `_tail == null` is the encoding of the empty
  list. Not tested.
- 2.13.19 will replace `synchronized initState` by a lock-free protocol (scala/scala#11242, merged 2026-05-19,
  in `v2.13.19-M1`; copy of the branch source in `upstream/LazyList-2.13.x.scala`). That is the version worth
  a relaxed-memory test, once G2–G4 allow one.
- Not tested, outside the three structures and without any documented thread-safety:
  `scala.collection.SeqView.Sorted.elems` reads the plain `underlying` and then the volatile `evaluated`
  (SeqView.scala:189–192) while the evaluating thread stores `evaluated = true` and then `underlying = null`
  (184–185). herd allows "`underlying` already null, `evaluated` still false" under JAM21 and under the Arm
  model for the C2 instruction mapping (`herd/SeqViewSortedElems*.litmus`: Sometimes, Sometimes); the result
  would be `new Sorted(null, …)` from `sorted` with another ordering (lines 158, 208).
