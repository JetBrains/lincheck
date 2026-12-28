# JMM bug hunt — instructions for the second run (50 more repositories)

Read `GUIDE.md` and then `GUIDE-ADDENDUM.md` completely: they define the method, the tools, the triage rules and
the lessons of the first run. This file adapts them to the machine of the second run and adds two deliverables.
**Where the three differ, this file wins, then the addendum, then the guide.**

## 1. The machine and the budget

- The kit lives at `.` (`$H`; a link to the branch checkout). Run every script from `$H`.
- 8 CPUs and 31 GB RAM, shared by up to ten agents. The `hunt-*` scripts queue on **six** slots
  (`HUNT_SLOTS`, set automatically). The rules of `GUIDE.md` §1 stay: no Gradle/Maven/`java`/`kotlinc` outside the
  scripts, nothing in the background (no `run_in_background`, no `&`, no `nohup`), no `sleep` loops, no `kill`.
  Give every shell call that runs a script a tool timeout of 600000 ms; a checker timeout of 120 s keeps a
  `hunt-run-class` call (up to three checkers) within that.
- **Budget: at most 18 `hunt-*` calls** for the repository (fetch and compile included; `hunt-herd` is free), at most
  **4 structures**, and at most **one `hunt-jcstress` run** (it takes four slots for about three minutes: only for a
  store-buffering candidate). Plan the calls before you start.
- The tests use the `LincheckSettings` API — the examples in `GUIDE.md` §3 show the old `ModelCheckingOptions` API.
  Copy the shape of `repos/jctools/tests/JCToolsQueuesTest.kt` (random scenarios) and
  `repos/jctools/tests/FindingMpscOfferFullTest.kt` (one custom scenario). The harness functions are in
  `harness/src/JmmHunt.kt` (`model(Model.SC|JMM)`, `checkOrFail`, `explore`).
- JDK 17 is the default; JDK 21 is `/usr/lib/jvm/java-21-openjdk-amd64` (prefix *every* script call with
  `HUNT_JAVA_HOME=...` when the library needs it and record it). JDK 8 exists but is not supported by the kit.
- Network: Maven Central through `hunt-fetch`; GitHub read-only (`curl https://raw.githubusercontent.com/...`,
  `gh api -X GET ...` from any directory). **GET requests only**: never open issues, comments or pull requests.

## 2. Scope of the work

Scout mode as in `GUIDE-ADDENDUM.md` §A, with the budget above, **plus the verification steps of `GUIDE.md` §6 for
every candidate** — the lead and a verifier re-check, but the first run showed that a candidate without its
minimized test, its explanation from the source and its quoted contract cannot be judged:

1. minimize into `tests/Finding<Name>Test.kt` (one custom scenario, the three methods `classic`/`sc`/`jmm`) and run
   it: `jmm`-only candidates must pass `sc`; **always run `classic` too**, for every candidate
   (`bin/hunt-run repos/<slug> <Class> classic 120`, see addendum B2): the classic model checker is the mature
   reference, so an interleaving or single-thread candidate must fail under it and a relaxed-memory one must pass,
   and the result goes into the deliverables (`checkers.classic`). A test that is not a Lincheck operation test
   gets a `classic()` method running its scenario under `Lincheck.runConcurrentTest(invocations) { ... }`;
   `python3 scripts/run_classic.py` re-runs every finding's `classic` method;
2. explain it from the library's source lines and access modes; quote the contract (file:line or URL);
3. a `jmm`-only candidate needs `herd/<Name>.java.litmus` (JAM21) **and** `herd/<Name>.litmus` (AArch64, the
   instructions HotSpot emits, addendum B1 and `herd/README.md`) run with `bin/hunt-herd`; examples are under
   `repos/zio/herd/`, `repos/jctools/herd/`, `repos/_model/herd/`. A store-buffering candidate gets one jcstress test
   (`jcstress/<Name>.java`, package `hunt`, like `repos/jctools/jcstress/`) and one `hunt-jcstress` run;
4. check upstream (issue tracker, newer releases, default branch) with GET requests.

## 3. Deliverables

In `repos/<slug>/`, as in `GUIDE-ADDENDUM.md` §C: `tests/*.kt`, `out/logs/` (written by the scripts; leave them
there), `herd/*`, `jcstress/*`, `coordinates.txt` (written by `hunt-fetch`), `RESULT.md` (format of `GUIDE.md` §7)
and `findings.json` (schema of addendum §C). New in this run, for **every candidate of class `BUG-*`**:

### 3a. `explanations/<key>.md` — the plain-language explanation

Same shape as the first run's explanations (read `site/content/explanations/F01.md`, `F24.md` and two or three
others before writing): a `<!-- brief -->` paragraph of 4–6 short sentences (what the structure is, what it
promises, what goes wrong, why, how it was shown), then `<!-- details -->` with

- `### The problem in a few lines` — the scenario as code, with *Expected* and *Observed*;
- one or two sections that quote the relevant library lines (with file names and line numbers) and say why the
  accesses race;
- `### Step by step` — a numbered list of the steps of the failing execution, each naming the line it runs.

Short sentences, simple words, no hedging; every line number must be one you read in `sources/`.

### 3b. `stories/<key>.json` — the data of the state-change diagram

