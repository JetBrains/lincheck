# alibaba/fastjson — com.alibaba:fastjson:1.2.84

JDK 17. 1.2.84 is the newest 1.2.x release (tag commit `72553ed7c60f560018445cf23efbf6e1eaa89ce6`); the brief's pinned
commit `c942c83443117b73af5ad278cc780270998ba3e1` (master, 2023-05-12, pom 1.2.84-SNAPSHOT) has the same
`JavaBeanSerializer`, `JavaBeanDeserializer`, `JSONPath`, `IdentityHashMap`, `SymbolTable` and `SerializeConfig`;
only `ParserConfig` differs (1.2.84 adds `acceptNameSet`, `normalizeAcceptName`, `hasIllegalTypeNameChars`).
Tested from the Maven jar (`lib/fastjson-1.2.84.jar`, sources in `sources/`). 17 of the 18 `hunt-*` calls used.
The serializer and deserializer tests ran with `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"`
(`GUIDE-RUN3.md` §6, reflection inflation).

## Scope
fastjson 1.2.x has no locks and no atomics on its parsing and serializing paths (the survey found no
`synchronized`, `VarHandle`, `Unsafe` or `lazySet`). Its concurrency is lazy initialisation of lookup tables inside
objects that fastjson caches per class and shares between all threads, plus a "concurrent" hash map with
unsynchronized puts. Four structures:

- `serializer.JavaBeanSerializer.getFieldSerializer(long)`: lookup by name hash, used by `JSONPath` to read bean
  properties. Two **volatile** tables (`hashArray`, `hashArrayMapping`, lines 52-53) built lazily, the first one
  published empty and filled afterwards (lines 672-673).
- `parser.deserializer.JavaBeanDeserializer.smartMatch` and `getFieldDeserializer(long)`: loose key matching while
  parsing (`user_name` → `userName`), with **plain** lazily built hash and index tables (lines 33-38).
- `JSONPath.init`/`eval`: the compiled path, a **plain** `Segment[] segments` built lazily (lines 51, 78-90), shared
  through `JSONPath.compile`'s static `pathCache` (lines 48, 698-712).
- `util.IdentityHashMap`: "for concurrent IdentityHashMap" (lines 20-24), the cache behind `ParserConfig` and
  `SerializeConfig`; plain bucket array, `put` prepends without a lock.

