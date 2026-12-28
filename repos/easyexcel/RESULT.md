# alibaba/easyexcel — com.alibaba:easyexcel:4.0.3, com.alibaba:easyexcel-core:4.0.3

JDK 17. 4.0.3 is the newest release on Maven Central (`maven-metadata.xml`, last updated 2024-09-11). The code lives
in `easyexcel-core`; `easyexcel` only depends on it. The pinned master commit
`aae9c61ab603c04331333782eedd2896d7bc5386` was not cloned: the files under test were fetched from it with
`raw.githubusercontent.com` and are byte-identical to the 4.0.3 sources jar (`AbstractReadHolder`,
`AbstractWriteHolder`, `DefaultConverterLoader`, `ConverterKeyBuild`, `MapUtils`, `AnalysisContextImpl`,
`ConverterUtils`, `AbstractExcelWriteExecutor`, `ReadWorkbookHolder`, `WriteWorkbookHolder`, `ClassUtils`). The
upstream tree lists 323 production Java files in `easyexcel-core/src/main`; the sources jar has the same package
layout. Line numbers below are from the sources jar (`sources/`). Tests run against the released jars (POI 5.2.5,
ehcache 3.9.11, commons-*; slf4j without a binding). No stubs.
11 of the 18 `hunt-*` calls used (1 fetch, 4 compiles, 6 `hunt-run-class`); no jcstress, no herd (no `jmm`-only
failure: every finding is a plain interleaving).

## Scope
EasyExcel reads and writes Excel files, one file per reader or writer object; readers and writers are not shared
between threads. What is shared between the threads of a server that reads or writes several files at once is
static state: the default converter maps, the field-metadata caches of `ClassUtils`, `ThreadLocal` caches, POI's
temp-file strategy and the Ehcache managers. The survey looked at all of it (inventory below).

Tested (2 structures, 3 finding tests):

- `com.alibaba.excel.read.metadata.holder.AbstractReadHolder` with `com.alibaba.excel.converters.DefaultConverterLoader`
  (category (c), check-then-act on shared state). The workbook-level holder of every reader takes the static default
  read converter `HashMap` itself, not a copy, and puts the reader's custom converters into it
  (`AbstractReadHolder.java:97-109`, `DefaultConverterLoader.java:180-191`). Each test operation builds the read
  context of an xlsx reader exactly as `ExcelAnalyserImpl.java:81/101` does (`new DefaultXlsxReadContext(readWorkbook,
  XLSX)`, which builds an `XlsxReadWorkbookHolder`, `AnalysisContextImpl.java:56-64`) with one custom converter, and
  returns which converter the holder finds for the converter's key — the lookup `ConverterUtils.java:173` does during
  a read. Two tests: same key (F1) and two different keys in the same bucket (F2).
- `com.alibaba.excel.write.metadata.holder.AbstractWriteHolder` with the default write converter map: the same
  pattern for writers (`AbstractWriteHolder.java:224-235`, `DefaultConverterLoader.java:162-164`). The operation
  builds `new WriteWorkbookHolder(writeWorkbook)` as `WriteContextImpl.java:107` does, with a `ByteArrayOutputStream`
  and one custom converter (F3).

The default maps are static; each test's initial part restores them (`reset()` puts the library's converter back or
removes the custom keys), so every invocation and the sequential specification start from the same map. The
companion objects build one reader context and one writer holder without custom converters before any run, so class
initialisation does not happen inside a checked execution.

Left out (details in the inventory): `ClassUtils`' caches delegate to `ConcurrentHashMap.computeIfAbsent` and never
mutate a cached value; the `ThreadLocal` caches are per thread by construction; `DataFormatter` is documented as
"a non-thread-safe class"; the temp-file strategy, `FileUtils` and `Ehcache` work on the file system; the shaded
cglib of `easyexcel-support` is Spring Framework's copy of a third-party library, not source in this repository.

