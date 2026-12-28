# alibaba/easyexcel — verification

Verifier of the third run, for `com.alibaba:easyexcel-core:4.0.3` (the newest release on Maven Central,
`maven-metadata.xml` last updated 2024-09-11; the files under test are identical on master `aae9c61a`), JDK 17.
Brief: `selection/verify-run3.md`. Lincheck: the kit's build, the third-run Lincheck build (`lincheck-libs/LINCHECK_COMMIT`); Lincheck line numbers below are of `lincheck-src/`.
Library line numbers are of `sources/` (the 4.0.3 sources jar). 9 of the 10 allowed `hunt-*` calls; no jcstress
(no store-buffering candidate). The agent's logs are untouched; the verifier's are in `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 concurrent readers use each other's custom converters (BUG-SC) | **REAL-BUG** (BUG-SC, high); the finding into which F2 and F3 should be merged | Source path read (holder constructor → static map); contract quoted, including the docs comment that calls a registered converter "global"; `classic` re-run: FAIL, same interleaving; **real threads without Lincheck: 79,053 of 200,000 trials** end with both readers holding the same converter. |
| F2 two readers registering converters for different types can lose one (BUG-SC) | **REAL-BUG** (BUG-SC, high); merge into F1 | `classic` re-run: FAIL, same lost-insert trace (`HashMap.putVal`, both threads read the same `next == null`); **real threads without Lincheck: 5 lost entries in 916 trials**, with a pair of types whose keys share a bucket in that JVM; bucket-collision realism assessed (below). |
| F3 concurrent writers use each other's custom converters (BUG-SC) | **REAL-BUG** (BUG-SC, high); merge into F1 | Source path read (write holder → static write map); `classic` re-run: FAIL, same interleaving; the agent's clean `sc`/`jmm` failures checked. |
| G1 in-run `hashCode()` of objects created before the run is 0 | genuine, new (the same defect as penpot's G3; not in `data/lincheck-issues.json`) | Reduced to `tests/ToolGapPreRunIdentityHashTest.kt` (no EasyExcel code): `Integer.class.hashCode()`, an enum constant's `hashCode()` and a pre-filled `HashMap` lookup all differ inside the run, under `classic`, `sc` and `jmm`. |
| G2 under `sc`/`jmm` `Locale.defaultLocale` reads another object | genuine, new (family of L15/L16, which `GUIDE-RUN3.md` §1 lists as fixed) | Reduced to `tests/ToolGapStaticPreRunObjectTest.kt` (`variants`): a two-field constructor that reads `Boolean.TRUE` and `Locale.getDefault()` fails under `sc` (`ClassCastException`, the read returns the other thread's new object) and passes under `classic`. |

## Merge decision: one finding, F1

F1, F2 and F3 are one defect: `DefaultConverterLoader.loadDefaultReadConverter()`/`loadAllConverter()` and
`loadDefaultWriteConverter()` return the static maps themselves (`DefaultConverterLoader.java:162-164, 180-191`),
and the workbook-level holders put each reader's or writer's custom converters into them
(`AbstractReadHolder.java:98, 105`; `AbstractWriteHolder.java:226, 233`).
They are not distinct findings by the brief's test (different effects *and* different fix sites):

- F2 has another effect than F1 (a lost entry and a "Converter not found" exception instead of the other reader's
  converter), but exactly F1's fix site: the read holder's line 98. Copying the map there removes both.
- F3 has F1's effect at the twin site of the write path; one fix in `DefaultConverterLoader` (return copies, or wrap
  the static maps unmodifiable and copy in the holders) removes both. The successor Apache Fesod fixed it exactly that
  way (below).

So: **one finding (F1)**, titled for both paths, with F2's lost entry as the second effect and F3 as the write path;
the three tests stay as its evidence. `verdicts.json` keeps one entry per key (each was verified on its own) and marks
F2 and F3 with `"merge_into": "F1"`. `explanations/F1.md` now covers the write path and the lost entry in one section;
`F2.md`/`F3.md` and the three stories were checked and stay valid if the lead keeps them apart.

## F1. Concurrent readers use each other's custom converters

**Source.** `ExcelAnalyserImpl.java:81/101` builds `new DefaultXlsxReadContext(readWorkbook, XLSX)`, whose
`AnalysisContextImpl` builds `new XlsxReadWorkbookHolder(readWorkbook)` (`AnalysisContextImpl.java:60`);
`ReadWorkbookHolder.java:136` calls `super(readWorkbook, null)`; in `AbstractReadHolder.<init>` the parent is null, so
line 98 does `setConverterMap(DefaultConverterLoader.loadDefaultReadConverter())`, and lines 102-109 `put` every
custom converter under `buildKey(supportJavaTypeKey(), supportExcelTypeKey())` (line 105).
`loadDefaultReadConverter()` returns `loadAllConverter()` (line 181), which returns the static field `allConverter`
(line 190), a `HashMap` filled once by the static initializer (lines 60, 62-65, 67-118). No lock anywhere.
A real read looks converters up at `ConverterUtils.java:173` in `readSheetHolder.converterMap()`
(`ModelBuildEventListener.java:60, 110, 147`), the sheet holder's copy made from the shared map when the sheet
starts (`AbstractReadHolder.java:100`); the window between a reader's own `put` and that copy includes opening and
parsing the workbook, so in a real server it is long. The agent's explanation is correct; every cited line checked.

**Trace (re-run).** `out/verify-logs/FindingReadConverterCrossTalkTest.classic.log`: `reset() ; readA(): A ‖ readB(): A`.
Thread 2's holder puts converter B (`putVal`: `e.value ➜ IntegerStringConverter`, `e.value = TagConverter`), its
lookup starts (`getNode`, after `switch`), thread 1 runs `readA` whole (puts A into the same node), and thread 2's
lookup reads `first.next ➜ Node#2` with value A. A valid interleaving of plain `HashMap` operations; no relaxed memory.
Inside the run the keys hash to 3481 (G1), so `reset()` inserts a node of its own instead of replacing the
library's; the replace-then-replace sequence of the two readers does not depend on that, and the real-thread run
below has no G1 at all.

