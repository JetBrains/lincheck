# Brief: verifier of the third run

You are the verifier of one repository of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular
JVM repositories on GitHub with Lincheck.
A testing agent has scouted the repository and reported candidates; your job is to decide, independently, which of
them are real bugs of the library and which are false reports (caused by Lincheck, by a wrong test, or allowed by
the documentation). **A false "bug" is worse than a missed one.** Do not trust the testing agent's conclusions:
re-derive them.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` (above all §B and §D), `./GUIDE-RUN2.md` and `./GUIDE-RUN3.md` (it wins where they differ).
2. Read the testing agent's `RESULT.md`, `findings.json`, `tests/`, `out/logs/`, `herd/`, `jcstress/`,
   `explanations/` and `stories/` in your repository directory. The library's sources are in `sources/` (Maven sources jars) or `java-src/`, `kotlin-src/`, `scala-src/` (upstream files at the commit in `coordinates.txt`; re-clone into `upstream/` as in `GUIDE-RUN3.md` §3 if you need more context, and delete it when done).
3. For **every** candidate of class `BUG-*` (and every `BY-DESIGN` or `TOOL-GAP` entry you suspect is a real bug):
   - **Source.** Read the racing code in `sources/` yourself and confirm or correct the explanation: lines, access
     modes, the order of the steps. An explanation you cannot reproduce from the source kills the candidate.
   - **Contract.** Find and quote the documentation that the outcome violates (Javadoc, README, docs site; file:line
     or URL). No quote, or a quote that allows the outcome (approximate, weakly consistent, best effort,
     single-threaded use only, a usage protocol the test breaks) → `BY-DESIGN` or `WRONG-TEST`.
   - **Checker artefacts.** Look for the shapes of addendum §B1 (relayed visibility through a third thread, plain
     read-back incoherence, plain accesses around a CAS of the same thread, failing reads inside JDK classes,
     unmodelled fences, `StampedLock` optimistic reads) and §B3 (objects created outside the scenario, static state,
     records, clones, reflection, `MethodHandle`s, JDK 21 lambdas). Any of them → `LINCHECK-FALSE-POSITIVE`
     (kind *model* or *tool*).
   - **Evidence that does not depend on Lincheck's memory model**, by class:
     `BUG-SC` — the minimized test must fail under `classic` (or with real threads); re-run it.
     `BUG-SINGLE-THREAD` — fails without concurrency; re-run it.
     Every class, `BUG-JMM-*` included: run the `classic` method too and record its result in `checkers.classic`
     (an interleaving or single-thread bug must fail under it, a relaxed-memory one must pass; a `BUG-JMM-*`
     candidate that fails under `classic` is an interleaving bug, re-classify it).
     `BUG-JMM-SB` — `sc` passes, `jmm` fails, and jcstress on x86 shows the outcome (run it if the agent did not and
     the jcstress test exists; at most one run).
     `BUG-JMM-WEAK` — `sc` passes, `jmm` fails, and herd7 allows the outcome under JAM21 **and** under the Arm model
     for HotSpot's instructions (check the AArch64 litmus file against `herd/README.md` and addendum §B1: the
     allocation barrier `dmb ishst` after every `new` of an escaping object, the barriers of volatile and release
     accesses; fix the file if it is wrong and re-run `bin/hunt-herd`). JAM21 allows, Arm forbids → `SPEC-ONLY`.
   - **Re-run** the demonstrating test methods yourself, with `HUNT_LOG_DIR=repos/<slug>/out/verify-logs` so that the
     agent's logs are kept: `HUNT_LOG_DIR=repos/<slug>/out/verify-logs bin/hunt-run repos/<slug> <Class> <method> 120`.
     Compile first if `out/classes` is missing (`bin/hunt-compile repos/<slug>`). Budget: at most 10 `hunt-*` calls
     and one `hunt-jcstress` run. Same rules as the testing agents: no background jobs, no `kill`, no JVMs outside
     the scripts, tool timeout 600000 ms for every script call.
   - **Upstream.** Check (GET only) whether it is known or fixed: issue tracker, newer releases, the default branch.
   - **Severity** (for real bugs): critical — data lost, duplicated or corrupted, mutual exclusion broken, or a
     permanent hang; high — a core operation returns a wrong result or throws, an update or notification is lost,
     resources leak; medium — a query or status method is wrong for a while, statistics are off, an auxiliary
     operation throws; low — diagnostics only. Judge the effect the reproducer shows, not the likelihood.
4. For every candidate you confirm, **review and correct** `explanations/<key>.md` and `stories/<key>.json` in place:
   every line number must be one you read in `sources/`, every value one the log shows; the text must be plain and
   short (the shape of `./site/content/explanations/F01.md`). Check the story with
   `cd . && python3 publish/build_findings_report.py --check-story repos/<slug>/stories/<key>.json`.
   If the agent wrote none, write them.
4a. **Tool gaps.** Re-check every entry of `tool_gaps` that the testing agent presents as a Lincheck defect not in
   `data/lincheck-issues.json` (or as a regression of a defect that `GUIDE-RUN3.md` §1 lists as fixed): reduce it to
   the smallest reproducer (`tests/ToolGap<Name>Test.kt`), run it, and say in `VERIFY.md` whether it is a genuine
   Lincheck defect, which catalogued defect it matches if any, and what Lincheck does wrong. Add to `verdicts.json`
   a top-level list `"tool_gaps": [{"title", "defect": "L<nn>|new", "genuine": true|false, "test", "log", "notes"}]`.
5. Write, in your repository directory:
   - `VERIFY.md`: a table *Agent candidate | Verdict | What was re-checked*, then one `## <key>. <title>` section per
     candidate with the reasoning (source lines, contract quote, evidence, upstream), and the runs you made.
   - `verdicts.json`:
     ```json
     {"verdicts": [{"key": "F1", "verdict": "REAL-BUG|LINCHECK-FALSE-POSITIVE|SPEC-ONLY|BY-DESIGN|WRONG-TEST|UNVERIFIED",
       "class": "BUG-SC|BUG-JMM-SB|BUG-JMM-WEAK|BUG-SINGLE-THREAD|null", "fp_kind": "model|tool|null",
       "severity": "critical|high|medium|low|null", "severity_reason": "one line",
       "title": "the finding's title, plain (corrected if needed)", "structure": "pkg.Class",
       "summary": "2-3 sentences: what goes wrong and why",
       "evidence": "what shows it without relying on Lincheck's memory model (classic trace / jcstress counts / herd results)",
       "contract": "the quoted sentence with its location", "upstream": "known (#123) | fixed in ... | not found",
       "repro": [{"class": "FindingXTest", "method": "classic|sc|jmm", "expect": "FAIL"}],
       "tests": ["FindingXTest.kt"], "logs": ["FindingXTest.classic.log"], "litmus": [], "jcstress": [],
       "jdk": 17, "jvm_args": null, "lincheck_issues": [], "notes": "anything the lead must know"}]}
     ```
     `logs` name files of `out/logs/` (or `out/verify-logs/` prefixed with `verify-logs/`) that show the failure.

Final message: one line per candidate, `<key>: <verdict> (<class>, <severity>) — <one-line reason>`.