## Inventory
Survey: the grep of `GUIDE-RUN3.md` §2 (plus `ThreadLocal`) over the 324 files of the `easyexcel-core` sources jar
matches 12 files. Five are false positives: `addMergedRegionUnsafe` (POI API) in `WriteContextImpl`, `CsvSheet`,
`LoopMergeStrategy`, `OnceAbsoluteMergeStrategy`; `SheetConditionalFormatting`/`rangeConditionalPattern` in
`CsvSheet`/`DataFormatter`; the Javadoc of `CacheLocationEnum`. A second grep for non-final static fields and static
collections found the classes below that the first grep does not match (`DefaultConverterLoader`, the static handler
maps, `DefaultWriteHandlerLoader`, the static configuration knobs). The upstream repository has no other production
JVM code: `easyexcel` and `easyexcel-support` hold one `Empty.java` each (the latter shades Spring's cglib), and
`easyexcel-test` is tests.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.alibaba.excel.converters.DefaultConverterLoader` + `read.metadata.holder.AbstractReadHolder` | registry | static `HashMap` (`allConverter`) filled in a static initialiser, returned by reference by `loadDefaultReadConverter()` and mutated by every workbook-level read holder (`put` of custom converters) without a lock | `tests/FindingReadConverterCrossTalkTest.kt`, `tests/FindingReadConverterLostPutTest.kt` |
| `com.alibaba.excel.converters.DefaultConverterLoader` + `write.metadata.holder.AbstractWriteHolder` | registry | static `HashMap` (`defaultWriteConverter`), returned by reference by `loadDefaultWriteConverter()` and mutated by every workbook-level write holder | `tests/FindingWriteConverterCrossTalkTest.kt` |
| `com.alibaba.excel.util.ClassUtils` (`FIELD_CACHE`, `CLASS_CONTENT_CACHE`, `CONTENT_CACHE`) | cache | `ConcurrentHashMap.computeIfAbsent` (cache location `MEMORY`) | no: delegation to `ConcurrentHashMap`; the cached `FieldCache`/`ExcelContentProperty` objects are mutated only before they are returned from the mapping function (`ClassUtils.java:302-368`); the callers only read them (`ExcelHeadProperty.java:109-113`, `ExcelWriteAddExecutor.java:184-185`, `ModelBuildEventListener.java:146`) |
| `com.alibaba.excel.util.ClassUtils` (`FIELD_THREAD_LOCAL`, `CLASS_CONTENT_THREAD_LOCAL`, `CONTENT_THREAD_LOCAL`) | cache | `ThreadLocal<HashMap>` (default cache location `THREAD_LOCAL`), removed in `finish()` | no: per thread by construction |
| `com.alibaba.excel.util.DateUtils` (`DATE_THREAD_LOCAL`, `DATE_FORMAT_THREAD_LOCAL`) | cache | `ThreadLocal<HashMap>` of `SimpleDateFormat` and is-date flags | no: per thread |
| `com.alibaba.excel.util.NumberDataFormatterUtils` | cache | `ThreadLocal<DataFormatter>` | no: per thread |
| `com.alibaba.excel.metadata.format.DataFormatter` | other | plain fields, `HashMap` format cache | no: "This is a non-thread-safe class." (`DataFormatter.java:51`); one per thread |
| `com.alibaba.excel.util.EasyExcelTempFileCreationStrategy` | lazy init | double-checked locking on a `volatile File dir` + `ReentrantLock` | no: file system (`Files.createDirectories`, `File.exists`); the pattern is the correct one (volatile field) |
| `com.alibaba.excel.util.FileUtils` (`createPoiFilesDirectory`, `tempFilePrefix`, `poiFilesPath`, `cachePath`) | other | installs a new strategy into POI's static `TempFile` strategy field on every call; plain static path fields with setters | no: file system and POI's field; the strategy's only shared fields are a final lock and a null volatile, so a racy publication is harmless; the paths are start-up configuration |
| `com.alibaba.excel.cache.Ehcache` | cache | static Ehcache `CacheManager`s; `synchronized (Ehcache.class)` to re-create a deleted cache directory; per-reader plain fields | no: Ehcache library and file system; the instance is per reader |
| `com.alibaba.excel.cache.MapCache`, `XlsCache`, `selector.SimpleReadCacheSelector`, `EternalReadCacheSelector` | cache | plain fields | no: one per reader |
| `com.alibaba.excel.analysis.v03.XlsSaxAnalyser`, `XlsListSheetListener`, `analysis.v07.handlers.sax.XlsxRowHandler` (static handler maps) | registry | static `HashMap` filled in a static initialiser, read-only afterwards | no: safe publication by class initialisation; the handlers have no fields (checked every handler of `analysis/v03/handlers` and `analysis/v07/handlers`) |
| `com.alibaba.excel.write.handler.DefaultWriteHandlerLoader` | registry | public static `ArrayList` filled in a static initialiser | no: never used after initialisation (`loadDefaultHandler` builds new lists) |
| `com.alibaba.excel.converters.ConverterKeyBuild` (`BOXING_MAP`) | registry | static `HashMap` filled in a static initialiser, read-only | no: safe publication by class initialisation |
| `com.alibaba.excel.analysis.ExcelAnalyserImpl`, `context.WriteContextImpl`, `context.AnalysisContextImpl` | other | per-reader/writer state; `finish()` clears the `ThreadLocal` caches | no: confined to one read or write |
| static configuration knobs (`DateUtils.defaultDateFormat`, `FileTypeUtils.defaultImageType`, `ConverterUtils.defaultClassGeneric`, `UrlImageConverter.urlConnectTimeout`, `PageReadListener.BATCH_COUNT`, …) | other | plain mutable public static fields | no: start-up configuration, no coordination |
| `com.alibaba.excel.support.cglib.*` in `easyexcel-support` (used by `BeanMapUtils.create`) | cache | Spring Framework 5.3.37's repackaged cglib: volatile copy-on-write `WeakHashMap` + `LoadingCache` (`ConcurrentHashMap` + `FutureTask`) | no: third-party code shaded into a jar, no source in this repository; class generation needs class loading |

## Results
Custom scenarios, 5000 invocations, checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm`
does not pass, then `classic` if `sc` does not pass either.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingReadConverterCrossTalkTest | com.alibaba.excel.read.metadata.holder.AbstractReadHolder (+ DefaultConverterLoader) | reset(); readA() ‖ readB() | FAIL | FAIL (tool gap G2: ClassCastException) | FAIL (G2) | BUG-SC (F1) |
| FindingReadConverterLostPutTest | com.alibaba.excel.read.metadata.holder.AbstractReadHolder (+ DefaultConverterLoader) | reset(); readA() ‖ readB(); convertA(), convertB() | FAIL | FAIL (G2) | FAIL (G2) | BUG-SC (F2) |
| FindingWriteConverterCrossTalkTest | com.alibaba.excel.write.metadata.holder.AbstractWriteHolder (+ DefaultConverterLoader) | reset(); writeA() ‖ writeB() | FAIL | FAIL | FAIL | BUG-SC (F3) |
| ToolGapPreexistingKeyHashTest | (checker) a `HashMap` filled before the run, keys hashed from a `Class` | plainLookup(), libraryLookup() | FAIL | FAIL | FAIL | TOOL-GAP (G1) |
| ToolGapStaticInitialValueTest | (checker) a constructor that reads `Locale.getDefault()` and an enum constant | plain() ‖ plain(); library() ‖ library() | PASS | FAIL | FAIL | TOOL-GAP (G2) |

The three finding tests fail under `classic` with a valid interleaving trace (the evidence). Under `sc` and `jmm` the
two read tests fail for the wrong reason: in the failing executions the read of `Locale.defaultLocale` inside
`GlobalConfiguration.<init>` returns `CacheLocationEnum.THREAD_LOCAL` and throws `ClassCastException` (G2), so these
two `sc`/`jmm` failures are not evidence for or against F1/F2. The write test's `sc` and `jmm` failures are clean
(`writeA(): B | writeB(): B`, no tool error in the logs). `classic` of `ToolGapStaticInitialValueTest` passed after
12 invocations with both scenarios exhausted.

## Findings
F1–F3 have one root cause and one fix: the workbook-level holders write into `DefaultConverterLoader`'s static maps,
which `loadDefaultReadConverter()`/`loadDefaultWriteConverter()` return by reference. Returning a copy (or copying in
the holders, as the sheet-level holders already do at `AbstractReadHolder.java:100`/`AbstractWriteHolder.java:228`)
removes all three. They are listed separately because they are two code sites and two distinct effects (a reader
using another reader's converter; a reader's converter lost by the unsynchronised `HashMap`); merge them if one
finding per root cause is preferred.

### F1. Concurrent readers use each other's custom converters: AbstractReadHolder puts them into the shared static default map — BUG-SC
- Test: `tests/FindingReadConverterCrossTalkTest.kt`; logs: `out/logs/FindingReadConverterCrossTalkTest.classic.log`
  (FAIL, trace), `.sc.log`/`.jmm.log` (FAIL with the G2 `ClassCastException`); `out/logs/pinned/` holds a rerun of a
  variant that built a plain reader in the initial part, which did not avoid G2 (the code was reverted).
- Scenario and observed results (`classic`):
  ```
  | reset(): void |            |
  | readA(): A    | readB(): A |
  ```
- Explanation: `ExcelAnalyserImpl` builds the read context (lines 81/101), whose `AnalysisContextImpl` builds an
  `XlsxReadWorkbookHolder` (lines 59-60) → `ReadWorkbookHolder.java:136` `super(readWorkbook, null)` →
  `AbstractReadHolder.java:98` `setConverterMap(DefaultConverterLoader.loadDefaultReadConverter())`, which returns
  the static `HashMap allConverter` itself (`DefaultConverterLoader.java:60, 67-68, 180-191`); line 105 then
  `put`s each custom converter into that shared map. In the trace thread 2 (reader B) puts converter B under
  `(Integer, STRING)` (`AbstractReadHolder.java:105`, `HashMap.putVal` replaces `IntegerStringConverter`, lines
  652-654), starts its lookup, thread 1 (reader A) puts converter A under the same key, and thread 2's lookup returns
  converter A. Plain `HashMap` accesses, no lock: an interleaving. In a real read, the lookup is
  `ConverterUtils.java:173` on the sheet holder's map, which is copied from the shared map when the sheet starts
  (`AbstractReadHolder.java:100`); a registration of another reader before that copy has the same effect.
- Contract: `AbstractParameterBuilder.java:38-44`, Javadoc of `registerConverter`, a method of the per-read builder:
  "Custom type conversions override the default."; `BasicParameter.java:30-33` (the per-read `customConverterList`):
  "Custom type conversions override the default". A converter registered on one read is a parameter of that read;
  nothing documents it as process-wide. EasyExcel is meant to run reads and writes concurrently: per-thread caches
  (`CacheLocationEnum.THREAD_LOCAL`, the default), and `ExcelBuilderImpl.java:29-32` "Create temporary cache directory
  at initialization time to avoid POI concurrent write bugs".
- Hardware: not needed (an interleaving; `classic` reproduces it).
- Upstream: known, not fixed. alibaba/easyexcel#3670 (open, 2024-01-23) "DefaultConverterLoader.loadDefaultReadConverter()
  存在并发问题" describes exactly this override under concurrency; #3129 (2023-04-20, the global default converter map is
  modified, other reads/exports use the custom converter) was closed on 2023-04-25 by a maintainer asking whether it was
  still a problem, without a fix. Unchanged in 4.0.3 and on master `aae9c61a` (identical files). The project is in
  maintenance mode (README "维护公告").