**Real threads.** `tests/FindingReadConverterRealThreadsTest.kt` (verifier's; no Lincheck code runs in it): two
worker threads released together by a spin barrier run the test's `readA`/`readB` 200,000 times, with the map reset
before each trial. `out/verify-logs/FindingReadConverterRealThreadsTest.realThreads.log`:
`REALTHREADS experiment=F1-same-key trials=200000 crossTalk=79053`.

**Contract.** `AbstractParameterBuilder.java:38-44`, Javadoc of `registerConverter` on the per-read (and per-write)
builder: "Custom type conversions override the default."; `BasicParameter.java:31-33` (the per-read
`customConverterList`): "Custom type conversions override the default". Concurrent use of separate readers is
supported: the official FAQ (https://easyexcel.opensource.alibaba.com/qa/, 必读 → 不支持功能) lists as unsupported only
"单个文件的并发写入、读取" (concurrent writing and reading of *one* file); the changelog (`update.md` 2.2.0-beta1, line
265) lists "修复读取转换器的并发问题" (fixed a concurrency problem of the read converters).
*Counter-argument checked:* the read guide (https://easyexcel.opensource.alibaba.com/docs/current/quickstart/read,
"日期、数字或者自定义格式转换") says in a code comment "我们也可以registerConverter来指定自定义转换器， 但是这个转换变成全局了，
所有java为string,excel为string的都会用这个转换器。 如果就想单个字段使用请使用@ExcelProperty 指定converter" — registering makes
the converter "global", for all String/STRING fields, as opposed to one field with `@ExcelProperty`. The contrast is
with a single field of that read, not with other reads; and even a process-wide registry would not explain why a
reader that registered B converts with A. The successor's maintainers treat the leak as a bug (apache/fesod#971:
"custom converters registered via registerConverter() were put() into the global map and leaked into every later,
unrelated read on the same JVM", fixed by #972). Verdict not affected.

**Severity: high** — a core operation (the reader's converter lookup) returns another reader's converter, so its
cells are converted with foreign code.

**Upstream.** Known, never fixed: alibaba/easyexcel#3670 (open since 2024-01-23) describes exactly this override under
concurrency at `AbstractReadHolder` and asks for a copy; #3129 (the sequential leak to later reads) was closed on
2023-04-25 by a maintainer asking whether it still happens, without a fix. The repository is **archived** (GitHub API
`archived: true`; last push 2024-10-29; HEAD is the pinned `aae9c61a`, a README commit adding the "维护公告"
maintenance notice, which promised bug fixes but no new features); 4.0.3 is the last release. **Fixed in the
successor Apache Fesod** (`apache/fesod`, formerly FastExcel): the read side by apache/fesod#972 (commit `893abd3e19`,
2026-07-31, issue #971), which also wraps both static maps in `Collections.unmodifiableMap` and adds
`copyDefaultReadConverter()`/`copyDefaultWriteConverter()`; released in **2.1.0-incubating** (2026-10-07; the GitHub
compare API shows the commit is an ancestor of the tag). On Fesod `main`: `AbstractReadHolder.java:123`
`setConverterMap(DefaultConverterLoader.copyDefaultReadConverter())`, `DefaultConverterLoader.java:179, 235`
`Collections.unmodifiableMap`. Fesod 2.0.2-incubating still has the old code (`AbstractReadHolder.java:117`
`loadDefaultReadConverter()`).

## F2. Two readers registering converters for different types at once can lose one

**Source.** Same path as F1 (line 98, line 105). The map: `MapUtils.newHashMapWithExpectedSize(40)`
(`DefaultConverterLoader.java:68`) is `new HashMap<>(capacity(40))` with `capacity(40) = (int)(40 / 0.75F + 1.0F) = 54`
(`MapUtils.java:72-73, 111-122`), i.e. a 64-bucket table with threshold 48, holding 37 converters (lines 69-117).
`ConverterKey`'s Lombok `hashCode` (`ConverterKeyBuild.java:45-52`) combines `clazz.hashCode()` and
`cellDataTypeEnum.hashCode()`, both identity hash codes.

**Trace (re-run).** `out/verify-logs/FindingReadConverterLostPutTest.classic.log`:
`reset() ; readA(): A ‖ readB(): B ; convertA(): A, convertB(): missing`. Thread 1's `putVal` walks bucket 25
(`loop(3 iterations)`, `p.next ➜ null` at `HashMap.java:639`), creates `Node#4` (line 640) and is switched out; thread 2
runs its whole `put` and links `Node#5` into the same `next` (line 640); thread 1 then writes `p.next = Node#4`,
unlinking thread 2's node. Same as the agent's trace. (JDK line numbers are those the trace prints.)

**Bucket collision.** Inside the run every key hashes to 3481 (G1), so the collision is forced there. The agent's
test picks the pair from the JVM's real hash codes (`Number`/`StringBuilder`, bucket 6, printed in the log), so the
reported execution is one that JVM could take. The verifier's real-thread run does not need that argument:
`out/verify-logs/FindingReadConverterRealThreadsTest.realThreads.log`:
`REALTHREADS experiment=F2-lost-insert types=java.lang.Number,java.lang.Enum buckets=44,44 trials=916 lostA=3 lostB=2
mapSizeBefore=37 mapSizeAfter=38 entriesAfter=37` — one of the two converters was missing after both constructors
returned in 5 of 916 trials (the method stops at 5 so that the inflated `size` cannot trigger a resize), and the
map's `size` field ends one higher than its real entry count. Realism for real converter keys: the bucket is
`(h ^ h >>> 16) & 63` of a hash built from two identity hash codes, which change from one JVM run to the next, so
two given keys share a bucket with a chance of about 1 in 64 per JVM run; the race also needs both keys to be new
to the shared map (a key already present is replaced in place, no structural change), i.e. the first concurrent
registrations of two types. Rare, but nothing exotic; and the shared map only grows (every new custom key stays), so
after 12 new keys a resize, whose concurrent races lose entries from any bucket, comes into play too (not tested).

**Contract.** As F1: the reader's own converter disappears though nothing removed it. This does not depend on the
"global" reading of the docs: under any reading, two registrations that both returned must both be present.

**Severity: high** — a registration is lost and the reader's cells of that type fail with
`ExcelDataConvertException: Converter not found` (`ConverterUtils.java:175-177`).

**Upstream.** Not reported as a lost entry. #3670 and #2628 ask for the copy that removes it; Fesod's fix removes it.
#977 (2019, "Can not find 'Converter' support class String" under a concurrent-write stress test) is a different bug:
the maintainer answered "这个应该就是bug,建议处理方案启动的时候先load一下。下个版本会修复" (a lazy loading race of 2.1.x,
work around by loading at start-up), not this map.

## F3. Concurrent writers use each other's custom converters

**Source.** `WriteContextImpl.java:107` `new WriteWorkbookHolder(writeWorkbook)` → `WriteWorkbookHolder.java:168`
`super(writeWorkbook, null)` → `AbstractWriteHolder.java:226` `setConverterMap(DefaultConverterLoader.loadDefaultWriteConverter())`,
the static `defaultWriteConverter` itself (`DefaultConverterLoader.java:59, 120-155, 162-164`; 31 entries); line 233
puts each custom converter under `buildKey(supportJavaTypeKey())`. A write looks the converter up at
`AbstractExcelWriteExecutor.java:313-315` in the current holder's map; sheet and table holders copy the shared map
(`AbstractWriteHolder.java:228`). Agent's explanation correct.

**Trace (re-run).** `out/verify-logs/FindingWriteConverterCrossTalkTest.classic.log`: `writeA(): A ‖ writeB(): A`.
Writer B's holder puts B, B starts building its lookup key (`BOXING_MAP.get(Integer.class)`), writer A runs whole and
puts A, B's lookup returns A. The agent's `sc`/`jmm` logs fail cleanly (`writeA(): B ‖ writeB(): B`, no tool error);
`GlobalConfiguration` is built there too, but G2 did not strike in those runs. Not run on real threads (same
mechanism as F1, which was).

**Contract.** As F1 (`registerConverter` is the same method of `AbstractParameterBuilder`, inherited by the write
builders). **Severity: high.**

**Upstream.** Known, never fixed: alibaba/easyexcel#2628 (open since 2022-08-05) quotes these lines. Fixed in Fesod by
apache/fesod#893 (commit `bf3d23b5a3`, 2026-04-10, `new HashMap<>(DefaultConverterLoader.loadDefaultWriteConverter())`)
and then #972 (`copyDefaultWriteConverter()`, `AbstractWriteHolder.java:271` on `main`); first release with it:
2.1.0-incubating (2.0.2-incubating, cut from a release branch, still has `loadDefaultWriteConverter()` at line 258).
apache/fesod#729 (closed) reported the same leak between writers.

## Tool gaps

### G1 — identity-based `hashCode()` is 0 in analysed code, real outside (genuine, new; same defect as penpot's G3)

`tests/ToolGapPreRunIdentityHashTest.kt`, method `all`, `out/verify-logs/ToolGapPreRunIdentityHashTest.all.log`.
No EasyExcel code: the companion computes, before the run, `Integer.class.hashCode()` (1229416514), an enum constant's
`hashCode()` (1746572565) and fills a `HashMap` with a data-class key around `Integer.class`. One thread inside the run
asks again: `classHashStable(): false`, `enumHashStable(): false`, `lookup(): missing` (trace: `hash(PreRunTypeKey#1): 0`,
`Array<Node>#1[0] ➜ null`), where the sequential specification gives `true, true, found`; FAIL under `classic`, `sc`
and `jmm` (TOOLGAP lines). What Lincheck does wrong: in analysed code every `hashCode()` call goes to
`Injections.hashCodeDeterministic` (`Injections.java:1058-1075`), which returns `identityHashCodeDeterministic(obj)`
whenever the hash equals the identity hash, and that method returns 0 (`:1110-1114`). Objects whose identity hash was
computed before the run (`Class` objects, enum constants, anything put into a static map) therefore hash differently
inside the run than outside it, and hash structures built before the run miss their keys. In this repository: no
default converter can be found inside a checked execution, and every `ConverterKey` built inside one hashes to 3481
(read keys) or 3524 (write keys, null type). The finding tests look up only keys put inside the run, so their results
do not depend on it (and F1/F2 also reproduce on real threads). Catalogue: not in `data/lincheck-issues.json`; the
same function as L31 (fixed: a value hash of 1 of a new object), a different trigger; the penpot verifier found and
reduced the same defect (`repos/penpot/tests/ToolGapIdentityHashTest.kt`, its G3, "new"). This reproducer adds `Class`
and enum receivers to penpot's plain `Object` key.

### G2 — under `sc`/`jmm` the initial value of a JDK static field resolves to an object of the current execution (genuine, new; L15/L16 family)

`tests/ToolGapStaticPreRunObjectTest.kt`, method `variants`, `out/verify-logs/ToolGapStaticPreRunObjectTest.variants.log`.
Two threads each run `ReducedLocaleConfiguration()`, a constructor of two lines (`flag = Boolean.TRUE`,
`locale = Locale.getDefault()`). `classic`: PASS (6 invocations, exhausted). `sc`: FAIL,
`reducedLocale(): false ‖ reducedLocale(): ClassCastException` ("class ReducedLocaleConfiguration cannot be cast to
class java.util.Locale"). The graph: `T1:3 Alloc ReducedLocaleConfiguration#4`, and both reads of
`Locale.defaultLocale` (`T0:8`, `T1:6`, `rf: T-1:0`, i.e. the initial value) return object `#4`: thread 1 gets its
own new object, thread 0, which reads before `#4` exists, gets `null`. The agent's five-field shape fails the same way
(`agentShape/sc`). Two variants pass: a static of our own class read the same way (`reducedOwnStatic/sc`, 2
executions), and the first attempt without a `Boolean.TRUE` read (`all`: allocation, field write, static read; 2
executions under `sc`; it ran before the companion was extended with the constructor warm-up). What Lincheck does
wrong: the initialization label caches a static field's initial value as an object number
(`EventLabel.kt:240-241`, `staticMemory.computeIfAbsent(location) { memoryInitializer(it) }`, registered through
`getOrRegisterInitialValueID`, `EventStructure.kt:1078-1081`), but the number is not kept for that object (here the
default `Locale`, created by the JDK before the run): a later execution gives the same number to a newly allocated
object, and the read of the static returns that object. In the EasyExcel tests the same read in
`GlobalConfiguration.<init>` (`GlobalConfiguration.java:55`) returns `CacheLocationEnum.THREAD_LOCAL`, and replay
errors follow (`out/logs/FindingReadConverterCrossTalkTest.sc.log`), so the agent's `sc`/`jmm` failures of F1 and F2
are G2, not evidence (the `classic` and real-thread results are). Catalogue: no entry describes this mechanism; it
belongs to the L15/L16 family (objects created outside the analysed code, listed as fixed in `GUIDE-RUN3.md` §1) and
plausibly comes from the numbering of such objects introduced by that fix (`EventStructureObjectTracker.kt:131-142`).
The agent's hypothesis (an init-label number naming another object in a later execution) is confirmed by the graph.

## Runs

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile` | 9 files compiled | — |
| 2 | `hunt-run FindingReadConverterCrossTalkTest classic 120` | FAIL (33 s) | `verify-logs/FindingReadConverterCrossTalkTest.classic.log` |
| 3 | `hunt-run FindingReadConverterLostPutTest classic 120` | FAIL (32 s) | `verify-logs/FindingReadConverterLostPutTest.classic.log` |
| 4 | `hunt-run FindingWriteConverterCrossTalkTest classic 120` | FAIL (28 s) | `verify-logs/FindingWriteConverterCrossTalkTest.classic.log` |
| 5 | `hunt-run FindingReadConverterRealThreadsTest realThreads 200` | FAIL = reproduced (3.2 s): F1 79,053/200,000, F2 5/916 | `verify-logs/FindingReadConverterRealThreadsTest.realThreads.log` |
| 6 | `hunt-run ToolGapPreRunIdentityHashTest all 300` | FAIL = G1 reproduced under classic, sc, jmm | `verify-logs/ToolGapPreRunIdentityHashTest.all.log` |
| 7 | `hunt-run ToolGapStaticPreRunObjectTest all 400` | PASS (G2 not triggered by the box shape) | `verify-logs/ToolGapStaticPreRunObjectTest.all.log` |
| 8 | `hunt-compile` (G2 variants added) | 9 files compiled | — |
| 9 | `hunt-run ToolGapStaticPreRunObjectTest variants 500` | FAIL = G2 reproduced under sc; classic PASS | `verify-logs/ToolGapStaticPreRunObjectTest.variants.log` |

New files: `tests/FindingReadConverterRealThreadsTest.kt`, `tests/ToolGapPreRunIdentityHashTest.kt`,
`tests/ToolGapStaticPreRunObjectTest.kt`. Edited: `explanations/F1.md` (real-thread evidence, a section on the write
path and the lost entry), `explanations/F2.md` (real-thread evidence), `stories/F1.json` (wording of the lookup step);
all three stories pass `--check-story`. Files downloaded for the upstream check (Fesod sources, docs pages) were read in a temporary directory and deleted.