Left out (details in the inventory): the autoType accept/deny configuration of `ParserConfig` (configuration-time
copy-on-write without a contract for concurrent calls; `checkAutoType` loops over 8192 buckets), `SymbolTable`
(correct by reading), static state (`TypeUtils`, `AnnotationSerializer`, `JSON`, `TypeReference`), class generation
(ASM factories) and thread-local buffers. `AtomicCodec`, `ReferenceCodec` and `FieldDeserializer` were survey hits
for `Atomic*` and `Reference` only: they serialize such values and hold no shared state.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| com.alibaba.fastjson.serializer.JavaBeanSerializer | lazy init | `volatile long[] hashArray` published empty, then filled by `System.arraycopy`; `volatile short[] hashArrayMapping` built from it; no lock | tests/JavaBeanSerializerTest.kt, tests/FindingBeanSerializerMappingTest.kt |
| com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer | lazy init | plain `long[]` hash tables and `short[]` index tables (smartMatch and by-hash) filled, then published by plain stores; plain `extraFieldDeserializers` (a `ConcurrentHashMap` built, then published plainly) | tests/JavaBeanDeserializerTest.kt, tests/FindingSmartMatchWrongFieldTest.kt (extraFieldDeserializers: no, a miss only rebuilds it) |
| com.alibaba.fastjson.JSONPath | lazy init | plain `Segment[] segments` + plain `hasRefSegment`, check-then-init without a lock; instances shared by the static `pathCache` `ConcurrentHashMap` | tests/FindingJsonPathEvalTest.kt, tests/FindingJsonPathSlotLitmusTest.kt (`extract`'s read of `hasRefSegment`: no, see Notes) |
| com.alibaba.fastjson.util.IdentityHashMap | cache | plain `Entry[]` buckets; `put` prepends a new `Entry` (final key, hash, next; plain value) without a lock, lost puts accepted (line 88) | tests/IdentityHashMapTest.kt |
| com.alibaba.fastjson.parser.ParserConfig (deserializers, mixInDeserializers) | cache | check-then-act on `IdentityHashMap`; duplicate creation accepted ("多线程下可能会重复创建，但不影响正确性", lines 1124-1125) | no: the map is tested above; a duplicate deserializer is harmless |
| com.alibaba.fastjson.parser.ParserConfig (addAccept, addDeny, addDenyInternal) | registry | copy-on-write plain `long[] acceptHashCodes`/`denyHashCodes` + `volatile acceptNameSet`, no lock | no: configuration-time API with no contract for concurrent calls; see Notes for the ordering comment of addAccept |
| com.alibaba.fastjson.parser.ParserConfig.checkAutoType | other | reads the lists above, then `IdentityHashMap.findClass` over all 8192 buckets (line 1459) | no: an 8192-iteration loop per call is far beyond the checkers' loop bounds |
| com.alibaba.fastjson.parser.ParserConfig (autoTypeCheckHandlers) | listeners | check-then-act lazy `CopyOnWriteArrayList` in a `volatile` field (lines 1626-1633) | no: configuration-time; a lost handler needs two concurrent `addAutoTypeCheckHandler` calls on a new config |
| com.alibaba.fastjson.parser.ParserConfig (safeMode, autoTypeSupport) | other | plain `boolean` flags | no: configuration flags, set before use |
| com.alibaba.fastjson.serializer.SerializeConfig (serializers, mixInSerializers) | cache | check-then-act on `IdentityHashMap`, put-then-get (issue #1279, open) | no: the map is tested above; budget (4 structures) |
| com.alibaba.fastjson.serializer.SerializeConfig (addFilter, config) | registry | plain lists and flags | no: configuration-time |
| com.alibaba.fastjson.parser.SymbolTable | cache | racy plain `String[]` cache of immutable strings | no: correct by reading (a miss recomputes; `String` is immutable) |
| com.alibaba.fastjson.serializer.FieldSerializer (runtimeInfo) | lazy init | plain field holding a `RuntimeSerializerInfo` with final fields | no: final-field holder, safe by reading |
| com.alibaba.fastjson.parser.deserializer.DefaultFieldDeserializer (fieldValueDeserilizer) | lazy init | plain field, recomputed on a miss from `ParserConfig`'s cache | no: benign racy cache |
| com.alibaba.fastjson.util.TypeUtils | cache | static `ConcurrentHashMap mappings` (line 89) + static `volatile` lazily loaded reflection handles | no: static state, shared between invocations (addendum B3) |
| com.alibaba.fastjson.serializer.AnnotationSerializer | lazy init | static `volatile` lazily loaded reflection handles | no: static state |
| com.alibaba.fastjson.serializer.ASMSerializerFactory, com.alibaba.fastjson.parser.deserializer.ASMDeserializerFactory | id generator | `AtomicLong seed` for class names + class generation in `ASMClassLoader` | no: class generation and loading; their methods are too large for Lincheck's instrumentation (`MethodTooLargeException` in the logs) |
| com.alibaba.fastjson.util.ThreadLocalCache, SerializeWriter, JSONLexerBase | pool | `ThreadLocal` char/byte buffers | no: thread-confined |
| com.alibaba.fastjson.JSON | other | plain static configuration fields (`DEFAULT_PARSER_FEATURE`, `defaultTimeZone`, …) + static `ConcurrentHashMap mixInsMapper` (line 74) | no: static configuration |
| com.alibaba.fastjson.TypeReference | cache | static `ConcurrentMap classTypeCache` for `intern` (lines 30, 97) | no: delegates to `ConcurrentHashMap`; static state |
| com.alibaba.fastjson.util.AntiCollisionHashMap | map | a `HashMap` copy, no synchronization | no: not thread-safe and not described as such |
| com.alibaba.fastjson.serializer.SerializeFilterable | listeners | filter lists created lazily as plain `ArrayList`s | no: configuration-time (issue #2528) |

## Results
Random tests: 2 threads × 2 operations, 8 scenarios × 1000 invocations; 0 before and 1 after for the serializer and
deserializer, 1 before and 1 after for `IdentityHashMapTest`. Finding tests: one custom scenario, 10,000 or 20,000
invocations; litmus tests use `explore()`. Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if
`jmm` fails, then `classic` if `sc` fails as well; `classic` was run separately for every candidate.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| JavaBeanSerializerTest | com.alibaba.fastjson.serializer.JavaBeanSerializer | getFieldSerializer(hash of id, userName, user_name, x) | PASS (8000, not exhausted) | TIMEOUT (replay divergence, G1) | TIMEOUT (G1) | see F1 |
| FindingBeanSerializerMappingTest | com.alibaba.fastjson.serializer.JavaBeanSerializer | warm(id) ‖ warm(Id); field(id), field(Id) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| JavaBeanDeserializerTest | com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer | smartMatch(user_name, ID, x), byHash (getFieldDeserializer(long)) | not run | PASS (1154, 8/8 exhausted) | FAIL | BUG-JMM-WEAK (F2) |
| FindingSmartMatchWrongFieldTest | com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer | smartMatch(x); smartMatch(user_name) ‖ smartMatch(user_name); smartMatch(user_name) | PASS (10,000) | PASS (13, exhausted) | FAIL | BUG-JMM-WEAK (F2) |
| FindingJsonPathEvalTest | com.alibaba.fastjson.JSONPath | eval ‖ eval; eval (path `$.a` on `{a=2}`) | PASS (10,000) | PASS (43, exhausted) | FAIL | JMM-SPEC-ONLY (F3) |
| FindingJsonPathSlotLitmusTest | com.alibaba.fastjson.JSONPath | explore: two threads eval a new `JSONPath("$.a")` | not run | PASS (9 executions, exhausted) | FAIL (29 executions, exhausted) | JMM-SPEC-ONLY (F3) |
| IdentityHashMapTest | com.alibaba.fastjson.util.IdentityHashMap | put(k), get(k) (null or the right value) | not run | not run | PASS (361, 8/8 exhausted, fewest 2) | NO-FINDING |
| ToolGapArraysBinarySearchTest | (Lincheck: `java.util.Arrays.binarySearch`) | explore: publish an array, fill it ‖ binarySearch it | PASS | FAIL | FAIL | TOOL-GAP (G1) |

No log contains `Failed to retransform classes in batch` or a `VerifyError`. One `IdentityHashMapTest` scenario
completed only 2 executions; the log does not say which, so that pass is weaker than its total of 361 suggests.

## Findings

### F1. Two first lookups break `JavaBeanSerializer.getFieldSerializer` for good — BUG-SC
- Test: `tests/FindingBeanSerializerMappingTest.kt`; logs: `out/logs/FindingBeanSerializerMappingTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers, about 10 s each), on a new serializer for `class Tag { var id: Int }`:

  | Thread 1 | Thread 2 |
  |---|---|
  | warm("id"): void | warm("Id"): void |
  | *after:* field("id"): id | |
  | *after:* field("Id"): **null** | |

  `warm(name)` is `getFieldSerializer(fnv1a_64(name))` with the result dropped; `field(name)` returns the name of the
  property found. "Id" is the PascalCase spelling that the serializer itself puts into its table for `id`
  (lines 654-669, through `PropertyNamingStrategy.translate`).
- Explanation: a thread that reads `hashArray == null` (line 653) builds a sorted local table and then publishes a
  **new empty array** (`this.hashArray = new long[index]`, line 672), which it fills only afterwards (line 673).
  Both threads do it. The thread that builds `hashArrayMapping` (lines 681-711) re-reads the field for every name
  (lines 691, 703); in the classic trace, Thread 1 publishes its empty array #4 between Thread 2's two searches, so
  Thread 2's search for "Id" fails (`Arrays.binarySearch(LongArray#4, …): -3`), slot 1 keeps the -1 of
  `Arrays.fill` (line 687), and line 710 publishes `[0, -1]`. Line 681 never rebuilds a mapping, so every later
  lookup of "Id" returns `null` (lines 713-718). Thread 2's own lookup returned `null` too. A switch before line 691
  would lose `id` itself. A third thread at line 676 between lines 672 and 673 also gets one transient `null`.
- Impact: `JSONPath` reads bean properties with `getFieldValue(…, false)` (`JSONPath.java:3873`,
  `JavaBeanSerializer.java:606-607`), which returns `null` for an unknown property. The serializer is cached in the
  path's `SerializeConfig` (the global instance by default, `JSONPath.java:60, 4228`), so a path such as
  `$.user_name` on a bean with `userName` returns `null` for the rest of the JVM's life after two threads evaluated
  paths on a bean class for the first time together.
- Contract: evident. Both tables are declared `volatile` (lines 52-53), i.e. written for concurrent use; serializers
  are cached per class and shared by every thread; `JSONPath` instances are shared through `JSONPath.compile` and
  its static cache (lines 698-712), and the project wiki's JSONPath page recommends caching them
  ("建议缓存JSONPath对象"). The author treats such races as bugs: issue #124, "谢谢你反馈了这个并发问题，问题已经修正，将会在1.1.42版本中修复".
- Hardware: not needed (a plain interleaving with three thread switches).
- Upstream: not found. Searches for `getFieldSerializer`, `hashArrayMapping`, `smartMatch` and JSONPath
  concurrency or NPE found only unrelated issues (#2548, #1978, #2026, #1028, #4385, #4191, #3452). The code is the
  same at the pinned master commit.
- Confidence: high.

### F2. A concurrent `smartMatch` drops a JSON key or matches it to the wrong property — BUG-JMM-WEAK
- Test: `tests/FindingSmartMatchWrongFieldTest.kt`; logs: `out/logs/FindingSmartMatchWrongFieldTest.{classic,sc,jmm}.log`.
  The random test `JavaBeanDeserializerTest` found it first (`smartMatch("ID"): id ‖ smartMatch("ID"): null`,
  Thread 2 read `short[]#24[1] = -1` from the fill). Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`jmm` only; `sc` exhausted 13 executions, `classic` passed 10,000), on a new deserializer for
  `class User { var id: Int; var userName: String? }`:

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* smartMatch("x"): null | |
  | smartMatch("user_name"): userName | smartMatch("user_name"): **null** |
  | *after:* smartMatch("user_name"): userName | |

- Explanation: the first thread that matches a key loosely builds `short[] mapping` (line 1326), fills it with -1
  (line 1327), stores the property indexes (line 1331) and stores the array into the plain field
  `smartMatchHashArrayMapping` (line 1334). A second thread reads the field and then the slot (line 1337). Nothing
  orders the writer's stores, so the reader can see the new array with its slot still -1 (the graph: Thread 2 reads
  slot 0 from Thread 1's `Arrays.fill`) or 0, the allocation's default. -1 drops the key: `parseField` (line 893)
  skips it under the default `IgnoreNotMatch` (lines 1183-1184, `JSON.java:85`), and `createInstance(Map)` skips it
  too (line 1386). 0 is property 0 (`id`): the value of `user_name` is parsed into `id`.
  `getFieldDeserializer(long)` (lines 144-178, `hashArray`/`hashArrayMapping`, used by `JSONPath.set`) is the same
  code. The generated ASM deserializers fall back to `parseRest` → `deserialze` for unknown keys
  (`ASMDeserializerFactory.java:1141`, `JavaBeanDeserializer.java:1624`), so they reach `smartMatch` too.
- Herd: `herd/SmartMatchMappingPublish.java.litmus` JAM21 Sometimes; `herd/SmartMatchMappingPublish.litmus` (Arm,
  `Arrays.fill` interpreted: its `return` issues `DMB ISHST`, jdk17u `templateTable_aarch64.cpp:2202-2206`; the index
  and reference stores are unordered; the reader has an address dependency) Sometimes for -1;
  `herd/SmartMatchMappingPublish-compiled.litmus` (no barrier) Sometimes for 0. x86 keeps stores in order, so the
  outcome needs Arm (or another weakly ordered machine); no jcstress run (not store buffering).
- Contract: evident. `JSON.parseObject(text, User.class)` is a static API that every thread uses with the shared
  `ParserConfig.global` cache of deserializers; issue #124 (above); the library's own comments accept only lost cache
  entries, "不影响正确性" (`IdentityHashMap.java:88`, `ParserConfig.java:1124`).
- Upstream: not found (searches as in F1); unchanged at the pinned commit.
- Confidence: medium (real on Arm by herd7 and the HotSpot code; not observed on hardware).

### F3. `JSONPath.eval` throws `NullPointerException` under the JMM while another thread initialises the path — JMM-SPEC-ONLY
- Tests: `tests/FindingJsonPathEvalTest.kt`, `tests/FindingJsonPathSlotLitmusTest.kt`; logs under `out/logs/`.
- Scenario and results (`jmm` only; `sc` exhausted 43 executions; `classic` passed 10,000):

  | Thread 1 | Thread 2 |
  |---|---|
  | eval(): 2 | eval(): NullPointerException |
  | *after:* eval(): 2 | |

  The NPE: `Cannot read the array length because "<local12>" is null` at `JSONPath.java:119`.
- Explanation: `init()` checks and sets the plain field `segments` without a lock (lines 79, 87); `eval` re-reads it
  for every loop test and element (lines 119-120). In the graph, Thread 2 reads `segments` = `Segment[]#185` three
  times, evaluates slot 0, and then reads `null` (the initial value) at line 119: read-read incoherence of one plain
  field. JAM21 allows it (`herd/JsonPathSegmentsReread.java.litmus`, Sometimes); Arm forbids it (CoRR,
  `herd/JsonPathSegmentsReread.litmus`, Never), and so does every other machine.
  A second shape is unsafe publication of the array's slot: `explain()` copies the segments into a new array
  (lines 1999-2001) and line 87 publishes it plainly, so a reader could see a `null` slot and throw at line 121.
  JAM21 allows it (`herd/JsonPathSlotPublish.java.litmus`); on Arm it is Never with the barriers HotSpot emits after
  the interpreter's native `arraycopy` call (`DMB ISH`) and C2's arraycopy into a new array (`MemBarStoreStore`),
  `herd/JsonPathSlotPublish.litmus`, and Sometimes only for a C1-compiled `explain()`, whose arraycopy has no
  barrier (`herd/JsonPathSlotPublish-c1.litmus`). `FindingJsonPathSlotLitmusTest` counts the outcomes under `jmm`
  ({2|2: 17, NPE|2: 6, 2|NPE: 6}; `sc`: 9, all 2|2) but cannot tell the two shapes apart (see Tool gaps).
- Contract: as F1 (shared `JSONPath` instances through `compile` and the wiki).
- Upstream: not checked separately (searches as in F1 found no JSONPath NPE report of this kind).
- Confidence: high for the reported execution being spec-only; low for the C1 slot variant.

### Other structures
- `IdentityHashMap`: NO-FINDING for what it promises (a `get` returns `null` or the value put for that key). A lost
  `put` is BY-DESIGN ("并发是处理时会可能导致缓存丢失，但不影响正确性", line 88). An `Entry.value` seen as `null` would be
  JMM-SPEC-ONLY: the constructor writes final fields, so HotSpot ends it with a StoreStore barrier.

## Tool gaps and limitations met
- **G1 (new; related to L21): `java.util.Arrays.binarySearch` reads real memory under `sc`/`jmm`.**
  `java.util.Arrays` is not instrumented (`lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:762-765`,
  "causes some subtle flaky bugs", lincheck#717). Only `Arrays.fill`'s writes (same file, lines 549-555) and the
  in-place updates `sort`/`parallelSort`/`parallelPrefix` (`ManagedStrategy.kt:1824-1828, 2159-2162`) are modelled.
  A read-only method such as `binarySearch` returns what the physical memory holds, which the event structure does
  not see. Effects:
  - false negative: `tests/ToolGapArraysBinarySearchTest.kt` publishes an array and fills it while another thread
    searches it. The control (a direct element read) explores all three outcomes {-9, -3, 1}; the `binarySearch`
    variant only [1, -9] under both `sc` and `jmm` ("outcomes [1, -9], expected [-9, -3, 1]"). `classic` passes.
  - internal error: `JavaBeanSerializerTest` and the first version of `FindingBeanSerializerMappingTest` (two
    properties) stopped with "Expected to replay event with label [0, 316] Write(short[]@54[1], 1) but got
    Read^req(PropertyNamingStrategy[]@26[3])" at `JavaBeanSerializer.java:698` and "Wow! You've caught a bug in
    Lincheck", then hit the 120 s timeout while minimizing: a branch on the search result took another path on replay.
  The one-property version of the finding test avoids the divergence and fails under all three checkers; stale
  results of `binarySearch` on the deserializer's `smartMatchHashArray` (lines 1301-1307) could not be explored.
- In `explore()` runs (`FindingJsonPathSlotLitmusTest`), an exception thrown by analysed code has no message and its
  stack frames have line number -1, so the test could not tell which `NullPointerException` (line 119 or 121) it
  caught. Not reduced to a reproducer.
- `[WARN] Unable to transform com/alibaba/fastjson/serializer/ASMSerializerFactory` and `ASMDeserializerFactory`
  (`MethodTooLargeException`) in the JSONPath logs: the factories are reached from the test instance's object graph,
  not called by the tested code. `ToolGapArraysBinarySearchTest.classic` warns
  `Failed to get object field offset for field arg$2/arg$3` (captured lambda variables, as in L16); it passed.
- `IdentityHashMapTest` uses a table of size 1, so every key shares one bucket and the chains are exercised
  whatever identity hash codes the checkers assign.

## Notes
- WRONG-TEST, replaced: the first `FindingBeanSerializerMappingTest` used the two-property `User` bean; `sc`/`jmm`
  diverged on replay (G1) and `classic` passed 20,000 invocations without exhausting the exploration (the
  interleaving needs 3-4 switches). Its logs were overwritten by the one-property version.
- Seen in the source, not tested (sequential): `IdentityHashMap.findClass` reads `bucket.key` instead of
  `entry.key` in its chain loop (line 62), so only the first entry of each bucket is compared.
- `ParserConfig.addAccept` (1.2.84, lines 1293-1318) says "publish the name before the hash, so that a reader seeing
  the new hash array is guaranteed to see the name it verifies against". The name set is `volatile` but the hash
  array is written after it with a plain store, which gives no such guarantee under the JMM. The only effect is a
  rejection, the same as reading the old hash array, so it is not observable; not tested.
- Not tested: `JSONPath.extract` reads `hasRefSegment` (line 155) after `init()` (line 153), and `init()` writes it
  after `segments` (lines 87-88). A thread that sees `segments` set by another thread but `hasRefSegment` still
  `false` takes the streaming path for a path with a reference filter. This is an SC race; the test needs a path with
  a `$`-reference filter whose syntax could not be confirmed within the budget.
- `ParserConfig.addDeny`/`addAccept` are copy-on-write without a lock: two concurrent calls can lose one entry. No
  contract covers concurrent configuration, so this is not a candidate.
- No stubs, no copied library sources; the beans `User` and `Tag` are in `tests/FastjsonSupport.kt`, with a warm-up
  that runs every tested call once before the checkers start.
- No structure here is a copy of a structure tested in the first run.