- Confidence: high. The trace is a valid interleaving of two plain `HashMap` operations. Under the checker the in-run
  keys hash differently from the real JVM (G1), so the `reset()` put inserts a new node instead of replacing the
  default's value; the replace-then-replace sequence of the two readers is the same as on a real JVM.

### F2. Two readers registering converters for different types at once can lose one: unsynchronised HashMap.put on the shared default map — BUG-SC
- Test: `tests/FindingReadConverterLostPutTest.kt`; logs: `out/logs/FindingReadConverterLostPutTest.classic.log`
  (FAIL, trace), `.sc.log`/`.jmm.log` (FAIL with the G2 `ClassCastException`).
- Scenario and observed results (`classic`; types `java.lang.Number` for A and `java.lang.StringBuilder` for B):
  ```
  | reset(): void       |            |
  | readA(): A          | readB(): B |
  | convertA(): A       |            |
  | convertB(): missing |            |
  ```
- Explanation: same path as F1, but the two readers put different keys, `(Number, STRING)` and
  `(StringBuilder, STRING)`. The shared map is a plain `HashMap` of 64 buckets (`new HashMap<>(54)`,
  `DefaultConverterLoader.java:68`, `MapUtils.java:72-73, 111-122`; 37 entries). In the trace thread 1's
  `HashMap.putVal` walks the bucket's chain and reads the last node's `next == null` (`HashMap.java:639`, JDK 17),
  thread 2 runs its whole `put` and links its node into that `next` (line 640) and finds its converter, then
  thread 1 writes its own node into the same `next` (line 640), unlinking thread 2's node. Reader B's key is gone
  although its `put` returned; `convertB()` finds nothing, which in a real read is
  `ExcelDataConvertException: Converter not found, convert STRING to java.lang.StringBuilder`
  (`ConverterUtils.java:175-177`). The same race exists on an empty bucket (`tab[i] == null` / `tab[i] = newNode`,
  lines 628-629) and around a resize; it needs both keys in one bucket, which on a real JVM depends on the identity
  hash codes of the two `Class` objects. The test picks, at class initialisation and with this JVM's real hash codes,
  the first pair of 40 candidate types whose keys share a bucket (printed in each log: `Number` and
  `StringBuilder`, bucket 6, the same in all three JVMs). Under the
  checker every key built inside the run hashes to 3481, bucket 25 (G1), so the collision is certain there; the
  chosen pair makes the reported execution one that the real JVM of the run could also take.
