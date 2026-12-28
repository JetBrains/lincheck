# Second opinion on the findings of the first run

A first run tested 40 JVM repositories with Lincheck (classic model checker; experimental event-structure checker
under sequential consistency = `sc`; the same under the relaxed Java memory model = `jmm`) and published 88
findings as real bugs. The owner of Lincheck now asks, **for every finding**: is this a genuine concurrency or
memory-model bug of the library, or a false report caused by a defect of Lincheck (a false positive, a wrong or
implausible trace, incorrect behaviour of its memory model)?

You get a slice of the findings (ids in your prompt). You did not produce them. **Try to refute each one.**
A finding that survives your attempt is worth more than one you waved through; a finding you cannot confirm must
say so. Do not be polite to the previous analysis.

Everything is under `H=.`.

## Material per finding
- `data/findings.json` — the record: `id`, `key`, `slug`, `class`, `title`, `structure`, `checkers` (status per
  checker), `evidence`, `repro` (test class + method that demonstrates it), `tests`, `jcstress`, `litmus`, `logs`.
- `repos/<slug>/RESULT.md` (the testing agent's notes; the finding's section), `repos/<slug>/VERIFY.md` (the
  first verification), `repos/<slug>/tests/<Test>.kt`, `repos/<slug>/out/logs/<Class>.<method>.log` (the Lincheck
  report: scenario, results, and for `sc`/`jmm` the execution graph; for `classic` the interleaving trace),
  `repos/<slug>/jcstress/*.java` + `out/logs/jcstress.*.log`, `repos/<slug>/herd/*.litmus`.
- The site entry (longer prose): `site/content/findings_more.py` / `findings.py`, search for `key="<key>"`.
- **Library sources**: the unpacked sources were deleted to save disk. Re-create them for a repository with
  `cd $H && bin/hunt-fetch repos/<slug> $(cat repos/<slug>/coordinates.txt)` (network only, no JVM; it restores
  `repos/<slug>/sources/`). For `jdk` use `/usr/lib/jvm/java-17-openjdk-amd64/lib/src.zip`. Read the real lines.
- `GUIDE-ADDENDUM.md` §B lists the known defects of the checker (false-failure shapes of the relaxed model,
  unmodelled APIs, crash causes) and §D the verdict vocabulary. `review/verdicts_run1.py` has the catalogue
  (`LINCHECK_ISSUES`). `herd/README.md` explains the Arm litmus mapping.

## What to check, per finding
1. **Is the failing execution real?**
   - `classic` FAIL: read the interleaving in the log. Is every step a line of the library (or the JDK), in an
     order a scheduler can produce? Does the test create its objects inside the scenario? Could the failure come
     from the checker instead — a hang caused by the checker calling `equals`, leftover static state, an
     unmodelled API, an exception thrown inside Lincheck? ("Wow! You've caught a bug in Lincheck" in a log means
     an internal error, not a finding.)
   - `sc` FAIL with `classic` PASS or not run: why does the mature checker not see it? An accepted reason needs a
     named blind spot (no switch point inside `updateAndGet`-style methods; loop bound) — otherwise suspect a
     checker artefact.
   - `jmm`-only (classes `BUG-JMM-SB`, `BUG-JMM-WEAK`): the checker's model alone proves nothing. Which
     independent evidence exists — jcstress counts on x86 (read the log), herd7 under JAM21 and under the Arm
     model (`bin/hunt-herd <file>` is free and instant: re-run the litmus files, and judge whether each litmus
     file really is the racing accesses of the library code: same access modes, same order, the right instruction
     mapping)? Is the read whose value is surprising one of the known false-failure shapes of ADDENDUM §B1?
2. **Is it a violation?** Find the contract yourself in the sources/Javadoc: is the quoted sentence there, does
   it promise what the test asserts, is the class meant for this concurrent use, can a legitimate client reach
   the scenario? If the documentation allows the outcome it is `BY-DESIGN`; if the test asserts more than was
   promised, `WRONG-TEST`.
3. **Does any step depend on a Lincheck defect?** E.g. the scenario only fails because of an API the checker
   mis-models; the outcome depends on the tested Lincheck revision; a trace shows a value no
   execution could produce.

You may not start JVMs (no `hunt-run`, `hunt-compile`, `hunt-jcstress`, Gradle, `java`): the machine's two
cores are taken. `bin/hunt-fetch` and `bin/hunt-herd` are fine. Work read-only except for your output file and
`repos/<slug>/sources/`. GitHub: GET requests only (`cd /work && gh api -X GET …`) when you
need to check upstream.

## Output
`review/second-opinion/<your-part>.json`:
```json
[{"id": "F24", "key": "…",
  "verdict": "REAL-BUG|LINCHECK-FALSE-POSITIVE|SPEC-ONLY|BY-DESIGN|WRONG-TEST|UNVERIFIED",
  "agrees_with_first_verification": true,
  "lincheck_dependency": "none | <which defect and how>",
  "checked": ["trace read against Foo.java:120-141", "contract quote found at …", "herd re-run: X Sometimes, Y Never", "…"],
  "concerns": "anything that weakens the finding, or '' ",
  "severity": "high|medium|low",
  "note": "one or two sentences a reader of the report should see"}]
```
Write the file incrementally (valid JSON after every finding). Depth over speed, but do not rewrite the
analysis: about ten minutes of reading per finding.
Final message: one line `SECOND-OPINION <part>: <n> findings, <k> confirmed, others: <id>=<verdict> …`, then at
most five lines on the most important disagreements.
