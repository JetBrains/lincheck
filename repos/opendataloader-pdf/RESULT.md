# opendataloader-project/opendataloader-pdf — github:opendataloader-project/opendataloader-pdf@f4993de31bf677005e37071b880fdefb4934c499 (read; nothing compiled or run)

The brief pins commit `f4993de31bf677005e37071b880fdefb4934c499` on `main`.
A sparse clone made on 2026-12-12 got that commit as `HEAD`, so the branch has not moved since the brief.
The newest release is `org.opendataloader:opendataloader-pdf-core:2.6.0` on Maven Central (tag `v2.6.0` =
`1087bb3c`). The pinned commit is 5 commits ahead of it, and none of the 5 touches concurrent code
(GitHub compare `v2.6.0...f4993de`: a CLI output-name collision check and a PDF-header helper), so everything below
holds for 2.6.0 too. All line numbers are from the pinned commit.
**No structure was tested**: the repository has no concurrent primitive of its own that a Lincheck test could check
against a contract (see Scope and Inventory).
0 of the 18 `hunt-*` calls were used: no fetch, no `hunt-javac`, no compile, no run, no jcstress, no herd.
JDK: not applicable (17 by default).

## Scope
OpenDataLoader PDF is a PDF-to-Markdown/JSON/HTML converter built on veraPDF (`wcag-algorithms`, `parser`).
The JVM code is the `java/` Maven build: `opendataloader-pdf-core` (103 production files) and
`opendataloader-pdf-cli` (1 file, `CLIMain`). The rest of the repository is Python and Node wrappers that start the
JAR as a subprocess, a Python hybrid server, docs and skills; it holds no JVM code (`upstream-files.txt`: all 238
JVM files are under `java/`, 134 of them tests).

Survey (all over `java/*/src/main`, tests excluded):

- The grep of `GUIDE-RUN3.md` §2 matches 6 files: `HybridDocumentProcessor` (5), `StaticLayoutContainers` (4),
  `HybridClient` (3), `DoclingFastServerClient` (3), `HybridClientFactory` (2), `DocumentProcessor` (1).
  There is no `synchronized`, no lock, no atomic, no `wait`/`notify`, no `VarHandle`/`Unsafe` and no relaxed access
  anywhere in the production code; the only `volatile` fields are the five "last run" statics of
  `HybridDocumentProcessor`.
- A second grep for `ThreadLocal`, `ForkJoin`, `parallel`, `Executor`, `new Thread`, `Future` and for static
  mutable fields (non-final statics, static final collections) adds the `--threads` page loops and
  `closeOnNewThread` of `DocumentProcessor`, the `ThreadLocal` scratch state of `ParagraphProcessor`,
  `TableBorderProcessor` and `SerializerUtil`, and the plain statics of `LevelProcessor` and
  `TaggedDocumentProcessor`. The other static collections (`Config`, `ListProcessor`, `BulletedParagraphUtils`,
  `CLIOptions`, `SanitizationRulesLoader`) are filled in static initialisers and only read afterwards.

