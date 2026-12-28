# Verification — proxyee-down-org/proxyee-down @ a8f1709f1603ef0c92e4818261842cb4eb804f79

Verifier of the third run. Sources: `java-src/` (8 upstream files of `main/`), compared byte for byte with
`raw.githubusercontent.com/proxyee-down-org/proxyee-down/a8f1709…` (all identical), plus the upstream files the
tests copy or the races depend on (`PacController`, `HttpDownAppCallback`, `NativeController`, `EmbedHttpServer`,
`PDownProxyServer`, `DownApplication`, `front/src/App.vue`, `front/src/views/Extension.vue`), fetched into `upstream/`
and deleted afterwards. JDK 17. 4 `hunt-*` calls (4 × `hunt-run … classic`), no jcstress, no herd (interleaving bugs).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 — sniff patterns and PAC domains rebuilt in place by `refresh()` while the proxy and PAC endpoint read them | `REAL-BUG` (BUG-SC, high) | Source of `refresh()`/getters/`SniffIntercept` (identical to upstream); classic re-run FAIL for the sniff and the PAC scenario; classic trace walked slot by slot; threads in the app; PAC copy diffed with `PacController.build`; stub never reached; pdown-rest 1.0.1 vs 1.0.2-SNAPSHOT |
| F1, second half — download hooks iterate the list while `load()` clears and refills it | split off as **F3**, `REAL-BUG` (BUG-SC, high) | Different method (`load()`, unlocked), collection (the list) and readers (download callbacks) than F1, and a different fix: a separate finding. Classic re-run FAIL (`ConcurrentModificationException`); hook copy diffed with `HttpDownAppCallback.commonHook` |
| F2 — unlocked `load()` vs locked `refresh(path)`: extension listed twice | `REAL-BUG` (BUG-SC, high) | Source; classic re-run FAIL (`sniffer,sniffer`); classic trace checked against the `sc` execution graph (the classic trace hides the append at line 94, see Tool gaps); effects on hooks and uninstall read in the source |

## Runs made

All with `HUNT_LOG_DIR=repos/proxyee-down/out/verify-logs`, checker timeout 120 s, JDK 17; `out/classes` from the agent.

| Test | Method | Result | Log |
|---|---|---|---|
| `FindingSniffDuringRefreshTest` | classic | FAIL: `refresh(): void ‖ sniff(): passed`, post `sniff(): sniffed` | `out/verify-logs/FindingSniffDuringRefreshTest.classic.log` |
| `ExtensionContentTest` | classic | FAIL on the custom scenario: `refresh(): void ‖ pacDomains(): ""`, post `pacDomains(): *.example.com` | `out/verify-logs/ExtensionContentTest.classic.log` |
| `FindingHookDuringLoadTest` | classic | FAIL: `load(): void ‖ extensions(): ConcurrentModificationException`, post `extensions(): sniffer` | `out/verify-logs/FindingHookDuringLoadTest.classic.log` |
| `FindingLoadDuringInstallTest` | classic | FAIL: `load(): void ‖ install(): void`, post `extensions(): sniffer,sniffer` | `out/verify-logs/FindingLoadDuringInstallTest.classic.log` |

No `VerifyError` or `Failed to retransform` in any log. The `sc` and `jmm` results are the agent's
(`out/logs/*.sc.log`, `*.jmm.log`): all FAIL with outcomes of the same races.

## Checks common to all three

- **Code under test is upstream code.** `ExtensionContent`, `ExtensionConfig`, `ExtensionInfo`, `Meta`, `Setting`,
  `HookScript`, `ContentScript` and `SniffIntercept` in `java-src/` are identical to the pinned commit. The pinned
  commit is the head of `master`; `ExtensionContent.java` was last changed in 50b8e2e (2018-11-01) and is the same in
  the last release, 3.4 (2018-11-09; `compare/3.4...master` touches only `NativeController` imports and `onResolve`).
- **Stub.** `java-src/org/pdown/gui/DownApplication.java` is referenced only at `SniffIntercept.java:133`, inside
  `afterResponse`. The tests call `HttpProxyInterceptPipeline.beforeRequest` only (`ExtensionFixture.kt:77`), which
  reaches `SniffIntercept.beforeRequest` (lines 43–61) and the recording `NextIntercept`; the traces contain no
  `afterResponse` and no `DownApplication`.