The findings report draws, for every finding, a table with one row per step of the failing execution: one column
per thread (what it does in that step) and one column per piece of the structure's state (its value after the step,
changed cells highlighted). Write the steps of `### Step by step` as JSON in this schema
(`stories/F01.json` at the kit root is the worked example; read it):

```json
{
  "finding": "<key>",
  "caption": "one sentence: the structure, its size and initial content, the threads",
  "threads": [{"id": "T1", "name": "consumer"}, {"id": "T2", "name": "producer"}],
  "state": [
    {"key": "head", "label": "head", "kind": "value"},
    {"key": "slots", "label": "buffer", "kind": "array"},
    {"key": "sb1", "label": "T1 store buffer", "kind": "pending"}
  ],
  "initial": {"head": 0, "slots": [null, null], "sb1": []},
  "steps": [
    {"thread": "init|T1|T2|after", "op": "offer(1)", "action": "what this step does, one sentence",
     "src": "File.java:123", "reads": "optional: x → 0 (what was read)", "set": {"head": 1},
     "result": "optional: the return value when the operation ends in this step",
     "mark": "optional: stale (a read that misses a newer write) | bad (where the contract breaks)"}
  ],
  "outcome": "one or two sentences: what the threads observed and why no sequential order explains it"
}
```

- `kind`: `value` (a scalar, string or number), `array` (a JSON array: one box per slot, `null` = empty), `pending`
  (a list of strings: writes a thread has made that other threads cannot see yet — store buffers, or values in
  flight on weakly ordered hardware), `text` (free text such as a node list `A → B → C`).
- `set` holds only the keys that change in the step; the renderer carries the rest forward.
- Use `init` for the operations before the parallel part and `after` for those after it.
- Keep it to the steps that matter (5–15 rows); 3–7 state columns. Values must match the explanation.
- Check the file: `python3 publish/build_findings_report.py --check-story repos/<slug>/stories/<key>.json`
  (prints schema problems and renders the table to `/tmp/story-check.html`).

## 4. Classification and the first run's results

Use the vocabulary of `GUIDE.md` §6 for `RESULT.md` and of addendum §C for `findings.json`. The first run's
confirmed findings and rejected candidates are in `data/findings.json` and `data/rejected-candidates.json`; when your
library carries a copy of a structure the first run tested (a JCTools, Agrona or ConcurrentLinkedHashMap copy, a
DataCarrier twin, a Pulsar-family map), say whether the first run's finding is present, absent or fixed in the copy.

## 5. Final message

Three lines, as in addendum §C: `RESULT: <slug> structures=<n> candidates=<n> (keys with class) toolgaps=<n>`, one
line saying what could not be tested and why, one line with anything the lead must know.

## 6. Checker pitfalls found during this run

- **A hash code of 1 becomes 0.** For objects created during the run, Lincheck makes a `hashCode()` of 1 come out as 0
  (found with xodus): an `Integer` key 1, or any object whose `hashCode()` is 1, lands in the wrong bucket of a
  hash-based structure, and the test fails under all three checkers. Use keys from 2 upwards.
- **Relocated artifacts.** Some coordinates are relocation POMs (e.g. `org.apache.activemq:artemis-commons` →
  `org.apache.artemis:artemis-commons`); fetch the target and record it.
- **Addendum B1.5 is out of date.** The fences it lists are modelled since Lincheck `a5c12aff` (defect L05, fixed),
  which the kit's Lincheck `64b0c39d` contains (found with cache2k). A `jmm` failure of a `StampedLock` optimistic
  read or of a hand-written sequence lock is therefore no longer a tool artefact by default: judge it like any
  other `jmm`-only failure (B1, herd7).
- **A "hang" inside the instrumentation.** A `jmm` or `sc` report "The execution has hung, see the thread dump" whose
  dump shows the tested thread inside `retransformClasses` is defect L33 (found with okio and cache2k): a class used for
  the first time inside an execution, such as Kotlin's `ArraysKt` or `CollectionsKt`, is instrumented there and takes
  longer than the invocation timeout. Keep Kotlin collection helpers out of the operations.
- **A loop of more than 50 iterations is a "hang".** Every checker cuts a loop at 50 iterations and reports a livelock
  (defect L32, found with jackson-databind, cache2k, clhm and micrometer): a `clear()` or rehash over 64 slots fails
  for no reason. Raise `loopDetection { loopBound = ... }` in the test, or keep the structure small.
- **A timed park is a deadlock under `sc`/`jmm`** (defect L34, found with commons-lang): `parkNanos` waits for an
  unpark there. Keep timed waits out of the operations or test them under `classic` only.
- **A `@Validate` function needs a post part under `sc`/`jmm`** (defect L35, found with parseq and lucene): without
  one, nothing joins the parallel threads before the validation. Give every custom scenario a `post { … }` part.
- **`IllegalAccessError` under `sc`/`jmm`** for a public method whose return type is package-private (defect L36,
  found with prometheus and ehcache). In a test, avoid calls whose declared return type the test cannot access; inside
  the library there is no workaround (no ehcache `Cache` can be built under `sc`/`jmm`).
- **`IdentityHashMap` crashes every checker** (defect L37, found with micrometer): code that uses a `null` key of an
  `IdentityHashMap` or iterates one fails with a `NullPointerException` in `SnapshotTracker.restoreValues`.
  Run `IdentityHashMap.maskNull`/`unmaskNull` as ignored sections (`ignoreIdentityHashMapNullKey()` in
  `repos/micrometer/tests/Support.kt`).
