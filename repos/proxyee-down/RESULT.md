# proxyee-down-org/proxyee-down — github:proxyee-down-org/proxyee-down@a8f1709f1603ef0c92e4818261842cb4eb804f79 (main: extension registry and MITM sniffing)

Not published as a library: the upstream sources at the pinned commit, which is the head of `master` on 2026-12-12
(`git rev-parse HEAD` of the sparse clone; the repository is archived). JDK 17.
Eight upstream files of the `main` module are compiled unmodified from `java-src/` (`hunt-javac`):
`org.pdown.gui.extension.{ExtensionContent, ExtensionConfig, ExtensionInfo, Meta, Setting, HookScript, ContentScript}`
and `org.pdown.gui.extension.mitm.intercept.SniffIntercept`.
They run against the dependencies of `main/pom.xml`: proxyee 1.0.4, Netty 4.1.25.Final (proxyee's and pdown-core's
`netty.version`), Jackson 2.9.5 (Spring Boot 2.0.2, the parent of pdown-rest), slf4j-api 1.7.25, pdown-core 1.0 and
pdown-rest **1.0.1** — `main/pom.xml` asks for pdown-rest 1.0.2-SNAPSHOT, which was only in the Sonatype snapshot
repository (gone: HTTP 404). The tested code uses three classes from pdown-rest/pdown-core: `PathUtil.ROOT_PATH`
(the tests set it), `ContentUtil.get/save` and `FileUtil` (file reads in `load()` and `refresh(path)`, outside the
tested races); `PathUtil` differs from pdown-rest's `master` only in how its static initialiser computes `ROOT_PATH`.
One stub, listed in Notes: `org.pdown.gui.DownApplication`.
`coordinates.txt`, `fetch-commands.txt`; the list of the repository's 42 JVM source files is in `upstream-files.txt`.

Budget: 11 `hunt-*` calls of 18: 2 fetches (the second for slf4j-api, which `SniffIntercept` imports), 2 `hunt-javac`
(the first failed on that import), 2 compiles, 4 `hunt-run-class`, 1 `hunt-run`. No jcstress and no herd: every
failure is an interleaving that the classic checker reproduces.

## Scope
Proxyee Down is a desktop HTTP download manager (README.md line 19: "开源的免费 HTTP 高速下载器，底层使用`netty`开发，
支持自定义 HTTP 请求下载且支持扩展功能，可以通过安装扩展实现特殊的下载需求" — an HTTP downloader built on Netty that
"supports extensions; installing an extension implements special download needs"). The repository holds a Vue front
end (`front/`, JavaScript, out of scope), a launcher (`runner/`, one class that forks the main jar) and the JavaFX
application `main/` (41 Java files, 4,576 lines): the window and tray, an embedded Netty HTTP server for the "native"
API of the front end, a MITM proxy (proxyee) with four interceptors, and the extension system (extension list, PAC
file, sniffing, JavaScript hooks run with Nashorn).

