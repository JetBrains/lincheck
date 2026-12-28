# iBotPeaches/Apktool — org.apktool:apktool-lib:3.0.3, org.apktool:brut.j.util:3.0.3

## Scope
JDK 17. Published artifacts of the newest release, 3.0.3 (tag `v3.0.3`, commit
`18b5e99cb56ff9451e8aa55b065dcf5bbd616975`), fetched without their dependencies (`HUNT_INTRANSITIVE=1`): `apktool-lib`
(for `ResId`), `brut.j.util` (for `BackgroundWorker`) and `brut.j.common` (fetched, not needed by the tests). The tested
classes need nothing else. The survey read the production sources of the pinned commit
`111870fc920b8645e13dd63393ce8b40657afe94` (sparse clone of every `src/main` tree, 89 Java files in `brut.apktool`,
`brut.j.common`, `brut.j.util`, `brut.j.xml`, `brut.j.yaml`, `brut.j.zip`; `upstream/` deleted afterwards) and then the
3.0.3 sources jar. `BackgroundWorker.java` is byte-for-byte the same in both. `ResId.of` and the static cache are the same
(the two files differ only in `equals`, rewritten on main by #4220). Line numbers below are those of the 3.0.3 sources
(`sources/`), which match the pinned commit for `ResId.java`. 14 of the 18 `hunt-*` calls used.

Survey: the grep of `GUIDE-RUN3.md` §2 plus `ExecutorService|Executors|ThreadLocal|Future|Thread\b`, then a search for
mutable static state (`static` fields holding collections). Apktool is a command-line tool around a library. Only 8
production files match the grep at all, and there is no relaxed access mode anywhere (`lazySet`, `setRelease`,
`VarHandle`, `Unsafe`, field updaters: none). Its only parallelism is the `-j/--jobs` option. `ApkDecoder` and
`ApkBuilder` submit one smali job per dex file to a `BackgroundWorker`, a fixed thread pool. They keep decoding resources
(or running aapt2) on the calling thread and then join with `waitForFinish()`. The jobs share three things:
- a first-error `AtomicReference`, read by `get()` and written by `compareAndSet(null, ex)`;
- the `SmaliDecoder`, whose dex container is eagerly initialised on the constructing thread. Its comment says
  "ZipDexContainer is lazily initialized and not thread-safe"; its results go into an `AtomicInteger` minimum and a
  `ConcurrentHashMap` key set;
- the static `Log` cache (a `ConcurrentHashMap`).

The resource table is built and read by the calling thread only, so the brief's "resource tables are not thread-safe"
causes no race inside one decode. But the library has one process-wide mutable structure on the resource path:
`ResId.of`, which interns every resource id in a static, unsynchronised `HashMap`. It is shared by every decoder and
framework install in the JVM, whatever instance they belong to. The release is published for in-process use: INTERNAL.md
says "plugin authors can directly integrate". So this cache was the most valuable target.

Tested:
- `brut.androlib.res.table.ResId` (`of(int)`): two threads resolve two new ids, the way two decoders of different APKs
  in one JVM would.
- `brut.util.BackgroundWorker` (`submit` + `waitForFinish` + `shutdownNow`), the join point of parallel decoding: a
  litmus program in which jobs write plain fields and the owner reads them after `waitForFinish()`.

Left out: `SmaliDecoder`, `ApkDecoder` and `ApkBuilder` as wholes. They need a real APK or decoded project on disk, and
Baksmali/smali run their own thread pools inside `decode()`. Their cross-thread part is `BackgroundWorker` (tested) plus
`AtomicReference`/`AtomicInteger`/`ConcurrentHashMap` calls that are correct by reading (see the inventory).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `brut.androlib.res.table.ResId` (static `sCache`, `of(int)`) | cache | static unsynchronised `HashMap` filled by `computeIfAbsent(id, ResId::new)` (ResId.java:25, 33-35); called for every resource entry and reference while parsing `resources.arsc` and binary XML (e.g. BinaryResourceParser.java:439, BinaryXmlResourceParser.java:682) and by `Framework.install` (Framework.java:117-119) | `tests/FindingResIdConcurrentOfTest.kt` |
| `brut.util.BackgroundWorker` | pool | `Executors.newFixedThreadPool` + plain `ArrayList<Future>` touched by the owner only + `volatile boolean mSubmitAllowed`; `waitForFinish()` calls `Future.get()` on every recorded future (BackgroundWorker.java:32-50) | `tests/BackgroundWorkerLitmusTest.kt` |
| `brut.androlib.ApkDecoder` (parallel smali decoding) | other (fork/join) | jobs check `mFirstError.get() == null`, run, `compareAndSet(null, ex)` on failure (ApkDecoder.java:150-163); the owner joins with `waitForFinish()` and rethrows the first error (lines 87-92); `mSmaliDecoder` is a plain field written before the jobs are submitted | no: needs an APK on disk and Baksmali's own thread pool; the join is `BackgroundWorker` (tested), the error slot an `AtomicReference` CAS (correct by reading) |
| `brut.androlib.ApkBuilder` (parallel smali building) | other (fork/join) | same first-error protocol (ApkBuilder.java:162-176) around `SmaliBuilder.build` | no: needs a decoded project on disk and the smali compiler; same protocol as `ApkDecoder` |
| `brut.androlib.smali.SmaliDecoder` | counter | `AtomicInteger.updateAndGet` minimum of the dex API levels, `ConcurrentHashMap.newKeySet()` of decoded dex names; dexlib2 `ZipDexContainer` initialised on the constructing thread (SmaliDecoder.java:42-53) | no: the constructor opens the APK, `decode()` runs Baksmali's thread pool and writes files; the minimum is a CAS loop, the results reach the owner through `Future.get()` |
| `brut.androlib.smali.SmaliBuilder` | other | immutable (`mApiLevel` final), a new `DexBuilder` per `build()` | no: no shared mutable state |
| `brut.common.Log` | cache | static `ConcurrentHashMap.computeIfAbsent(tag, Logger::getLogger)` | no: delegates to a JDK concurrent map |
| `brut.util.Jar` (3.0.3) / `brut.util.JarUtils` (main) | cache | 3.0.3: static `HashMap` get-extract-put without a lock (Jar.java:41-48); main: the same under `synchronized (sTmpCache)`, plus a synchronised shutdown hook (#4244) | no: extracts files to the temp directory; its only caller (`AaptManager`, the aapt2 binary) runs on the calling thread; a lost race only extracts the binary twice; fixed on main |
| `brut.util.OS` (3.0.3) / `brut.util.SystemUtils` (main) | other | stream-forwarder threads and a `FutureTask`/cached pool reading an external process's output | no: needs an external process (aapt2) |
| `brut.androlib.res.table.ResTable`, `ResPackage`, `ResDecoder` | registry | plain `HashMap`s/`ArrayList`s | no: not thread-safe by design; built and read by the decoding thread only |
| `brut.util.BinaryDataInputStream` | other | `synchronized mark/reset` (overrides of `InputStream`) | no: a single-threaded stream; the keyword only mirrors `InputStream` |
| `brut.androlib.res.decoder.BinaryXmlResourceParser` | other | plain `mFirstError` field | no: single-threaded parser state |
| `brut.apktool.Main` (apktool-cli) | other | static `Options`/`Config` fields | no: CLI entry point, one thread |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingResIdConcurrentOfTest` | `brut.androlib.res.table.ResId` | `of(0x7f010002)` ‖ `of(0x7f010003)` (custom scenario) | FAIL | FAIL | FAIL | BUG-SC (F1, candidate) |
| `BackgroundWorkerLitmusTest` | `brut.util.BackgroundWorker` | `submit(job a)`, `submit(job b)`, `waitForFinish()`, read, `shutdownNow()` (litmus) | PASS (200 invocations); 2000 invocations: TIMEOUT | FAIL (tool gap) | FAIL (tool gap) | NO-FINDING (classic); TOOL-GAP under sc/jmm |
| `ToolGapInterruptParkedTest` | — (JDK `LinkedBlockingQueue.take`, `LockSupport.park`) | interrupt a thread blocked after a latch handshake | PASS | FAIL | FAIL | TOOL-GAP |

`FindingResIdConcurrentOfTest.realThreads` (no Lincheck, two real threads, fresh ids): FAIL, i.e. reproduced.
`ResId.of` threw `ConcurrentModificationException` 1,083 times in 800,000 calls (478 in phase A, 40 rounds × 2 × 5,000;
605 in phase B, 2 × 200,000). Afterwards 796,866 of the 800,000 ids were in the cache, so 3,134 insertions were lost
(log `out/logs/FindingResIdConcurrentOfTest.realThreads.log`).

## Findings
### F1. Two threads that resolve new resource ids at the same time make `ResId.of` throw `ConcurrentModificationException` — BUG-SC (candidate)
- Test: `tests/FindingResIdConcurrentOfTest.kt`, logs: `out/logs/FindingResIdConcurrentOfTest.{classic,sc,jmm,realThreads}.log`
- Scenario and observed results (classic report; sc and jmm report the same results):
  ```
  | ------------------------------------------------------------------------------- |
  |          Thread 1          |                      Thread 2                      |
  | ------------------------------------------------------------------------------- |
  | of(2130771970): 2130771970 | of(2130771971): ConcurrentModificationException #1 |
  | ------------------------------------------------------------------------------- |
  #1: java.util.ConcurrentModificationException
      at java.base/java.util.HashMap.computeIfAbsent(HashMap.java:1221)
      at brut.androlib.res.table.ResId.of(ResId.java:34)
  ```
- Explanation: `ResId` keeps `private static final Map<Integer, ResId> sCache = new HashMap<>();` (ResId.java:25), and
  `of(int id)` returns `sCache.computeIfAbsent(id, ResId::new)` (line 34) with no lock. In JDK 17,
  `HashMap.computeIfAbsent` reads `modCount` into a local (HashMap.java:1219) and runs the mapping function (line 1220).
  Then it throws `ConcurrentModificationException` if `modCount` changed (line 1221). An insertion by another thread sets
  `modCount = mc + 1` (line 1236). In the classic trace, thread 2 finds slot 2 empty, reads `modCount` 4 and builds its
  `ResId`. Thread 1 then runs a whole `of(0x7f010002)`: it finds slot 3 empty, inserts its node and sets `modCount` to 5.
  Thread 2 reads `modCount` 5 and throws. This is a plain interleaving, so all three checkers fail. Two real threads hit it
  1,083 times in 800,000 calls, and lost 3,134 insertions besides. Lost insertions are harmless for this cache
  (`ResId.equals` compares the id), but the exception escapes from the parser: `ApkDecoder.decode` in 3.0.3 has only a
  `finally` block, so the caller's decode fails. `ResId.of` runs for every entry of `resources.arsc`
  (BinaryResourceParser.java:439), for every reference and for every resource map of a binary XML file
  (BinaryXmlResourceParser.java:682). So two resource decodes that overlap in one JVM call it constantly.
- Contract: no Javadoc on `ResId`, `ApkDecoder` or `Framework` gives a threading contract either way. The library is
  published for in-process use: INTERNAL.md:37 (pinned commit) says "New to Apktool is publishing releases to Maven,
  so plugin authors can directly integrate.", and the merged PR #4244 speaks of "Those who use Apktool as a library".
  Every `ApkDecoder` has its own `Config`, APK file, `ResDecoder` and `ResTable`. `ResId.of` is the one hidden
  process-wide mutable structure on that path, so two decoders that share no object still fail. The violated contract
  is therefore the evident one: independent instances of a library class can be used from different threads. It is not
  a quoted sentence. Counter-evidence: Apktool's own CLI touches resources from one thread only. A closed, unmerged
  outside PR (#4148, 2026-06-08) listed "`ResId` ConcurrentHashMap" among about 36 changes, and the only comment in its conversation, by
  IgorEisberg (author of the merged refactorings #4071 and #4244), was "Many of these changes show a lack of
  understanding of the design and flow of the code.".
- Hardware: not needed (plain interleaving); reproduced with two real threads on this machine (above).
- Upstream: no issue found (issue search for `ConcurrentModificationException`, "thread safe", "thread-safe",
  "concurrently", `ResId`); the cache is unchanged on main `111870fc`; PR #4148 (closed, not merged) proposed a
  `ConcurrentHashMap`.
- Confidence: medium. The failure is certain: all three checkers and real threads show it. The open question is whether
  Apktool supports two decodes at once in one JVM. A maintainer statement either way, or a known library user that
  decodes in parallel, would settle it.

## Tool gaps and limitations met
- **`Thread.interrupt()` does not wake an already parked thread under `sc`/`jmm`** (new; not in
  `LINCHECK-OPEN-DEFECTS.md`). `tests/ToolGapInterruptParkedTest.kt` has two programs. In each, the child signals through
  a `CountDownLatch` and then blocks, in `LinkedBlockingQueue.take()` or in a `while (!interrupted) LockSupport.park()`
  loop. The main thread waits for the signal, interrupts the child and joins it. `classic` passes both (500 invocations
  each). `sc` and `jmm` report "Concurrent test has hung … All unfinished threads are in deadlock" with
  `completed=0`: the trace shows `PARK`, then `Thread#1.interrupt()`, then `Thread#1.join()`, and the child never
  resumes. Consequence: no JDK thread pool can be shut down under the experimental checker. `shutdownNow()` interrupts
  the idle workers parked in `LinkedBlockingQueue.take()`, and every execution of `BackgroundWorkerLitmusTest` ends as a
  deadlock, although the owner thread had already returned `"1/2"` in it (`out/logs/BackgroundWorkerLitmusTest.sc.log`,
  `.jmm.log`). In the kit's `lincheck-src`, `ManagedStrategy.unblockInterruptedThreads()` is called only from
  `ModelCheckingStrategy` (line 98). This is a hint, not a diagnosis. A first version of the reproducer had no latch.
  It passed under `jmm` with `exhausted=true completed=1`, because its only execution interrupts the child before it
  blocks (`out/logs/ToolGapInterruptParkedTest.first-version-without-latch.jmm.log`). It is not evidence.
- `BackgroundWorkerLitmusTest.classic` with 2000 invocations ran past the 120-second timeout without a report
  (`out/logs/BackgroundWorkerLitmusTest.classic-2000-invocations.log`). With 200 invocations it passed in 57 seconds.
  Each invocation explores `ThreadPoolExecutor`'s start, queue and shutdown, so the first run was slowness, not a hang.

## Notes
- `FindingResIdConcurrentOfTest` removes its two ids from the static cache in the test constructor (two O(1)
  `HashMap.remove` calls through a reference taken by reflection in the companion object). Otherwise the cache would
  survive between invocations and later invocations would find both ids. The companion object also loads `ResId` and the
  `ResId::new` lambda once, outside the checker.
- `realThreads` ran three times. The first version did one round of 2 × 200,000 calls, then scanned the cache from the
  main thread. It did not finish within 120 seconds and printed nothing. Its log held only the TIMEOUT line and was
  overwritten by the later runs. The cause was not diagnosed: a cycle in a bin after concurrent resizes would explain it,
  but nothing showed it. The second version (40 rounds × 2 × 5,000) reported 3,198 exceptions in 400,000 calls in
  140 ms. The third version, the one in the file, adds the large round and the scan, each with a 30-second join timeout
  and a stack dump. It finished in 830 ms with the counts above and no hang. Only the third version's log is kept.
- Stubs: none. Upstream sources were read only; nothing was compiled from them.
- `coordinates.txt` lists the three fetched artifacts; `fetch-commands.txt` the command.