- Contract: as F1 — the reader's own registered converter ("Custom type conversions override the default.",
  `AbstractParameterBuilder.java:38-44`) is missing although no one removed it; no sequential order of the two
  registrations loses an entry.
- Hardware: not needed (an interleaving). Not run on real threads.
- Upstream: not reported as such; the open issue #3670 and #2628 ask for the shared map to be copied, which fixes this
  too. #977 (2019, closed) reports `Can not find 'Converter' support class String` under a concurrent-write stress
  test, the symptom of a lost or racing entry, without a diagnosis; the 2019 code (2.1.x) is not checked.
- Confidence: high for the interleaving (a textbook `HashMap` insert race, shown in the trace); medium for its
  frequency in practice (needs two readers with custom converters for different types in one bucket, or a resize).

### F3. Concurrent writers use each other's custom converters: AbstractWriteHolder puts them into the shared static default write map — BUG-SC
- Test: `tests/FindingWriteConverterCrossTalkTest.kt`; logs: `out/logs/FindingWriteConverterCrossTalkTest.{classic,sc,jmm}.log`.
- Scenario and observed results: `classic` `writeA(): A | writeB(): A`; `sc` and `jmm` `writeA(): B | writeB(): B`.
- Explanation: `WriteContextImpl.java:107` `new WriteWorkbookHolder(writeWorkbook)` → `WriteWorkbookHolder.java:168`
  `super(writeWorkbook, null)` → `AbstractWriteHolder.java:226`
  `setConverterMap(DefaultConverterLoader.loadDefaultWriteConverter())`, the static `HashMap defaultWriteConverter`
  itself (`DefaultConverterLoader.java:59, 120-121, 162-164`); line 233 `put`s each custom converter under
  `buildKey(javaType)`. In the `classic` trace writer B puts converter B under `(Integer, null)` (replacing
  `IntegerNumberConverter`), writer A puts converter A under the same key, and writer B's lookup returns converter A.
  A write looks converters up with the same key (`AbstractExcelWriteExecutor.java:313-315`; the target type is null
  except for CSV, line 311) in the current sheet/table holder's map, copied from the shared one (line 228).