- **pdown-rest 1.0.1 instead of 1.0.2-SNAPSHOT.** pdown-rest's `master` is 1.0.2-SNAPSHOT. The tested code uses
  `ContentUtil` (identical to 1.0.1 apart from line endings, `diff --strip-trailing-cr`) and `PathUtil.ROOT_PATH`
  (only the static initialiser differs; the fixture overwrites `ROOT_PATH` before `ExtensionContent` is initialised).
  Both are used only in `load()`/`refresh(path)` file reads, which the tests run as ignored sections. pdown-core
  (`HttpRequestInfo.adapter` on the "sniffed" branch, `FileUtil`) is 1.0 instead of 1.0.1-SNAPSHOT; neither touches
  the shared collections. None of this affects the races.
- **Copies of the readers, diffed line by line.**
  `ExtensionFixture.pacDomains` vs `PacController.build` (lines 35–48): same accesses — one `getProxyWildCards()`,
  `domains != null && domains.size() > 0`, a for-each over the set. Differences: no quotes around the domains, no
  `{port}` substitution (line 36, reads `DownApplication.INSTANCE.PROXY_PORT`, no shared collection), and the copy
  catches `ConcurrentModificationException` (upstream would let it reach the server's `exceptionCaught`, HTTP 500).
  `ExtensionFixture.extensions` vs `HttpDownAppCallback.commonHook` (lines 64–73): same accesses — one `get()`, a
  for-each over the list, `getMeta().isEnabled()`. Differences: the copy appends the title instead of checking
  `getHookScript()`/`hasEvent` and calling `ExtensionUtil.invoke` (Nashorn), and it catches
  `ConcurrentModificationException`, which upstream lets escape `commonHook` (the `try` starts at line 71, inside the
  loop). Neither difference changes the race.
- **Lincheck artefacts (addendum B1/B3).** All three are plain interleavings under the classic checker, with plain
  `ArrayList`/`HashMap` semantics; no relaxed-memory shape, no fences, no JDK concurrent class. The static state is
  set up before the run (B3: objects created outside the scenario; L15/L16 are fixed in this kit), and every
  invocation starts from it: both `HashMap`s read `modCount 19` and the list `modCount 7` at the start of the failing
  invocations, the values the fixture leaves (1 + 3 rounds × 6 for the sets). The file reads (`java.io.File`,
  `ContentUtil`, `parseExtensionDir`) run as ignored sections; they only build fresh `ExtensionInfo` objects from the
  unchanged files and touch no shared collection.
- **Threads in the application.** `refresh()` and `load()` run on the native API server's worker threads
  (`EmbedHttpServer.java:87`, `new NioEventLoopGroup(2)`): `getExtensions` → `load()` → `refresh()`
  (`NativeController.java:239`, `ExtensionContent.java:69`); install/update → `refresh(path)` (line 305); toggle →
  `refresh(path, local)` (line 327); uninstall → `remove` (line 288). The front end calls `getExtensions` at every
  start when the certificate is installed (`App.vue:77–79`), which is exactly when `DownApplication.initExtension`
  starts the proxy (`DownApplication.java`, `AppUtil.checkIsInstalledCert()` → `startProxyServer()`), at every
  opening of the Extensions page (`Extension.vue:480–486`), and after every install or update
  (`Extension.vue:307–322` → `getLocalExtensions`). The MITM proxy runs `SniffIntercept` on proxyee's own worker
  group (`PDownProxyServer.java:32, 44`), so the proxy reads while browser traffic flows. `PacController` is served by
  the same API server (`DownApplication.initEmbedHttpServer` adds it), on its other worker thread. The download hooks
  run in pdown-core's `HttpDownBootstrap`: `callback.onStart` from `start()` (line 215), which pdown-rest's
  `TaskController.create` calls on the REST server's request thread (`TaskController.java:80` in 1.0.1), and
  `callback.onDone` from `done()` (line 363) on the download's Netty thread. So both sides of every race run on
  different threads while downloads and proxying go on.
- **Contract.** No documentation of threading exists. The evident contract: every mutator except `load()` is
  `synchronized` (`ExtensionContent.java:76, 80, 109, 113, 136`), the class is used from API, proxy and download
  threads, and the documented feature is that installed extensions take part in downloads — README.md:19
  "Proxyee Down 是一款开源的免费 HTTP 高速下载器，底层使用`netty`开发，支持自定义 HTTP 请求下载且支持扩展功能，可以通过安装扩展实现特殊的下载需求。"
  ("…supports extensions; installing an extension implements special download needs"); field comments
  `ExtensionContent.java:24` "代理服务器域名通配符列表" (proxy domain wildcard list) and `:26` "需要嗅探下载的url正则表达式列表"
  (URL patterns to sniff for downloads). Addendum §D accepts an evident contract.
- **Upstream.** Archived (`archived: true`, last push 2024-07-16), issue tracker disabled (`has_issues: false`);
  issue search finds nothing. Commit c52bdae (2018-09-29; the agent cites it as "c547f90", which does not exist)
  says "2.修复在线更新扩展后会重复加载扩展的BUG" (fixed: an extension loaded twice after an online update); its diff of
  `ExtensionContent.java` only adds `EXT_DIR` to the path in `refresh(path, isLocal)` (line 81), so the lookup at
  lines 84–92 matched again. That is a different, sequential cause of duplicates; the unsynchronized `load()` is
  unchanged. Not known, not fixed.

## F1. A request to a URL that an enabled extension sniffs passes unsniffed, and the PAC file lists no domain, while `ExtensionContent.refresh()` rebuilds the derived sets in place

- **Source.** `refresh()` (`ExtensionContent.java:136–165`, `synchronized`) clears `PROXY_WILDCARDS` (line 140) and
  `SNIFF_REGEXS` (line 145) in place and re-adds the enabled extensions' entries (lines 147–163, adds at 153 and 159).
  `getSniffRegexs()` and `getProxyWildCards()` return the live `HashSet`s without the lock (lines 203–209).
  `SniffIntercept.beforeRequest` reads the set (line 45) and runs `stream().anyMatch` (line 49); on `false` it hands
  the original request on (line 52), on `true` an `HttpRequestInfo` copy (line 60).
- **Classic trace, re-derived** (`out/verify-logs/FindingSniffDuringRefreshTest.classic.log`, same as the agent's):
  T1 takes the lock, clears `PROXY_WILDCARDS`, starts `SNIFF_REGEXS.clear()`: `size = 0` (HashMap.java:860) and slots
  0–8 nulled; T2's spliterator reads `size 0`, `modCount 20`, the 16-slot table, and scans slots 0–8 (all `null`;
  the pattern lived in slot 4); T1 nulls slots 9–15, re-adds `*.example.com` (slot 2 of the other set) and the pattern
  into slot 4 (`Array<Node>#2[4] = Node#2`), leaves the lock (line 165); T2 scans 9–15 (`null`), `anyMatch` is `false`,
  the request is handed on: `passed`. The post `sniff()` finds `Node#2` in slot 4: `sniffed`. The agent's story had
  the reader finish while the set was empty; the log shows the reader's scan straddling the clear and the re-add. The
  explanation and story are corrected to the logged interleaving.
- **PAC.** `out/verify-logs/ExtensionContentTest.classic.log`: T1 clears `PROXY_WILDCARDS` and is iterating the list;
  T2 reads `domains.size(): 0` and returns `""`; post `*.example.com`. In `PacController.build` that is
  `var domains = [];`, so the PAC sends every host `DIRECT` until the system fetches the PAC again.
- **Evidence.** classic FAIL (re-run, both scenarios); `sc` and `jmm` FAIL with the same tables (agent's logs).
- **Severity: high.** The sniff check is the core operation of the MITM download interception and returns a wrong
  answer (no extension wants a URL that an enabled extension sniffs), so the browser downloads the file itself.
  The PAC effect alone would be medium (a query wrong for a while).

## F2. `ExtensionContent.load()` runs without the class lock: an extension whose install or update ends during a reload is listed twice

- **Source.** `load()` (`ExtensionContent.java:31`, not `synchronized`) clears the live list (line 36), lists the
  directory (line 40), parses each manifest (line 43, `parseExtensionDir`) and appends (line 45), then calls
  `refresh()` (line 69). `refresh(path, isLocal)` (lines 80–107, `synchronized`) parses the manifest (line 81), looks
  for an entry with the same path and locality (lines 84–92), replaces it (line 89) or appends (line 94).
- **Classic trace, re-derived** (`out/verify-logs/FindingLoadDuringInstallTest.classic.log`): T1 clears the list
  (`modCount 7→8`, `size 1→0`) and is switched out at the head of its directory loop; T2's `refresh("/sniffer")`
  runs to the end; T1 appends `ExtensionInfo#2`; post `extensions()` = `sniffer,sniffer`. The classic trace does not
  show T2's lines 81–104 (see Tool gaps), but T2's `refresh()` creates its iterator with `modCount 9` and `size 1`
  while T1 has not appended yet, so T2 appended at line 94; the `sc` execution graph shows T2's reads of
  `EXTENSION_INFO_LIST` at lines 82, 84 and 94 (`out/logs/FindingLoadDuringInstallTest.sc.log`, events T1:11–18).
  The `jmm` outcome (`install(): NoSuchElementException` at `ExtensionContent.java:148`) is another interleaving of
  the same race: T2's iterator is created after `clear()`'s `modCount++` and before its `size = 0`, takes the element,
  then sees `cursor 1 != size 0` and calls `next()` before `load()`'s `add` bumps `modCount`.
- **Effects (source).** The duplicate stays until the next `load()`; `commonHook` runs the hook of every enabled entry
  (`HttpDownAppCallback.java:64–73`), so twice per download event; `remove` deletes the first match only
  (`ExtensionContent.java:119`, `break` at 129) and rebuilds the sets from the list (line 132), so the second copy
  keeps its sniff patterns and PAC domains.
- **Evidence.** classic FAIL (re-run); `sc` FAIL (same table), `jmm` FAIL (other outcome, agent's logs).
- **Severity: high.** A registry entry is duplicated and the extension's hooks run twice per download event.
- Not tested: two concurrent `load()` calls (e.g. `App.vue`'s start-up `getExtensions` and the Extensions page's)
  can duplicate entries the same way (clear, clear, add, add).

## F3. A download hook skips an installed, enabled extension or throws `ConcurrentModificationException` while `ExtensionContent.load()` refills the list (split from the agent's F1)

- **Why separate.** F1 is the locked `refresh()` rebuilding the two derived sets against the unlocked proxy/PAC
  readers; F3 is the unlocked `load()` rebuilding the list against the unlocked download-hook loop. Different method,
  collection, readers, effect and fix (F1 needs new sets published at once; F3 needs `load()` to build a new list or
  the readers to iterate a snapshot — making `load()` `synchronized`, the fix of F2, does not help F3).
- **Source.** `load()` clears and refills the list without a lock (lines 36–45). `get()` returns the live list
  (lines 199–201). `HttpDownAppCallback.commonHook` (lines 59–102) iterates it (lines 64–65) for every `onStart`,
  `onResume`, `onPause`, `onError`, `onDone` (lines 30–57); the `try` covers only the hook call (line 71).
- **Classic trace, re-derived** (`out/verify-logs/FindingHookDuringLoadTest.classic.log`): T2 gets the list, creates
  `Itr` (`modCount 7`), `hasNext()` true (`size 1`); T1's whole `load()` runs (`clear`: `modCount 8`, `size 0`; `add`:
  `modCount 9`, `size 1`; `refresh()`); T2's `next()` sees `modCount 9 != 7` and throws
  `ConcurrentModificationException`; post `extensions()` = `sniffer`. `sc` reports the hook loop seeing an empty list
  (`extensions(): ""`), `jmm` `NoSuchElementException` (the interleaving described under F2).
- **Evidence.** classic FAIL (re-run); `sc`, `jmm` FAIL (agent's logs).
- **Severity: high.** The hook loop of a download event throws out of the download callback, or skips the enabled
  extension so its hook (a notification the extension relies on) does not run. In `onStart` the exception comes out
  of `HttpDownBootstrap.start()` at line 215, before the connection loop at lines 217–220 (pdown-core 1.0 source;
  not tested).

## Tool gaps

The agent reported none, and none was found. One observation for the lead, not reduced to a reproducer: the classic
trace folds `refresh(String)` → `refresh(String, boolean)` → `refresh()` (overloads, not recursion) into one
`ExtensionContent.refresh("/sniffer") … [recursive call x 3 times]` entry and drops every event of the outer frames
(lines 81–104 of `ExtensionContent.java`: the lookup and the append that cause F2), in both the short and the
detailed trace; the `sc` execution graph has them. A reader of the classic trace alone cannot see why the list holds
two entries. Not in `data/lincheck-issues.json`.

## Corrections to the agent's deliverables

- F1 split into F1 (sets, `refresh()`) and F3 (hook list, `load()`); `explanations/F3.md` and `stories/F3.json`
  written, the hook paragraph moved out of `explanations/F1.md`.
- F1 explanation and story: the step-by-step follows the logged interleaving (the reader's table scan straddles the
  clear and the re-add of slot 4) instead of a reader that runs entirely inside the empty window; added the front end's
  `getExtensions` calls (`App.vue:79`, the Extensions page).
- F2 story: entry labels follow the log (old entry, entry of `refresh`, entry of `load`) instead of invented numbers.
- Upstream: the commit about duplicated extensions is c52bdae, not c547f90, and it fixed a different cause.
