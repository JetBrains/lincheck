# Model Checking Java Relaxed Memory Concurrency

This branch reproduces the performance experiments from the unpublished paper
*Model Checking Java Relaxed Memory Concurrency*.

- **Section 5.2, Table 2** compares GenMC, Javlin, and JMC on the synthetic TruSt benchmarks under
  sequential consistency. The `lincheck-synthetic` driver runs Javlin, the event-structure checker in Lincheck.
- **Section 5.3, Table 3** compares Lincheck's interleaving-based checker with its event-structure checker
  under sequential consistency and the relaxed Java memory model on 12 concurrent data structures.

## Run the experiments

Use Linux, Python 3.9 or later, Git, and a JDK 17. GenMC also requires CMake, a C++ build toolchain,
and Clang/LLVM 19. Install the following packages on Debian or Ubuntu.

```sh
apt-get install cmake clang-19 llvm-19 llvm-19-dev libffi-dev zlib1g-dev libedit-dev make
```

The setup script can download Temurin 17 when it cannot find a local JDK.
Setup requires network access to GitHub, Maven Central, and the Gradle distribution servers.

```sh
./run-evaluation --quick                  # One synthetic case per tool and one data structure per strategy
./run-evaluation --timeout 1200           # Both experiments with the paper's 20-minute per-run limit
./run-evaluation --skip-setup --repeats 5 # Reuse the built tools and run each cell five times
./run-evaluation --skip-setup --skip-experiments  # Regenerate reports from existing records
```

Use `--suites synthetic` or `--suites datastructures` to run one experiment.
Use `--tools` to select synthetic checkers and `--strategies` to select Lincheck strategies.
Use `--resume` to skip runs that already have a result record.

### Tool revisions

[`config/tools.json`](config/tools.json) pins all three tools to commits in their public repositories.

| Tool | Default commit | Notes |
| --- | --- | --- |
| Lincheck (Javlin) | [`017abd2f`](https://github.com/JetBrains/lincheck/commit/017abd2f428832b936edeb5b20d691791e69ae55) | Includes the exploration counters and overwritten-write read-candidate filter. Earlier runs used [`10e1c436`](https://github.com/JetBrains/lincheck/commit/10e1c43629efbf70cc0ec01b3a37db823e24425e). |
| JMC | `5e532034` | [The JMC patch](patches/jmc) supplies test discovery and test-suite changes. |
| GenMC | `29b03a66` (v0.17.0) | [The GenMC patches](patches/genmc) enable the LLVM 19 build and disable the revisit optimization used by the unmodified tool. |

Run `./setup` to build the tools separately. Use `./setup --jdk /path/to/jdk-17` to select a JDK,
`./setup --tools jmc genmc` to select a subset, or `./setup --skip-fetch` to rebuild existing sources.
Change the Lincheck pin in `config/tools.json`, or pass `--lincheck-source /path/to/lincheck` to
`setup` or `run-evaluation`, to test a different revision.

Setup writes the source revisions and applied patches to `tools/src/<tool>/EVAL-PROVENANCE.json`.
It adds the Lincheck and JMC benchmark sources to their Gradle test builds and exports the test
runtimes to `tools/runtime/`. The drivers then launch a fresh JVM for each Java benchmark run.

## Experiment details

### Table 2 — TruSt benchmarks

[`eval/synthetic/cases.json`](eval/synthetic/cases.json) defines the thread counts and expected
execution counts for `lastzero`, `exp-mem`, and `exp-mem-2`.
The `lincheck-synthetic`, `genmc-synthetic`, and `jmc-synthetic` drivers run under sequential consistency.
GenMC uses `--sc --nthreads=1 --v1`. The Lincheck runs use a cap of 2,000,000 invocations per test.
The default JMC run skips `exp-mem-2(6)`, which has no reported JMC result in Table 2.

The result records store execution counts, the checker outcome, and timings. The report uses the
checker's own elapsed time when available. The process wall time is also recorded.

### Table 3 — Lincheck integration tests

[`eval/datastructures/cases.json`](eval/datastructures/cases.json) lists the 12 test classes.
The standard configuration uses 30 scenarios with three threads and two operations per thread,
with an invocation limit of 7,500 per scenario. ConcurrentLinkedDeque uses a limit of 1,000.

| Driver | Strategy |
| --- | --- |
| `lincheck-baseline` | Lincheck's interleaving-based model checker |
| `lincheck-eventstruct-sc` | Event-structure model checking under sequential consistency |
| `lincheck-eventstruct-jmm` | Event-structure model checking under the relaxed Java memory model |

The result records store the checker outcome, JUnit time, invocation and execution-graph counts,
and the ratio of events in an event structure to events in an execution graph.
The benchmark overlay uses an initial capacity of 32 and a loop bound of 300 for SingleWriterHashTable.

## Results and reports

Each run writes a JSON record and process log under `results/<suite>/<tool>/`.
Lincheck runs also save JUnit output. The raw records include the command, configuration,
timings, status, and tool provenance.

| File under `results/reports/` | Contents |
| --- | --- |
| `summary.json`, `summary.txt`, `summary.md` | Execution counts, statuses, and timing summaries |
| `table-synthetic.tex` | TruSt comparison for Table 2 |
| `table-datastructures.tex` | Data-structure comparison for Table 3 |
| `table-datastructures-exploration.tex` | Additional exploration statistics per configuration |

Run `./report/print-results --formats tex md` to regenerate selected output formats.
The LaTeX tables use `booktabs` and a `\code` command supplied by the document preamble.
Run `./report/system-spec --results` to record the hardware, software, tool revisions, and run parameters.
The end-to-end script saves that information in `results/system.txt`.