- Contract: as F1 (`registerConverter` is on the same `AbstractParameterBuilder`, inherited by the write builders).
- Hardware: not needed.
- Upstream: known, not fixed: #2628 (open, 2022-08-05) "构建 ExcelWriter 对象时，使用自定义转换器会覆盖默认的Converter" quotes
  these lines and says the global static map is overwritten for other Excel operations.
- Confidence: high (all three checkers, clean logs).

## Tool gaps and limitations met
- **G1 — hash codes of objects created before the run are 0 inside the analysed code** (all three checkers;
  `tests/ToolGapPreexistingKeyHashTest.kt`, logs `out/logs/ToolGapPreexistingKeyHashTest.*.log`). Every `hashCode()`
  call in analysed code goes to `Injections.hashCodeDeterministic`, which returns 0 for every object that does not
  override `hashCode()` (`identityHashCodeDeterministic`, `lincheck-src/bootstrap/src/sun/nio/ch/lincheck/Injections.java:1058-1074,
  1110-1113`) — also for `Class` objects and enum constants that existed before the run. A key whose hash is built from
  them (a data class around `Integer.class`; EasyExcel's `ConverterKey(Class, CellDataTypeEnum)`, Lombok
  `hashCode`, `ConverterKeyBuild.java:47`) gets another hash inside the run than when a static map was filled, so the
  lookup misses: `plainLookup(): missing`, `libraryLookup(): missing` already in the single-threaded initial part,
  where the sequential specification gives `found`. Consequence for this repository: no default converter can be
  found inside a checked execution, and every `ConverterKey` built inside one hashes to 3481 (bucket 25) or 3524
  (bucket 4). The finding tests look up only keys put inside the run, so their results do not depend on it; F2's
  bucket collision is forced by it (see F2). Related to L31 (same function), but a different trigger: pre-existing
  objects, not a value hash of 1. Effect: false failure.