**The download engine is not in this repository.** The multi-connection chunked download, its connection counters,
progress and task states (the brief's starting points) live in `org.pdown:core` (proxyee-down-org/pdown-core) and the
task REST layer in `org.pdown:rest` (proxyee-down-org/pdown-rest), separate repositories that `main` uses as
dependencies; they are out of scope under `GUIDE-RUN3.md` §2 (the repository's own production code).

Survey (`GUIDE-RUN3.md` §2 grep over `main/` and `runner/`): six files match — `ExtensionContent` (5 hits:
`synchronized`), `DownApplication` (3: `CountDownLatch`), `ExtensionUtil` (2: `CountDownLatch`), `PDownProxyServer`
(2: `volatile`), `Window` (2: `AtomicLong`), `NativeController` (1: `volatile`). A second pass over all 41 files for
non-final static fields, `new Thread`, and plain fields shared between request threads added `ConfigUtil`/`I18nUtil`
(static maps), `NativeController.checkFlag`, the interceptors' per-connection flags and the readers of
`ExtensionContent`. Everything was read; the inventory lists what touches state shared between threads.

One structure has its own coordination and can be built at the class level: **`ExtensionContent`**, the static
registry of installed extensions. It keeps a list (`EXTENSION_INFO_LIST`) and two sets derived from it
(`PROXY_WILDCARDS`, the PAC domains; `SNIFF_REGEXS`, the URL patterns the proxy sniffs). Its mutators are
`synchronized static` (ExtensionContent.java:76, 80, 109, 113, 136) — except `load()` (line 31) — and its getters
(lines 199–209) return the live collections to the readers, which take no lock. The threads involved by design:
the native API server's two worker threads (`EmbedHttpServer.java:87`, `new NioEventLoopGroup(2)`) call
`load()`, `refresh(path)`, `remove()`; the MITM proxy's worker thread (`PDownProxyServer.java:32, 44`) runs
`SniffIntercept`, which reads `getSniffRegexs()` (SniffIntercept.java:45–49); the PAC endpoint reads
`getProxyWildCards()` (PacController.java:35–44); the download callbacks iterate `get()`
(HttpDownAppCallback.java:64–66). Categories (b) and (c) of `GUIDE-RUN3.md` §2.3: own lock-based coordination and
check-then-act/rebuild-in-place on shared state.

Tested at the class level (`GUIDE-RUN3.md` §2.4), without the JavaFX application: `tests/ExtensionFixture.kt` points
`PathUtil.ROOT_PATH` at a temporary directory with one extension (`extensions/sniffer/manifest.json`: one proxy
wildcard, one sniff pattern) and calls `ExtensionContent.load()` once, on the JUnit thread, before any Lincheck run, as
`DownApplication.initExtension` does at start-up (DownApplication.java:158). Operations:

- `refresh()` — `ExtensionContent.refresh()`, the rebuild every extension request ends with (lines 69, 104, 132);
- `sniff()` — one request for `http://dl.example.com/file.zip` through the **real** `SniffIntercept.beforeRequest`, in
  a proxyee `HttpProxyInterceptPipeline` whose next interceptor records what it receives: "sniffed" when
  `SniffIntercept` hands an `HttpRequestInfo` copy on (line 60), "passed" when it hands the request on unchanged (line 52);
- `pacDomains()` — a copy of `PacController.build`'s loop over `getProxyWildCards()` (PacController.java:35–44;
  the class needs `DownApplication` for the proxy port);
- `extensions()` — a copy of the loop of `HttpDownAppCallback.commonHook` over `get()` (lines 64–66; the class needs
  pdown-rest's task store and the Nashorn engine);
- `load()` and `install()` = `ExtensionContent.refresh("/sniffer")` (what `installExtension`/`updateExtension` end
  with, NativeController.java:305). Both read files; the tests run `java.io.File`, `ContentUtil` and
  `ExtensionContent.parseExtensionDir` as ignored sections (deterministic reads; no file is written: the extension is
  not local, so neither method saves the config). The list accesses stay instrumented.

The sequential specification is explicit (`ExtensionContentSpec`): with one installed, enabled extension every
operation leaves the same list and sets, so `sniff()` = "sniffed", `pacDomains()` = "*.example.com",
`extensions()` = "sniffer". The default specification would share ExtensionContent's static state with the executions
under test; `ExtensionFixture.install()` checks this sequential behaviour (three rounds of
`sniff`/`pacDomains`/`extensions`/`refresh`/`refresh(path)`/`load`) before every run.

Contract: none is written. `ExtensionContent` has no Javadoc; the project has no documentation of its threading. The
evident contract: the class makes all its mutators `synchronized` — the author meant the registry to be used from
several threads — and the application uses it from the API, proxy and download threads. The documented feature is
that an installed extension sniffs its URLs and gets its domains proxied (README.md line 19; the field comments
"代理服务器域名通配符列表" — proxy domain wildcard list — and "需要嗅探下载的url正则表达式列表" — URL patterns to sniff for
downloads — at ExtensionContent.java:24 and 26). Both findings are therefore classified on the evident contract.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.pdown.gui.extension.ExtensionContent` | registry | static `ArrayList` + two `HashSet`s rebuilt in place (`clear()` then `add`); `synchronized static` mutators except `load()`; getters return the live collections without a lock | `tests/FindingSniffDuringRefreshTest.kt`, `tests/ExtensionContentTest.kt`, `tests/FindingHookDuringLoadTest.kt`, `tests/FindingLoadDuringInstallTest.kt`, `tests/ExtensionLoadTest.kt` |
| `org.pdown.gui.extension.mitm.intercept.SniffIntercept` | other (proxy interceptor) | reads `ExtensionContent.getSniffRegexs()` without a lock on the proxy worker thread (lines 45–49); plain per-connection fields `matchFlag`, `content`, `downFlag` (one instance per connection pipeline) | yes, as the reader in `tests/FindingSniffDuringRefreshTest.kt`, `tests/ExtensionContentTest.kt` |
| `org.pdown.gui.http.controller.PacController` | other (endpoint) | iterates `ExtensionContent.getProxyWildCards()` without a lock (lines 35–44) | a copy of the loop in `tests/ExtensionContentTest.kt` (`pacDomains`); the class itself needs the JavaFX `DownApplication` (proxy port) |
| `org.pdown.gui.rest.HttpDownAppCallback` | listeners | download callbacks iterate `ExtensionContent.get()` without a lock (lines 64–66), CME outside the `try` (line 71) | a copy of the loop in `tests/FindingHookDuringLoadTest.kt` (`extensions`); the class needs pdown-rest's `HttpDownContent` and the Nashorn engine (`ExtensionUtil.invoke`) |
| `org.pdown.gui.extension.mitm.intercept.ScriptIntercept` | other (proxy interceptor) | iterates `ExtensionContent.get()` without a lock per HTML response (lines 41–45) | no: reads script files per response (file I/O); same reader pattern as `HttpDownAppCallback` |
| `org.pdown.gui.http.controller.NativeController` | other (API controller) | plain instance field `checkFlag`, check-then-act in `getInitConfig` (lines 104–112) on the two API worker threads; static `volatile updateBootstrap` (line 179) | no: imports JavaFX (`Platform`) and Nashorn (`jdk.nashorn.internal.runtime.Undefined`), not loadable on JDK 17; `getInitConfig` needs the file-backed `PDownConfigContent` and the class-path YAML of `ConfigUtil`. Untested observation in Notes |
| `org.pdown.gui.extension.mitm.server.PDownProxyServer` | other (server lifecycle) | static `volatile` `httpProxyServer` and `isStart`; `start`/`close` without a lock, called from new threads in `NativeController.setConfig` (lines 144–148) and `installCert` (lines 389–396) after a check of `isStart` | no: starts a real Netty proxy server on a socket. Untested observation in Notes |
| `org.pdown.gui.DownApplication` | other (start-up latch) | `CountDownLatch` released by the embedded server's bind listener (lines 207–213), awaited before the browser loads (line 271); `INSTANCE` and port fields written once at start-up | no: the JavaFX `Application` itself (needs a display and the JavaFX runtime) |
| `org.pdown.gui.extension.util.ExtensionUtil` (`invoke`) | future | `CountDownLatch` released by a JavaScript Promise's `then`/`catch` (lines 193–216) | no: Nashorn script engine (removed from the JDK in 15) |
| `org.pdown.gui.extension.jsruntime.polyfill.Window` | scheduler | static `AtomicLong` ids, one new `Thread` per `setTimeout`/`setInterval`, cancel by `interrupt` (lines 14–64) | no: Nashorn polyfill that starts real threads; the id counter is a plain `AtomicLong.addAndGet` |
| `org.pdown.gui.content.PDownConfigContent` | other (config singleton) | static final instance of pdown-rest's `PersistenceContent`; `setConfig` copies the new settings into the live `PDownConfigInfo` bean (`BeanUtils.copyProperties`, NativeController.java:138) while other threads read its plain fields | no: the persistence logic is pdown-rest's (another repository); a plain settings bean without coordination of its own |
| `org.pdown.gui.util.ConfigUtil`, `org.pdown.gui.util.I18nUtil` | other (static maps) | `HashMap`s filled in static initialisers, read-only afterwards | no: published by class initialisation |
| `org.pdown.gui.extension.mitm.intercept.AjaxIntercept`, `CookieIntercept` | other (proxy interceptor) | plain per-connection flag (`proxyFlag`) | no: one instance per connection pipeline |
| `org.pdown.gui.com.CheckboxMenuItemGroup` | listeners | `HashSet` of AWT menu items | no: AWT event-dispatch thread only |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails; `ExtensionLoadTest` ran
`classic` alone (`hunt-run`). Checker timeout 120 s. JDK 17.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingSniffDuringRefreshTest` | `org.pdown.gui.extension.ExtensionContent` read by `org.pdown.gui.extension.mitm.intercept.SniffIntercept` | `refresh()` ‖ `sniff()`; post `sniff()` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| `ExtensionContentTest` | `ExtensionContent` (+ `SniffIntercept`, `PacController` loop copy) | custom: `refresh()` ‖ `pacDomains()`, post `pacDomains()`; then 4 random scenarios × 500 invocations over `refresh`/`sniff`/`pacDomains`, 2 threads × 2, 1 before, 1 after | FAIL | FAIL | FAIL | BUG-SC (F1); failed on the custom scenario (1 of 5), the random ones did not run |
| `FindingHookDuringLoadTest` | `ExtensionContent.load()` read by the download-hook loop (`HttpDownAppCallback` copy) | `load()` ‖ `extensions()`; post `extensions()` | FAIL (`ConcurrentModificationException`) | FAIL (empty list) | FAIL (`NoSuchElementException`) | BUG-SC (F1) |
| `FindingLoadDuringInstallTest` | `ExtensionContent.load()` vs `ExtensionContent.refresh(String)` | `load()` ‖ `install()`; post `extensions()` | FAIL | FAIL | FAIL (`NoSuchElementException` in `refresh()`) | BUG-SC (F2) |
| `ExtensionLoadTest` | same | custom: `load()` ‖ `install()`, post `extensions()`; `load()` ‖ `extensions()`, post `extensions()` | FAIL (first scenario) | not run | not run | BUG-SC (F2) |

## Findings
### F1. A request to a URL that an enabled extension sniffs passes unsniffed while the extension list is rebuilt — BUG-SC
- Test: `tests/FindingSniffDuringRefreshTest.kt`; logs: `out/logs/FindingSniffDuringRefreshTest.{classic,sc,jmm}.log`.
  Same race on the other readers: `tests/ExtensionContentTest.kt` (PAC domains), `tests/FindingHookDuringLoadTest.kt`
  (download hooks), logs `out/logs/ExtensionContentTest.*.log`, `out/logs/FindingHookDuringLoadTest.*.log`.
- Scenario and results (classic; `sc` and `jmm` report the same table):
  ```
  | refresh(): void  | sniff(): passed |
  | sniff(): sniffed |                 |
  ```
  The extension is installed and enabled before and after `refresh()`; sequentially every `sniff()` is "sniffed".
  `ExtensionContentTest`: `refresh(): void ‖ pacDomains(): ""`, post `pacDomains(): *.example.com` (all three).
  `FindingHookDuringLoadTest`: `load(): void ‖ extensions(): ConcurrentModificationException` (classic),
  `extensions(): ""` (sc), `extensions(): NoSuchElementException` (jmm), post `extensions(): sniffer`.
- Explanation. `refresh()` holds the class lock and rebuilds both sets in place: `PROXY_WILDCARDS.clear()`
  (ExtensionContent.java:140), `SNIFF_REGEXS.clear()` (line 145), then the loop over the enabled extensions adds their
  wildcards (line 153) and patterns (line 159). `getSniffRegexs()` returns the live `HashSet` (line 208) and
  `SniffIntercept.beforeRequest` reads it without the lock on the proxy thread (SniffIntercept.java:45) and streams over
  it (line 49). The classic trace: the API thread is inside `HashMap.clear` of `SNIFF_REGEXS` (size already 0, slots
  being nulled); the proxy thread's spliterator reads `size` 0 and only `null` slots, `anyMatch` returns `false`,
  `matchFlag` is `false`, and `SniffIntercept` hands the original request on (line 52); then `refresh()` adds the
  pattern back. The same window empties the PAC domains (`PacController.java:35–44`). `load()` clears and refills the
  list (lines 36–45) without any lock while the download hooks iterate it (HttpDownAppCallback.java:64–66): the hook
  loop sees no extension, or its `ArrayList` iterator throws `ConcurrentModificationException`, which is outside the
  `try` of `commonHook` (line 71) and leaves the download callback. Plain interleavings over `HashSet`/`ArrayList`;
  no relaxed memory needed. The lock does not help because the readers never take it.
- Effect in the application: while the user opens the Extensions page (`getExtensions` → `load()` → `refresh()`) or
  installs, updates or uninstalls any extension, a download in the browser that an enabled extension should catch goes
  through as a normal browser download, a PAC request returns a file without the extension's domains (the system proxy
  then sends those domains direct until the next PAC refresh), and a download event can skip the extension's hook or
  end its callback with an exception.
- Contract: no written contract (see Scope). Evident: `synchronized` on every mutator (ExtensionContent.java:76, 80,
  109, 113, 136) and the use from the API, proxy and download threads; the documented feature that installed
  extensions sniff and proxy their URLs (README.md:19; ExtensionContent.java:24, 26).
- Hardware: not needed — an interleaving bug reproduced by the classic checker.
- Upstream: the repository is archived and its issue tracker is disabled (`has_issues: false`); no known report.
  The pinned commit is the head of `master`.
- Confidence: high that the race happens (classic, sc and jmm, real `SniffIntercept` code); medium as a bug, because
  the contract is only evident and the effect is transient (one missed sniff or PAC response per rebuild). Rebuilding
  into new sets and publishing them through `volatile` fields would remove it.

### F2. `ExtensionContent.load()` runs without the class lock: an extension whose install or update ends during a reload is listed twice — BUG-SC
- Test: `tests/FindingLoadDuringInstallTest.kt`; logs: `out/logs/FindingLoadDuringInstallTest.{classic,sc,jmm}.log`;
  also `out/logs/ExtensionLoadTest.classic.log`.
- Scenario and results (classic and sc):
  ```
  | load(): void                  | install(): void |
  | extensions(): sniffer,sniffer |                 |
  ```
  Sequentially the list holds "sniffer" once: `refresh("/sniffer")` replaces the entry that `load()` built, or `load()`
  rebuilds the list from the one directory on disk. `jmm` reports `install(): NoSuchElementException`, post
  `extensions(): sniffer` — another outcome of the same race (Notes).
- Explanation. `load()` is the only mutator that is not `synchronized` (ExtensionContent.java:31). It clears the live
  list (line 36), lists the extension directory (line 40), parses each manifest (line 43) and appends it (line 45).
  `refresh(path, isLocal)` holds the lock, parses the manifest (line 81), looks for an entry with the same path
  (lines 84–92), replaces it (line 89) or, when there is none, appends the new one (line 94). The classic trace: worker 1
  clears the list and is suspended in its directory loop; worker 2's `refresh("/sniffer")` finds the list empty and
  appends its entry, rebuilds the sets and leaves the lock; worker 1 appends its own entry: the list holds the
  extension twice. `getExtensions` calls `load()` (NativeController.java:239); `installExtension` and
  `updateExtension` end with `refresh(path)` (line 305); the native API server has two worker threads
  (EmbedHttpServer.java:87), so two requests of the front end can overlap.
- Effect: the Extensions page shows the extension twice until the next `getExtensions`; every download event runs its
  hook twice (`commonHook` runs the hook of each enabled entry, HttpDownAppCallback.java:64–73); an uninstall removes only
  the first entry (ExtensionContent.java:119, 129), so the second copy keeps sniffing until the list is reloaded. For a
  *local* extension `refresh(path, true)` also records the path in `CONFIG.localExtensions` and saves it (lines 95–101),
  and `load()` replaces `CONFIG` concurrently (lines 52–56) — not tested (the tests avoid file writes).
- Contract: as F1 — no written contract; the other mutators are `synchronized`, `load()` is not, and the list is shared
  by the API's two worker threads.
- Hardware: not needed — an interleaving bug reproduced by the classic checker.
- Upstream: archived, issues disabled. The commit list of `ExtensionContent.java` contains c547f90 (2018-09-29,
  "修复在线更新扩展后会重复加载扩展的BUG", "fixed: an extension is loaded twice after an online update"); GitHub returns
  "No commit found" for that SHA, so its diff could not be read. The pinned head still has the unsynchronized `load()`.
- Confidence: high that the race happens (classic, sc, jmm); medium as a bug (evident contract; needs two overlapping
  front-end requests). Making `load()` `synchronized` removes this one.

## Tool gaps and limitations met
- No tool gap. Every run produced a report from which the outcome can be explained from the library's lines.
- File operations are not supported inside a Lincheck execution: `load()` and `refresh(path)` read files. Running
  `java.io.File`, `ContentUtil` and the method `ExtensionContent.parseExtensionDir` as ignored sections
  (`forClasses("java.io.File", "org.pdown.rest.util.ContentUtil").allMethods().ignore()`,
  `forClasses("org.pdown.gui.extension.ExtensionContent").methods("parseExtensionDir").ignore()`) made them usable
  under **all three** checkers: no "File operations are not supported" error (also not for the `new File(...)` calls in
  the instrumented `load()` and `refresh(path)`), and `sc`/`jmm` reached outcomes of the same race as `classic`. (vhr's RESULT.md reports ignored sections
  that did not take effect under `sc`/`jmm`; here they did.)
- The classic checker forced thread switches inside `HashMap.clear` and Netty's header validation loops
  ("switch (reason: active lock detected)"); harmless here.

## Notes
- **Stub**: `java-src/org/pdown/gui/DownApplication.java` replaces the JavaFX application class with `INSTANCE` and
  `loadUri(String, boolean)` (which throws). `SniffIntercept` refers to it only on its download branch
  (`afterResponse`, SniffIntercept.java:133), which the tests never reach.
- Copies, not upstream code: the loops of `PacController.build` (`ExtensionFixture.pacDomains`) and
  `HttpDownAppCallback.commonHook` (`ExtensionFixture.extensions`). The race itself is in `ExtensionContent`, which is
  upstream code; `sniff()` uses the upstream `SniffIntercept`.
- The `jmm` outcomes `NoSuchElementException` (FindingLoadDuringInstallTest: from `refresh()`'s loop,
  ExtensionContent.java:148; FindingHookDuringLoadTest: from the hook loop) are not relaxed-memory candidates: the same
  exception is reachable by an interleaving — the reader's `Itr` is created after `load()`'s `clear()` has incremented
  `modCount` and before it writes `size = 0`, reads one element, then sees `size == 0` in `hasNext()` and calls `next()`
  before `load()`'s `add` increments `modCount` again, so `next()` passes its `modCount` check and throws on `size`.
  `classic` and `sc` reported other outcomes of the same race first. Not run as a separate scenario.
- Static state: `ExtensionContent` is static. The tests load it once per JVM before the run; every operation leaves the
  same list and sets, and the explicit specification does not touch it.
- Untested observations (reasoned from the code, not run):
  - At start-up `DownApplication.initExtension` starts the thread that starts the proxy server (lines 146–155) before
    `ExtensionContent.load()` (line 158), and the first `refresh()` publishes new `HashSet`s through plain static fields
    (lines 137–145) that the proxy thread reads without synchronization; `HashSet.map` is not final. A JMM-level
    window at start-up only; testing it would need fresh static state per execution.
  - `NativeController.getInitConfig` checks and clears the plain `checkFlag` (lines 104–112) on two API threads: two
    concurrent calls can both answer `needCheckUpdate: true` (a second update check).
  - `PDownProxyServer`: `installCert` starts the proxy server in a new thread when `!isStart` (NativeController.java:
    389–396), and `setConfig` restarts it in another new thread (lines 144–148); `start` and `close` take no lock, so
    two such requests can start two servers or close the new one.
- `upstream/` was deleted after the sources were copied; the commit in `coordinates.txt` restores it.
