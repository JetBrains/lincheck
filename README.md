# Lincheck bug hunt: 325 bugs in 177 JVM repositories

Concurrent code of 177 open-source JVM repositories tested with Lincheck in three runs;
the third took the 100 most-starred GitHub repositories with JVM code.
Every report has a verdict: a bug of the library, or rejected with the reason below.
Nothing was reported upstream.

| | Run 1 | Run 2 | Run 3 | Total |
|---|---|---|---|---|
| Repositories | 40 | 50 | 87 | 177 |
| Bugs | 84 | 84 | 157 | 325 |
| — found by `classic`, Lincheck's default model checker | 62 | 77 | 137 | 276 |
| — concurrent interleaving | 58 | 72 | 135 | 265 |
| — single thread | 7 | 6 | 8 | 21 |
| — relaxed memory, x86 | 6 | 0 | 0 | 6 |
| — relaxed memory, Arm | 13 | 6 | 14 | 33 |
| — critical | 21 | 13 | 13 | 47 |
| — high | 43 | 52 | 99 | 194 |
| — medium | 18 | 17 | 31 | 66 |
| — low | 2 | 2 | 14 | 18 |
| Rejected, `LINCHECK-FALSE-POSITIVE`: Lincheck false report | 17 | 12 | 3 | 32 |
| Rejected, `SPEC-ONLY`: allowed by the Java model only, by no hardware | 18 | 13 | 7 | 38 |
| Rejected, `BY-DESIGN`: allowed by the documentation | 18 | 27 | 12 | 57 |
| Rejected, `WRONG-TEST`: wrong test | 2 | 0 | 5 | 7 |
| Rejected, `UNVERIFIED`: unverified | 15 | 1 | 0 | 16 |

## Where to look

- [`report/index.html`](report/index.html): every bug with Lincheck's output, the test and the logs;
  filters by checker, memory model, severity and cause; grouping by repository, cause or severity.
  Open the file from a clone, no server needed. Rebuild: `python3 site/build.py report` (`jinja2`, `pygments`).
- [`REPORT.md`](REPORT.md): the same lists as tables.
- [`LINCHECK-OPEN-DEFECTS.md`](LINCHECK-OPEN-DEFECTS.md): Lincheck defects that are open or partly fixed.
- [`data/`](data): `findings.json`, `causes.json`, `rejected-candidates.json`, `lincheck-issues.json`,
  `repositories.json`, `classic-checks.json`.
- [`repos/<slug>/`](repos): `tests/` (`Finding*Test.kt` reproduce the bugs), `logs/`, `jcstress/`, `herd/`,
  `RESULT.md` (inventory of concurrent code), `VERIFY.md`.

## Reproducing

Linux x86-64, JDK 17 (JDK 21 for 13 repositories), `git`, `curl`, `unzip`, `python3`; `herd7` 7.58 for the litmus files.

```bash
git clone --branch lincheck-bug-hunt --single-branch https://github.com/JetBrains/lincheck.git hunt && cd hunt
./setup.sh                                          # tools, Lincheck at the pinned commit, harness
./setup.sh --lincheck-ref develop                   # ... or any commit, tag or branch of JetBrains/lincheck
./setup.sh --lincheck-src ~/src/lincheck            # ... or a local checkout
python3 scripts/run_findings.py F01                 # fetch the library, compile, run the reproducers of F01
python3 scripts/run_findings.py --repo jctools      # all bugs of one repository
python3 scripts/run_findings.py                     # all of them (hours)
```

By hand, for one repository:

```bash
bin/hunt-fetch    repos/jctools $(cat repos/jctools/coordinates.txt)   # jars -> lib/, sources -> sources/
bin/hunt-compile  repos/jctools                                        # tests/*.kt -> out/classes
bin/hunt-run      repos/jctools FindingMpscOfferFullTest sc            # PASS
bin/hunt-run      repos/jctools FindingMpscOfferFullTest jmm           # FAIL
bin/hunt-jcstress repos/jctools JCToolsMpscOfferFull                   # the same outcome on x86 hardware
bin/hunt-herd     repos/jctools/herd/*.litmus                          # JAM21 (*.java.litmus) and the Arm model
```

`data/findings.json` records which test methods fail for every bug; `scripts/run_findings.py` compares.
`setup.sh` pins a public Lincheck commit (`DEFAULT_LINCHECK_REF`). The built commit is in `lincheck-libs/LINCHECK_COMMIT`.
The third run records results from an experimental Lincheck build. A rerun at the public pin can produce different outcomes.

## Layout

```
README.md  REPORT.md         entry points
report/                      the web report
data/                        bugs, causes, rejected reports, Lincheck defects, repositories (JSON)
repos/<slug>/                tests, reproducers, litmus files, notes and logs per repository
bin/ harness/ gradle-stub/   fetch, compile and run scripts; the test harness; build glue
setup.sh  scripts/           kit set-up; the reproducer runner
herd/                        JAM21 model file, notes on the Arm mapping of Java accesses
GUIDE*.md                    the method, as given to the testing agents
selection/  site/  review/  publish/    how the lists, the report and these files were produced
lincheck-dev/                litmus tests separating Lincheck's relaxed model from JAM21 (L10, L11)
```