What the concurrency is. The library keeps the state of one extraction in thread-local "static containers"
(its own `StaticLayoutContainers` and veraPDF's `StaticContainers`, `StaticResources`, …), so one thread runs one
extraction. The one concurrent mode is the experimental `--threads N` (`Config.setThreads`), documented as
"Values >1 (experimental) run pages in parallel for faster throughput; output may vary slightly on some PDFs […]
Applies to the native Java pipeline only; ignored in --hybrid mode" (`CLIOptions.java:235-238`).
In that mode `DocumentProcessor.processDocument` (`DocumentProcessor.java:393-592`) runs three per-page loops as
`IntStream.parallel()` inside a fresh `ForkJoinPool(threads)` (line 449), each submitted and joined with
`pool.submit(…).get()` (lines 458/475, 499/517, 540/554); everything cross-page runs on the calling thread between
the loops. A worker first copies the caller's thread-local state into its own (`propagateState`, lines 419-440,
"A worker starts with none of the caller's ThreadLocal state, so every value one reads has to be set here; values a
worker writes do not", lines 415-417). The page results go into an `ArrayList` pre-sized by `nCopies` with `set` at
distinct indices; the page artifacts are pre-fetched into an array by the calling thread before the first submit
(lines 442-446). Every hand-off between the calling thread and the workers is a `ForkJoinTask` submit/`get` edge.

What the workers share, and why none of it is a testable primitive of this repository:

- `StaticLayoutContainers.headings`, a `Collections.synchronizedList(new LinkedList<>())`
  (`StaticLayoutContainers.java:47`), to which loop 3 adds headings (`HeadingProcessor.java:204`) and which the
  calling thread reads after the loop (`HeadingProcessor.detectHeadingsLevels`, line 417). The levels are computed
  from a `TreeMap` keyed by text style, not from the list order. A JDK synchronized collection used only through
  `add` and a read after the join.
- `StaticLayoutContainers.embeddedImageBytes`, a `ConcurrentHashMap` shared through `propagateState`; it is used
  during output generation on the calling thread only (comment at `StaticLayoutContainers.java:157-160`).
- veraPDF objects (third-party code, read to check how the repository shares them): `TableBordersCollection` keeps
  one `SortedSet` per page, and a worker removes and looks up only the tables of its own page
  (`TableBorderProcessor.java:99, 128`). `LinesCollection` fills plain `HashMap`s lazily, for all pages at once
  (`LinesCollection.java:41-48`, `parseLines()` at 50-60), which would race if two workers triggered it. But the
  calling thread triggers it in `preprocessing()` before any loop (`DocumentProcessor.java:907-908` →
  `LinesPreprocessingConsumer.findTableBorders`, which asks every page for its line count), so the loop-2 reads of
  `TextDecorationProcessor.java:64-65` find every key present and only read the map.

So the cross-thread hand-offs in the repository's own code are fork/join edges of `ForkJoinPool`, a JDK
synchronized list and a `ConcurrentHashMap`. Testing the page loops themselves would need a thread pool (which the
checker does not run) and a parsed veraPDF document of a real PDF; they are private static code with no seam for a
direct executor. The remaining shared-looking state is thread-confined (`ThreadLocal`), documented as
single-threaded, or process-wide statics used by one extraction at a time with no promise of concurrent
extractions (Inventory). The brief's hint ("probably little own concurrency") is confirmed.

## Inventory
Classes with logic of their own that touch threads or shared state. The veraPDF row is third-party code, listed
because the repository shares those objects with its workers.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.opendataloader.pdf.processors.DocumentProcessor` (`processDocument`, the `--threads` page loops) | scheduler | `new ForkJoinPool(threads)` + three `IntStream.parallel()` loops, each `pool.submit(…).get()`; per-worker `propagateState` copy of the caller's thread-local state; results by `ArrayList.set` at distinct indices; artifacts pre-fetched into an array before the first submit (lines 393-592) | no: thread pool (not run by the checker) over a parsed veraPDF document of a real PDF, private static code with no executor seam; every hand-off is a `submit`/`get` edge, and the shared objects are the rows below |
| `DocumentProcessor.sortContents` (`xycut` with `threads > 1`) | scheduler | `IntStream.parallel()` on the common pool, `contents.set` at distinct indices; `XYCutPlusPlusSorter` has no static or thread-local field, and the call site says "per-page, stateless — safe to parallelize" (lines 1262-1282) | no: per-page work with no shared mutable state; thread pool |
| `DocumentProcessor.closeDocument` / `closePdfResources(PDDocument)` / `closeOnNewThread` | other | thread-local check `anotherDocumentIsCurrent`; closes the document on a new thread, joins it in a loop and restores the interrupt status (lines 126-192) | no: thread-confined apart from one `start`/`join` hand-off; needs a real veraPDF `PDDocument`; starts a thread inside the operation |
| `org.opendataloader.pdf.containers.StaticLayoutContainers` | registry | ten `ThreadLocal`s; `headings` = `Collections.synchronizedList(LinkedList)` and `embeddedImageBytes` = `ConcurrentHashMap` shared with the workers through `propagateState`; `incrementContentId` / `incrementImageIndex` read-then-write on a `ThreadLocal` | no: thread-confined, and the shared parts are JDK collections used only through `add`/`put` and read after the join. A loop-1 worker writes `setReplacementCharRatio` into its own thread's map (`ContentFilterProcessor.java:75-76`), which is lost; the only reader is `TriageProcessor.java:715`, hybrid mode only, which ignores `--threads`, so it has no effect |
| `org.opendataloader.pdf.processors.HeadingProcessor` (`setHeadings`, `detectHeadingsLevels`) | listeners | loop-3 workers `add` to the shared synchronized headings list (line 204); the calling thread reads it after the join (lines 417-444) | no: delegation to `Collections.synchronizedList`; the levels come from a `TreeMap` keyed by text style, not from the list order |
| `processors.ParagraphProcessor.PAGE_LINES`, `processors.TableBorderProcessor.currentDepth`, `json.serializers.SerializerUtil.ELEMENT_METADATA` | other | `ThreadLocal` scratch state set and cleared within one call (`ParagraphProcessor.java:56, 105-121`; `TableBorderProcessor.java:52`; `SerializerUtil.java:36-37`) | no: thread-confined |
| veraPDF `wcag-algorithms` 1.31.53: `StaticContainers` → `TableBordersCollection`, `LinesCollection` (not repository code) | cache | per-page `SortedSet`s in an `ArrayList`; `LinesCollection` lazily fills plain `HashMap`s for all pages (`LinesCollection.java:41-60`) | no: third-party; the lazy fill runs on the calling thread in `preprocessing()` (`DocumentProcessor.java:907-908`), so the workers only read it, and each touches its own page's sets |
| `org.opendataloader.pdf.hybrid.HybridClientFactory` | cache | static `ConcurrentHashMap.computeIfAbsent` keyed by backend type (line 68); `shutdown()` iterates, shuts the clients down, then `clear()`s (lines 116-123) | no: delegation to `ConcurrentHashMap`; static state; `shutdown()` "should be called when all processing is complete" (line 113), so racing it with `getOrCreate` is outside the contract; a client needs OkHttp |
| `org.opendataloader.pdf.processors.HybridDocumentProcessor` | other | five `static volatile` "last run" fields, reset per run; `lastHybridClientMs` read-add-write (line 723) | no: "Single-threaded by contract: this static is overwritten on each `processDocument` call, so concurrent invocations would race" (lines 121-124); backend chunks are converted one by one (`client.convert`, line 713; "Phase 4: Process sequentially", line 325) |
| `org.opendataloader.pdf.hybrid.DoclingFastServerClient` | future | `convertAsync` = `CompletableFuture.supplyAsync(convert)` on the common pool (line 146); OkHttp dispatcher | no: needs an HTTP server; `convertAsync` has no caller in production code; no coordination of its own |
| `org.opendataloader.pdf.hybrid.DoclingSchemaTransformer` | counter | per-instance plain `pictureIndex` | no: "This class is NOT thread-safe" (lines 68-72) |
| `org.opendataloader.pdf.processors.LevelProcessor` | other | plain `static boolean isDocTitleSet`, check-then-set (lines 39, 114, 118-120) | no: process-wide static used by one extraction on its calling thread after the page loops; nothing promises concurrent extractions on several threads (README and Javadoc are silent; the maintainers in #456: "a server can process documents sequentially without state leakage") |
| `org.opendataloader.pdf.processors.TaggedDocumentProcessor` | other | plain statics `contents`, `contentsStack`, `pagesToProcess`, `ignoreArtifacts` and static `IdentityHashMap` sets (lines 52-60) | no: the tagged (`--use-struct-tree`) path is sequential; process-wide statics as in the row above |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| — (none) | — | — | not run | not run | not run | NO-FINDING (nothing qualifies, see Scope) |

## Findings
None. No candidate.

## Tool gaps and limitations met
None met (no JVM was started). Limitation: thread-pool code (`ForkJoinPool`, parallel streams) cannot be run by
the checker; that is the reason the `--threads` page loops were not tested, together with their need for a parsed
veraPDF document.

## Notes
- First-run copies (`GUIDE-RUN2.md` §4): the repository vendors no JCTools, Agrona, Disruptor or
  ConcurrentLinkedHashMap code.
- Not examined: whether veraPDF's `PDDocument.getPage(n).getCropBox()` is safe to call from several loop-1 workers at
  once (`DocumentProcessor.getPageBoundingBox`, lines 1189-1199, reached from `ContentFilterProcessor`'s out-of-page
  and background filters). It is veraPDF parser code.
- Outside the concurrency scope, read and not tested, for the record:
  `LevelProcessor.setLevels` resets `isDocTitleSet = false` at the end of every call, including its recursive calls
  for the items of a list (lines 107-114), so a level-1 heading after a list with items is labelled `Doctitle` again
  (serialised as `"level"`, `SerializerUtil.java:136-137`); and `HybridClientFactory.getOrCreate` caches by backend
  type only, so a later call with a different `HybridConfig` (URL, timeouts) gets the first client.
- Sources: `upstream/` (sparse clone) and `upstream-dl/` (veraPDF files) were deleted after reading; the commit and
  `coordinates.txt` are enough to get them back. `upstream-files.txt` is the JVM file list of the pinned commit.
