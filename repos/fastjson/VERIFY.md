# alibaba/fastjson — verification (com.alibaba:fastjson:1.2.84)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. Two first lookups break `JavaBeanSerializer.getFieldSerializer(long)` for good (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 651–719; `classic` re-run FAIL with the same trace; new real-thread test through `JSONPath` only: 30 of 51,529 fresh serializers broken for good; reachability (only `JSONPath` on beans); contract; upstream, fastjson2 |
| F2. Concurrent `smartMatch` drops a key or matches the wrong property (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | Source lines 1293–1342; `jmm` FAIL / `sc` PASS (13, exhausted) / `classic` PASS re-run; the graph has no happens-before edge; herd7 re-run plus four controls (JAM21 release/acquire, Arm `DMB ISHST`, Arm without dependency, x86-TSO); HotSpot `_return` barrier checked; upstream |
| F3. `JSONPath.eval` throws `NullPointerException` while another thread initialises the path (JMM-SPEC-ONLY) | **REAL-BUG** (BUG-JMM-WEAK, high) — classification not confirmed | The reported execution is spec-only (read-read incoherence, Arm `Never`), but a new test that masks that shape still fails `jmm` on the other shape (published array, slot still `null`), `sc` PASS (43, exhausted); JAM21 `Sometimes`; Arm `Sometimes` for the code C1 emits, `Never` for the interpreter and C2 (checked in jdk17u sources) |
| G1 (tool gap). `Arrays.binarySearch` not modelled under `sc`/`jmm` | genuine, **L21** (remainder of the experimental change) | Reduced to a one-slot reproducer: the control finds both outcomes, `binarySearch` only one, under `sc` and `jmm`; `classic` passes. Replay divergence not reproduced outside fastjson |

All three findings are in code that is identical on the default branch (`c942c83`, 2023-05-12) and the repository is
archived. fastjson2, and the `com.alibaba:fastjson:2.0.x` compatibility artifacts built on it, do not have the code.

## Contract (common to F1–F3)

fastjson 1.x has no sentence that says "thread-safe" in its README, wiki FAQ (中文 and English) or Javadoc (grep of
`sources/` for `thread`, `线程`, `concurrent`: only the comments quoted below). The contract is evident from the API
and from what the maintainers say:

- The entry points are static and share global caches: `JSON.toJSONString` / `JSON.parseObject` ("fastjson入口类是
  com.alibaba.fastjson.JSON，主要的API是JSON.toJSONString，和parseObject", wiki 常见问题 §2), `JSONPath.eval(Object, String)`
  (wiki JSONPath §2). Serializers and deserializers are cached per class in `SerializeConfig.globalInstance` and
  `ParserConfig.global`; `JSONPath.compile` shares instances through the static `pathCache` (`JSONPath.java:48, 698–712`).
- Wiki JSONPath page (https://github.com/alibaba/fastjson/wiki/JSONPath): "建议缓存JSONPath对象，这样能够提高求值的性能。"
  (cache JSONPath objects), and JSONPath "可以在java框架中当作对象查询语言（OQL）来使用" (an object query language for Java objects).
- The library's own comments accept only lost or duplicated cache entries, never wrong results:
  "多线程下可能会重复创建，但不影响正确性" (`SerializeConfig.java:898`, `ParserConfig.java:1124`), "for concurrent IdentityHashMap"
  (`IdentityHashMap.java:21`), "并发是处理时会可能导致缓存丢失，但不影响正确性" (`IdentityHashMap.java:88`).
- Maintainer answers: #1279 ("IdentityHashMap is NOT threadsafe"), wenshao: "安全的，这里没问题，得不到重新Put一次不影响后续使用哈。";
  #124 ("JSON类非线程安全？"), wenshao: "谢谢你反馈了这个并发问题，问题已经修正，将会在1.1.42版本中修复。"

## F1. Two first concurrent lookups break `JavaBeanSerializer.getFieldSerializer(long)` for good

**Source** (`sources/com/alibaba/fastjson/serializer/JavaBeanSerializer.java`). `hashArray` and `hashArrayMapping` are
`volatile` (lines 52–53). A thread that reads `hashArray == null` (line 653) builds a sorted local table (654–670),
publishes a **new, empty** array (`this.hashArray = new long[index]`, line 672) and fills it only afterwards
(`System.arraycopy`, line 673). Outside the `if`, `hashArray` is the field again: line 676 and the mapping build
(686, 691, 703) re-read it for every search. A thread that builds the mapping while the other thread is between
lines 672 and 673 searches an empty array, leaves -1 (from `Arrays.fill`, line 687) in that slot and publishes the
mapping (710). Line 681 never rebuilds a mapping, so lines 713–718 return `null` for that name forever. The scout's
explanation is right; one detail of the explanation was corrected (Thread 1 finishes and sorts its local table only
right before it publishes #4, not before Thread 2 starts).

**Evidence without the relaxed model.**
- `FindingBeanSerializerMappingTest.classic` re-run: FAIL in 25 s (`out/verify-logs/FindingBeanSerializerMappingTest.classic.log`),
  `warm(id) ‖ warm(Id)`, then `field(id): id`, `field(Id): null`. The trace: Thread 2 publishes `LongArray#3` and fills
  it, finds "id" at 0 (line 691); Thread 1 publishes the empty `LongArray#4` (line 672); Thread 2's search for "Id" in
  `#4` returns -3 (line 703); Thread 2 publishes `[0, -1]` (line 710); every later "Id" lookup reads -1.
- **Real threads, public API only**, `tests/RealThreadsBeanSerializerTest.kt` (new): per trial a fresh `SerializeConfig`
  (ASM off, see the test header), one `JSON.toJSONString(bean, config)` to create and cache the serializer, then two
  threads evaluate `new JSONPath("$.userName" | "$.user_name", config, …).eval(bean)` together; afterwards every
  property name and its snake_case alias is evaluated twice. Result in 60 s: `trials=51529 broken=30 transient=0
  racingNulls=227` (`out/verify-logs/RealThreadsBeanSerializerTest.realThreads.log`); first broken trial:
  `$.emailAddress` → `null` in both passes, i.e. the property's own name, not only an alias.
- The scout's `sc`/`jmm` failures of this class are not independent evidence: the racing searches go through the
  unmodelled `Arrays.binarySearch` (G1).

**Checker artefacts.** None applies: the `classic` failure reads real memory, and the real-thread run has no Lincheck.

**Reachability.** The only caller of `getFieldSerializer(long)` is `getFieldValue(Object, String, long, boolean)`
(`JavaBeanSerializer.java:606–607`), called only by `JSONPath.getPropertyValue` (`JSONPath.java:3873`) for objects that
are not a `Map` or a `String`. So `JSON.toJSONString` never reaches it, nor does `JSONPath` on parsed JSON
(`JSONObject` is a map); property segments of `JSONPath.eval`/`contains`/`size` on Java bean objects do,
through the serializer cached in the path's `SerializeConfig` (the global one by default, `JSONPath.java:60, 4228`). Two request threads that evaluate a path on a bean class for the first time
together hit it. If neither thread had created the serializer before, `SerializeConfig.getObjectWriter` (lines 820–822) can
give each thread its own instance, so the shared race needs a serializer created earlier, e.g. by the application's
first `JSON.toJSONString` of that class, which builds the serializer without touching the tables. The real-thread
test does exactly that.

**Contract**: see above (evident). **Severity: high**: a core query returns `null` for an existing property; it is
permanent, which the lead may weigh up to critical.

**Upstream**: not found (searches below); `JavaBeanSerializer.java` identical on `master` (`c942c83`); repository archived.
fastjson2's `ObjectWriterAdapter` builds `hashCodes`/`mapping` eagerly in its constructor into final fields
(`core/.../writer/ObjectWriterAdapter.java:75–76, 120–139`); the 2.0.x compatibility `JavaBeanSerializer` is a 37-line
wrapper. Not affected.

## F2. A concurrent `smartMatch` drops a JSON key or matches it to the wrong property

**Source** (`JavaBeanDeserializer.java`). `smartMatchHashArray` and `smartMatchHashArrayMapping` are plain fields
(lines 34–35; the explanation said 33–34, corrected). The first loose match builds `short[] mapping` (1326), fills it
with -1 (1327), stores the indexes (1331) and stores the array into the field (1334); every thread reads the field and
the slot at 1337. All plain. Reached from `JSON.parseObject` for any key without an exact match: `parseField` →
`smartMatch(key, setFlags)` (lines 1134–1136), the ASM deserializers through `parseRest` (`ASMDeserializerFactory.java:1140–1142`,
`JavaBeanDeserializer.java:1624`), `createInstance(Map)` (1386). A `null` result drops the key under the default
`IgnoreNotMatch` (lines 1183–1184, `JSON.java:85`).

**Checkers (re-run).** `jmm` FAIL: `smartMatch(user_name): userName ‖ smartMatch(user_name): null`. In the graph
(`out/verify-logs/FindingSmartMatchWrongFieldTest.jmm.log`) Thread 2 reads `smartMatchHashArrayMapping = short[]#24`
(`rf` the plain write T0:156 at line 1334) and `short[]#24[0] = -1` (`rf` T0:126, `Arrays.fill`), missing T0:153 (`= 1`,
line 1331). All accesses are `Plain`; Thread 2's events have no happens-before edge to Thread 1's writes after the
parallel part started. `sc` PASS (13 invocations, exhausted). `classic` PASS (10,000 invocations, not exhausted — no
interleaving can produce it: the mapping is published only after it is complete).
No addendum B1/B3 shape: two threads, a plain write and a plain read of the published array, the failing read is in
fastjson code, no fences, no JDK internals. G1 does not touch the evidence: the `binarySearch` calls search
`smartMatchHashArray`, which the init part built.

**herd7** (re-run, plus verifier controls):

| File | Model | Result |
|---|---|---|
| `herd/SmartMatchMappingPublish.java.litmus` | JAM21 | Sometimes |
| `herd/SmartMatchMappingPublish.litmus` (interpreted `Arrays.fill`: `DMB ISHST` from the `void` return, jdk17u `templateTable_aarch64.cpp:2202–2206`, verified) | Arm | Sometimes (-1) |
| `herd/SmartMatchMappingPublish-compiled.litmus` (no barrier) | Arm | Sometimes (0) |
| `herd/SmartMatchMappingPublish-ctrl-relacq.java.litmus` (control: release store / acquire load) | JAM21 | Never |
| `herd/SmartMatchMappingPublish-ctrl-dmb.litmus` (control: `DMB ISHST` before the publishing store) | Arm | Never |
| `herd/SmartMatchMappingPublish-ctrl-nodep.litmus` (control: ordered stores, reader without dependency) | Arm | Sometimes |
| `herd/SmartMatchMappingPublish.x86-litmus` | x86-TSO | Never |

No allocation of an escaping object lies between the index stores and the publishing store (the loop at 1328–1333
only reads), so the allocation barrier does not order them. Not reproducible on x86; no jcstress (not store buffering).

**Severity: high** (a core operation silently drops a JSON value, or parses it into property 0).
**Upstream**: not found; identical on `master`. fastjson2's `ObjectReaderAdapter` builds `hashCodesLCase`/`mappingLCase`
eagerly into final fields (`ObjectReaderAdapter.java:23–27, 143–177`). `getFieldDeserializer(long)` (lines 144–178,
used by `JSONPath.set`) has the same pattern; not tested separately.

## F3. `JSONPath.eval` throws `NullPointerException` while another thread initialises the same path

**Source** (`JSONPath.java`). `segments` is plain (line 51); `init()` checks it (79) and stores `parser.explain()` (87)
without a lock; `explain()` returns a fresh `Segment[level]` filled by `System.arraycopy` (1999–2001); `eval()` re-reads
the field in its loop and calls `segment.eval` (119–121).

**The reported execution is spec-only (confirmed).** The scout's `FindingJsonPathEvalTest.jmm` graph: Thread 2 reads
`segments` = `Array<Segment>#2` at 79, 119 and 120, reads slot 0 as the segment, evaluates it, and then reads
`segments` = `null` at 119 (`Cannot read the array length …`). Two plain reads of one location going backwards:
`herd/JsonPathSegmentsReread.java.litmus` JAM21 Sometimes, `herd/JsonPathSegmentsReread.litmus` Arm Never (CoRR), and
C2 does not reorder two loads of one field either.

**But the race has a second shape that the checker produces and the hardware model allows.**
`tests/FindingJsonPathSlotOnlyTest.kt` (new) is the same scenario, with an NPE whose message is "Cannot read the array
length" or "Cannot load from object array" (the re-read shape, lines 119–120) counted as the value 2.
`jmm` still FAILS (`out/verify-logs/FindingJsonPathSlotOnlyTest.jmm.log`): `NullPointerException: Cannot invoke
"com.alibaba.fastjson.JSONPath$Segment.eval(…)" because "<local27>" is null`. In the graph Thread 2 reads
`segments = Segment[]#185` three times (`rf` T0:304, the plain write at line 87) and `Segment[]#185[0] = null` (`rf`
T0:298, the `Alloc`), missing T0:303 (the plain `arraycopy` write); its `hb` set is only the initial state and the start
of the parallel part. `sc` PASS (43 invocations, exhausted). `classic`: the scout's run of the same scenario PASSED
(`out/logs/FindingJsonPathEvalTest.classic.log`, 10,000 invocations, not exhausted); my re-run hit the 120 s timeout
(`out/verify-logs/FindingJsonPathEvalTest.classic.log`, TIMEOUT, the machine was busier).

**Hardware model.** `herd/JsonPathSlotPublish.java.litmus` JAM21 Sometimes. On Arm the answer depends on the tier that
runs `explain()`; I checked the scout's three litmus files against the jdk17u sources:
- interpreter: `System.arraycopy` is a native call and the interpreter issues `DMB ISH` after every native call
  (`templateInterpreterGenerator_aarch64.cpp:1323–1328`) → `herd/JsonPathSlotPublish.litmus`, Never;
- C2: a copy into a freshly allocated escaping array is followed by `MemBarStoreStore` (`macroArrayCopy.cpp:818–822`)
  → Never;
- C1: `LIRGenerator::do_ArrayCopy` (`c1_LIRGenerator_aarch64.cpp:870–909`) emits a call to a copy stub and no barrier;
  the stubs (`stubGenerator_aarch64.cpp`) have no `dmb`, and their GC post-barrier is a card mark (Serial/Parallel) or
  `G1BarrierSet::invalidate`, which returns before its `storeload` for a young destination (`g1BarrierSet.cpp:105–115`);
  the caller's `putfield` (line 87) has no barrier before the store → `herd/JsonPathSlotPublish-c1.litmus`, Sometimes.

So the NPE is allowed by JAM21 and by the Arm model for HotSpot's C1 code, the state of `explain()` after a few hundred
calls (an application that creates many `JSONPath` objects) until C2 compiles it. Hence `BUG-JMM-WEAK`, not
`JMM-SPEC-ONLY`; the confidence is lower than for F2, whose outcome is allowed in every tier. The title and the
explanation now describe the slot shape (`explanations/F3.md`, `stories/F3.json`, new).

**Severity: high** (a core operation throws, once per race). **Upstream**: not found (#4385, #4191, #3962, #3056 are
single-threaded NPEs on missing values); `JSONPath.java` identical on `master`; fastjson2's `JSONPath` keeps its
segments in final fields (`JSONPathMulti.java:14`), the 2.0.x compatibility `JSONPath` is a 104-line wrapper.

## G1. `java.util.Arrays.binarySearch` is not modelled under `sc`/`jmm`

**What Lincheck does wrong.** `java.util.Arrays` is not instrumented (`lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:762–765`,
lincheck#717). The L21 fix (the experimental change) models `copyOf`/`copyOfRange` (as allocation plus copy), `sort`/`parallelSort`/
`parallelPrefix` (unobserved reads and writes) and `setAll` (writes), and `fill` is instrumented for its writes
(`ManagedStrategy.kt:1795–1828, 2159–2162`; `common/.../MethodDescriptor.kt:48–68`). No other `Arrays` method is
handled, so the read-only ones (`binarySearch`, and likewise `equals`, `hashCode`, `mismatch`) are not modelled: their
reads are not events and see physical memory. The event-structure checker explores reads-from choices of visible reads only and
replays executions in event order, so whether `binarySearch` sees a racing write depends on the physical schedule,
which the exploration does not vary.

**Reproducer** `tests/ToolGapBinarySearchMinTest.kt` (one `long[1]`; a writer stores 7 into it; a reader searches 7):
the control (a direct slot read) explores `{0, -2}` under `sc` and `jmm`; `Arrays.binarySearch` only `{-2}` (1 execution).
With a volatile flag read and a branch on the result (`branch`), the control explores `{1, -1}` in 6 executions,
`binarySearch` only `{-1}` in 2. `classic` PASS (real memory). Logs: `out/verify-logs/ToolGapBinarySearchMinTest.{sc,jmm,classic}.log`.
The effect is a false negative under both models: any outcome that needs `binarySearch` to see a racing write is missed.

**Replay divergence.** The scout's `JavaBeanSerializerTest` logs (`out/logs/JavaBeanSerializerTest.{sc,jmm}.log`) show
`[ERROR] Expected to replay event with label [0, 316] Write(short[]@54[1], 1) but got Read^req(PropertyNamingStrategy[]@26[3])`
at `JavaBeanSerializer.java:698` (a search at line 703 that hit in the explored execution missed on replay), then a
TIMEOUT. The "Wow! You've caught a bug in Lincheck" text the scout cites is in no kept log. I could not reduce the
divergence: neither the `branch` reproducer above nor a fastjson-free copy of the serializer's two-table shape with
the diverging scenario (`tests/ToolGapBinarySearchReplayTest.kt`, `jmm` PASS, 156 consistent executions, exhausted;
`out/verify-logs/ToolGapBinarySearchReplayTest.jmm.log`) diverged. It is the same root cause seen from the replay side
(the L15 symptom: a result computed by uninstrumented code differs on replay).

**Classification.** Genuine Lincheck defect, catalogued as **L21** — not a regression, a remainder of its fix: the experimental change
modelled the `Arrays` methods that copy or write, and `binarySearch` was never among the modelled ones. It cost
evidence here: F1's `sc`/`jmm` runs and the scout's random `JavaBeanSerializerTest` are not usable, and stale searches
of a published `smartMatchHashArray` (`JavaBeanDeserializer.java:1301–1315`, another F2-like variant) could not be explored.

## Runs (10 `hunt-*` calls; `hunt-herd` and the network checks are free)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (12 files) | OK |
| 2 | `hunt-run FindingBeanSerializerMappingTest classic 120` | FAIL, 25 s, same trace |
| 3 | `hunt-run RealThreadsBeanSerializerTest realThreads 200` | FAIL: 30 / 51,529 broken for good, 227 / 103,058 racing nulls |
| 4 | `hunt-run-class FindingSmartMatchWrongFieldTest 120` (`-Dsun.reflect.inflationThreshold=2147483647`) | `jmm` FAIL, `sc` PASS (13, exhausted) |
| 5 | `hunt-run FindingSmartMatchWrongFieldTest classic 120` (same flag) | PASS (10,000, not exhausted) |
| 6 | `hunt-run FindingJsonPathEvalTest classic 120` | TIMEOUT (scout: PASS, 10,000 in 52 s) |
| 7 | `hunt-run-class FindingJsonPathSlotOnlyTest 150` | `jmm` FAIL (slot `null`), `sc` PASS (43, exhausted) |
| 8 | `hunt-run-class ToolGapBinarySearchMinTest 150` | `jmm` FAIL, `sc` FAIL (outcomes missed), `classic` PASS |
| 9 | `hunt-compile` (13 files) | OK |
| 10 | `hunt-run-class ToolGapBinarySearchReplayTest 150` | `jmm` PASS (156, exhausted); no divergence |

All logs are under `out/verify-logs/`; none contains `Failed to retransform` or `VerifyError`. herd7: every scout file
re-run with the scout's results (`JsonPathSegmentsReread` JAM21 Sometimes / Arm Never; `JsonPathSlotPublish` JAM21
Sometimes / Arm Never; `JsonPathSlotPublish-c1` Arm Sometimes; `SmartMatchMappingPublish*` as in the F2 table), plus
the four F2 controls. Upstream issue searches (GitHub API, GET): `hashArrayMapping`, `getFieldSerializer`,
`smartMatchHashArray`, `smartMatch`, `JSONPath 多线程/并发/concurrent/thread/线程安全/NullPointerException/NPE/空指针`,
`race condition`, `线程安全`, `是否线程安全`, `多线程 反序列化 字段`: no report of these races.

## Notes for the lead

- F1 and `JSON.toJSONString`: serialization never calls `getFieldSerializer(long)`; only `JSONPath` on beans reaches the
  table (see Reachability). Serialization does create the cached serializer that two later `JSONPath` calls then share.
- `IdentityHashMap.findClass` compares `bucket.key` instead of `entry.key` in its chain loop (`IdentityHashMap.java:62`),
  as the scout noted: a sequential oddity, not tested, out of scope.
- The `hasRefSegment` race in `JSONPath.extract` (scout's notes) remains untested.
