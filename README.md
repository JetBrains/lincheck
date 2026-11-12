# Event-structure model checking: evaluation set-up

Scripts and benchmark sources to re-run the evaluation of Viliam Dokov's thesis
*Extending Lincheck with Support for Java's Relaxed Access Modes*
([thesis sources](https://github.com/viliamDokov/thesis-lincheck),
[artefact](https://github.com/viliamDokov/thesis-artefact)):
Table 6.1 (twelve data structures under Lincheck's model-checking strategies) and
Table 6.2 (synthetic TruSt benchmarks under GenMC, Lincheck and JMC).
Every tool is fetched by commit hash from its public repository, built here,
run from these scripts, and the results are collected as JSON and rendered as text, Markdown and LaTeX tables.

This is a notes-and-scripts branch without the repository's sources;
the checker under test is the public [JetBrains/lincheck](https://github.com/JetBrains/lincheck) at the pinned commit.

## Layout

| Path | Purpose |
| --- | --- |
| [`config/tools.json`](config/tools.json) | Repositories, commit hashes and patches of Lincheck, JMC and GenMC; JDK major version. |
| [`setup`](setup) | Fetches the tools at the pinned commits, applies the patches, builds them and exports the test runtimes under `tools/`. |
| [`eval/synthetic/`](eval/synthetic/) | `lincheck-synthetic`, `jmc-synthetic`, `genmc-synthetic`: Table 6.2 drivers, [`cases.json`](eval/synthetic/cases.json), and the benchmark programs per tool. |
| [`eval/datastructures/`](eval/datastructures/) | `lincheck-baseline`, `lincheck-eventstruct-sc`, `lincheck-eventstruct-jmm`: Table 6.1 drivers, [`cases.json`](eval/datastructures/cases.json), and the benchmark test classes. |
| [`report/print-results`](report/print-results) | Renders `results/` into `results/reports/` as JSON, plain text, Markdown and LaTeX. |
| [`report/system-spec`](report/system-spec) | Prints the machine, tool-chain, tool-revision and run-parameter specification as `param: value` lines. |
| [`run-evaluation`](run-evaluation) | End-to-end: set-up, experiments, reports; each stage can be skipped. |
| [`patches/`](patches/) | The artefact's changes to JMC and GenMC on top of the pinned upstream commits. |
| `tools/` (git-ignored) | Fetched sources (`tools/src/<tool>`), builds and exported runtimes (`tools/runtime/*.json`). |
| `results/` (git-ignored) | One JSON record per run under `results/<suite>/<tool>/`, reports under `results/reports/`. |

## Requirements

- Linux, Python 3.9 or newer, `git`.
- A JDK 17 for Gradle and the test JVMs.
  `setup` uses `--jdk`, `EVAL_JAVA_HOME`, a JDK 17 found under `~/.gradle/jdks` or `/usr/lib/jvm`,
  or downloads Temurin 17 from Adoptium into `tools/jdk/`.
  Lincheck's Gradle 9 and JMC's Gradle 8.4 both run on it; the Lincheck test toolchain is pinned to 17.
- For GenMC: CMake and Clang/LLVM 19 (Debian/Ubuntu:
  `apt-get install cmake clang-19 llvm-19 llvm-19-dev libffi-dev zlib1g-dev libedit-dev make`),
  or set `CC`/`CXX` to another Clang that the pinned GenMC supports.
  GNU `time` (`/usr/bin/time`) adds peak-RSS to the GenMC records when present.
- Network access to GitHub, Maven Central and the Gradle distribution servers during `setup`.

## Running everything

```sh
./run-evaluation                          # set-up, all experiments once, all report formats
./run-evaluation --quick                  # smoke subset (one synthetic case per tool, one data structure per strategy)
./run-evaluation --skip-setup --repeats 5 # re-run the experiments on the already built tools
./run-evaluation --skip-setup --skip-experiments --with-thesis   # regenerate the reports only
```

`--suites`, `--tools` and `--strategies` select parts of the matrix,
`--thesis-repeats` applies the artefact's per-case repetition counts to the synthetic benchmarks,
`--timeout` bounds every run (default: 1,200 s per synthetic run;
1,800 s per data-structure cell, whose test methods also carry a 20-minute JUnit timeout),
and `--resume` keeps the records already present in `results/`.

### Set-up by hand

```sh
./setup                                        # all three tools at the pinned commits
./setup --tools jmc genmc                      # a subset
./setup --lincheck-source /path/to/lincheck    # a local Lincheck checkout instead of the pinned commit
./setup --skip-fetch                           # rebuild from the sources already under tools/src
```

`setup` records what it fetched in `tools/src/<tool>/EVAL-PROVENANCE.json`
(repository, commit, patches, or the local path and its `HEAD`).
Lincheck is built with two source overlays added through Gradle init scripts, the checker itself is untouched:
[`eval/datastructures/lincheck/src`](eval/datastructures/lincheck/src) joins the integration-test module,
[`eval/synthetic/lincheck/src`](eval/synthetic/lincheck/src) joins the unit-test source set.
The `evalExportRuntime` tasks write each test task's Java launcher, JVM arguments, classpath and working
directory to `tools/runtime/`, so the drivers start one fresh JVM per run without Gradle.
JMC gets the thesis's synthetic tests ([`eval/synthetic/jmc/src`](eval/synthetic/jmc/src)) the same way,
plus a small JUnit-platform launcher (`JmcSingleTestRunner`).
GenMC is built with CMake (`RelWithDebInfo`, as in the artefact) inside its source directory.

### Pinned revisions

| Tool | Default commit | Notes |
| --- | --- | --- |
| Lincheck | [`017abd2f`](https://github.com/JetBrains/lincheck/commit/017abd2f428832b936edeb5b20d691791e69ae55) | Includes the exploration counters and the overwritten-write read-candidate filter for the release-acquire and Relaxed Java checkers. The earlier experiments used `10e1c436`. Use the setup script's local Lincheck checkout option to test other builds. |
| JMC | `5e532034` | The upstream commit matching the artefact's JMC snapshot (621 of 631 files identical). [`patches/jmc`](patches/jmc) carries the artefact's remaining changes: JUnit 5.13 dependency bumps, `JmcTestEngine` discovery of `@JmcCheck` methods, two test fixes. The synthetic tests are the overlay, not a patch. |
| GenMC | `29b03a66` (v0.17.0) | The revision named in the artefact README. [`patches/genmc/0001`](patches/genmc/0001-llvm19-build-fixes.patch) makes it build with LLVM 19; [`0002`](patches/genmc/0002-disable-revisit-optimization.patch) is the artefact's removal of `tryOptimizeRevisits` in `GenMCDriver.cpp`, which changes GenMC's exploration. Drop it from `config/tools.json` to measure unmodified GenMC. |

## Experiments and collected data

### Synthetic benchmarks (Table 6.2)

`eval/synthetic/cases.json` lists *lastzero*(10, 13, 15), *exp-mem*(7, 8, 9) and *exp-mem-2*(4, 5, 6)
with the expected number of complete executions per tool (Lincheck explores fewer *exp-mem-2* executions
than GenMC and JMC, as in the thesis) and the artefact's repetition counts.
All three tools run the sequentially consistent model; GenMC receives `--sc --nthreads=1 --v1`.
Every Lincheck synthetic test has the same invocation cap of 2,000,000, the largest any case needs
(exp-mem(9) exhausts after 1,385,179 invocations, of which 725,760 are consistent);
the artefact's per-test caps (20,000 to 1,000,000) cut off exp-mem(8) and exp-mem(9) before exhaustion.
JMC keeps the artefact's uniform `numIterations = 1_000_000`, which covers every JMC case except the skipped exp-mem-2(6).
JMC's *exp-mem-2*(6) is skipped unless requested, as in the artefact.

Each record (`results/synthetic/<tool>/<case>-rep<k>.json`) holds the status
(`PASS`, `COUNT_MISMATCH`, `CAP_REACHED`, `TIMEOUT`, `TOOL_ERROR`, `NO_COUNT`),
the explored executions and the expected count, the tool's own time
(Lincheck: the exploration loop; JMC: the JUnit launcher; GenMC: its reported wall-clock time),
the process wall time, the command, and for Lincheck the strategy statistics.

### Data structures (Table 6.1)

`eval/datastructures/cases.json` lists the twelve classes of the artefact's `datastructures/eventstructure`
suite with the artefact's configuration (30 scenarios, 7,500 invocations per scenario, 3 threads × 2 actors,
2 initial and 2 final actors, no minimisation, plus the per-class exceptions documented in the sources).
Three strategies are run; the stress strategy of the thesis is out of scope:

| Script | Strategy | JUnit method |
| --- | --- | --- |
| `lincheck-baseline` | previous model-checking strategy (schedule exploration, no DPOR) | `testWithModelCheckingStrategy` |
| `lincheck-eventstruct-sc` | event-structure strategy, sequential consistency | `testWithEventStructureStrategySC` |
| `lincheck-eventstruct-jmm` | event-structure strategy, relaxed Java model (JRC11) | `testWithEventStructureStrategyRelaxedJava` |

Each record (`results/datastructures/lincheck-<strategy>/<case>-rep<k>.json`) holds the checker outcome
(`NO_FAILURE` or the returned `LincheckFailure` type; `bug_detected`), the JUnit time of the method,
the `checkImpl` time, the process wall time, the printed configuration, and the exploration statistics
summed over the scenarios: invocations run (every strategy), consistent and inconsistent invocations,
discarded explorations and execution graphs considered (event-structure strategies),
and the event statistics: average events per execution graph and per event structure, their maxima,
and the ratio of event-structure to execution-graph events.
The statistics come from Lincheck's INFO log (`-Dlincheck.logLevel=INFO`), captured per run;
a Lincheck revision without them yields `null` fields, not errors.

## Reports

```sh
./report/print-results                       # all formats into results/reports/
./report/print-results --formats tex md      # a subset
./report/print-results --with-thesis         # add the thesis's published numbers (txt, md)
```

| File | Contents |
| --- | --- |
| `summary.json` | Aggregated cells: mean and sample standard deviation of the times, statuses, counts and event statistics. |
| `summary.txt`, `summary.md` | The same as plain-text and Markdown tables. |
| `table-datastructures.tex` | Table 6.1 in the thesis's layout (`\code`, booktabs; starred bold cells are detected failures). |
| `table-datastructures-exploration.tex` | Invocations, consistent/inconsistent, graphs considered and event statistics per cell. |
| `table-synthetic.tex` | Table 6.2 in the thesis's layout (executions and time per tool). |

The `.tex` files contain a complete `table` environment and no preamble; include them with `\input{...}`
in a document that loads `booktabs` and defines `\code` (for example `\newcommand{\code}[1]{\texttt{#1}}`).

## Experimental setup of a run

The paper's "experimental setup" paragraph is assembled from `report/system-spec`:

```sh
./report/system-spec              # machine and tool chain of this host, as `param: value` lines
./report/system-spec --results    # plus the parameters of the runs recorded under results/
./report/system-spec --json
```

It reports the machine (DMI vendor and product, virtualisation hints, container), the CPU
(model, sockets, cores, threads, maximal frequency, caches), the RAM and any cgroup memory limit,
the OS, kernel, Python and git versions, the JDK and Gradle versions the tools are built and run with,
the LLVM, Clang, CMake and build type of GenMC, the revision and patches of every tool
(from `tools/src/<tool>/EVAL-PROVENANCE.json`), and, with `--results`, the maximal JVM heaps,
the tools, cases, repetitions, per-run timeouts and dates of the recorded runs.
`run-evaluation` writes this listing to `results/system.txt` before rendering the reports,
so a results directory carries its own setup description.

Other facts about a run live next to the records:

| Where | What |
| --- | --- |
| `results/<suite>/<tool>/<case>-rep<k>.json` | The record: status, counts, timings, the exact command and working directory, `started_utc`, a short `host` block, and the tool's `EVAL-PROVENANCE.json` content. |
| `results/<suite>/<tool>/<case>-rep<k>/` | The run's `process.log` (stdout and stderr of the tool) and, for Lincheck runs, the one-method JUnit XML with `stdout.txt` / `stderr.txt`. |
| `results/system.txt` | The `system-spec --results` listing saved by `run-evaluation`. |
| `results/reports/summary.json` | The aggregated cells behind every table, with the number of records per suite. |
| `tools/runtime/*.json` | The exported test runtimes: Java launcher, JVM arguments (heap, agent), classpath, working directory; `genmc.json` has the binary and its `--version` output. |
| `tools/src/<tool>/EVAL-PROVENANCE.json` | Repository and commit (or local path and `HEAD`) plus the applied patches, written by `setup`. |

Timing scopes differ between tools and are kept separate in the records:
Lincheck's `tool_seconds` is the exploration loop, `junit_seconds` the JUnit method, `wall_seconds` the whole JVM;
JMC's `tool_seconds` is the JUnit launcher inside the JVM; GenMC's `tool_seconds` is its own reported wall-clock time.
The tables use `tool_seconds` for Table 6.2 and `junit_seconds` for Table 6.1 (the artefact's measure).

## Provenance of the benchmark sources

- `eval/datastructures/lincheck/src`: the artefact's `integration-test/.../datastructures/eventstructure` classes
  and their support classes, with `MemoryModel.JAM21` renamed to the current `MemoryModel.RelaxedJava`,
  `checkImpl` recording (`Recording.kt`) in place of the artefact's `expected = AssertionError` assertions,
  the JUnit launcher `SingleMethodRunner`,
  and `ESingleWriterHashTableTest` pinned to initial capacity 32 and loop bound 300
  (the artefact: capacity 30 and the default bound 50, under which every strategy stopped with `ManagedLivelockFailure`
  in a resize copy loop).
  With capacity 32, the keys Lincheck generates for this test (about −5 to 5) never fill both probed slots,
  so no resize runs and the bound is not reached; it is pinned so that a resize, if one occurs, is not cut off.
- `eval/synthetic/lincheck/src`: the TruSt programs as Lincheck litmus tests (`ThesisTrustTests.kt`) with the
  measurement wrapper `ThesisBenchmark.kt`.
- `eval/synthetic/jmc/src`: the artefact's `LastZeroTest`, `ExpMem1Test` and `ExmMem2Test`.
- `eval/synthetic/genmc/programs`: the artefact's `lastzero.c`, `lastzero0.c`, `exp-mem0.c` and `exp-mem1.c`.