- **G2 — under `sc`/`jmm` the initial value of the static `Locale.defaultLocale` resolves to another object**
  (`tests/ToolGapStaticInitialValueTest.kt`, logs `out/logs/ToolGapStaticInitialValueTest.{sc,jmm}.log`; `classic`
  passes). Two threads each build an object whose constructor calls `Locale.getDefault()`; the read of
  `Locale.defaultLocale` reads from `Init` the value `PlainConfiguration#5`, the object one thread is constructing
  (`ToolGapStaticInitialValueTest.sc.log`, events T0:9 and T1:7), and `Locale.getDefault()` throws
  `ClassCastException` (or returns null: `NullPointerException: getDefault(...) must not be null`). In the EasyExcel
  tests the same read returns `CacheLocationEnum.THREAD_LOCAL` (`FindingReadConverterCrossTalkTest.sc.log`, T0:124,
  T1:76), followed by `Expected to replay event … Write(GlobalConfiguration@27::locale, 0)` errors. Building a plain
  reader in the initial part first does not help: the read in the initial part already returns the enum
  (`out/logs/pinned/FindingReadConverterCrossTalkTest.sc.log`, T0:87). Hypothesis, not verified in the code: the init
  label caches the static field's initial value as an object number (`EventLabel.kt:228-241`), and objects first seen
  in an execution are numbered in the order they are met, so the cached number names another object in a later
  execution — the L20 / L15-L16 family, which the integration build lists as partly fixed. Effect: false failure
  (crash inside the operation). Every EasyExcel holder builds a `GlobalConfiguration`, so `sc`/`jmm` results of
  EasyExcel holder code are unreliable; the write test happened not to hit it.

## Notes
- The tests use the default package. All tested classes are public; no `--add-opens`.
- The finding tests return tags (`A`, `B`, `default`, `missing`) of the converter a holder's map holds, not library
  objects. `TagConverter` (`tests/Support.kt`) is a test converter that overrides only `supportJavaTypeKey()` and
  `supportExcelTypeKey()`, which are all that registration uses.
- The sequential specification is the test class itself (default). It reproduces the library's sequential behaviour
  of the shared map (a later registration overrides an earlier one in every reader), so the failures above are only
  the executions that no sequential order explains.
- Not tested: the `ConcurrentModificationException` a sheet holder's `new HashMap<>(sharedMap)`
  (`AbstractReadHolder.java:100`) can throw when another reader registers a converter during the copy; the lost-entry
  race (F2) on the write map; a reader without custom converters picking up another reader's converter (#3129),
  which is sequential.
