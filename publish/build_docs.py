#!/usr/bin/env python3
"""Writes README.md and REPORT.md of the published branch from the lists under data/.

Usage: python3 publish/build_docs.py <target-dir>
"""
import json
import sys
from collections import Counter
from pathlib import Path

H = Path(__file__).resolve().parent.parent
TARGET = Path(sys.argv[1]).resolve()
SEVERITIES = ("critical", "high", "medium", "low")


def read(name, default):
    path = H / "data" / name
    return json.loads(path.read_text()) if path.exists() else default


def cell(text):
    return (str(text) if text is not None else "").replace("|", "\\|").replace("\n", " ").strip()


def fix_links(urls):
    """Links to the fixing commits of JetBrains/lincheck, labelled with the abbreviated hash."""
    return ", ".join(f"[`{u.rstrip('/').rsplit('/', 1)[-1][:8]}`]({u})" for u in urls if u) or "—"


def issue_status(issue):
    status = issue["status"]
    if issue.get("fix"):
        status += ": " + fix_links(issue["fix"])
    if issue.get("status_note"):
        status += f" ({issue['status_note']})"
    return status


def repo_link(slug):
    return f"[{slug}](repos/{slug}/RESULT.md)"


def top100_section(w, top100, repositories, findings):
    """The third run's selection: the most-starred GitHub repositories with JVM code, with what was found in each."""
    by_repo = {r["repo"].lower(): r for r in repositories}
    count = Counter(f["slug"] for f in findings)
    picked, skipped = top100["picked"], top100.get("skipped", [])
    w(f"## The {len(picked)} most-starred repositories with JVM code")
    w("")
    w("| Rank | Repository | Stars | Language | Run | Concurrent code listed / tested | Bugs |")
    w("|---|---|---|---|---|---|---|")
    for p in sorted(picked, key=lambda p: p["rank"]):
        r = by_repo.get(p["repo"].lower()) or by_repo.get((p.get("full_name") or "").lower()) or {}
        slug = r.get("slug") or p.get("done")
        listed = (f"{r.get('inventory_size', 0)} / {r.get('structures_tested', 0)}" if r.get("run") == 3
                  else "–")
        name = f"[{p['repo']}](https://github.com/{p['repo']})"
        w(f"| {p['rank']} | {name} | {p['stars']} | {p.get('language') or ''} | {r.get('run', '')} | "
          f"{listed if slug else ''} | {(repo_link(slug) + ': ' + str(count[slug])) if slug else ''} |")
    w("")
    if skipped:
        w("Left out of the ranking (no program code of their own):")
        w("")
        w("| Rank | Repository | Stars | Why |")
        w("|---|---|---|---|")
        for p in sorted(skipped, key=lambda p: p["rank"]):
            w(f"| {p['rank']} | [{p['repo']}](https://github.com/{p['repo']}) | {p['stars']} | {cell(p.get('reason'))} |")
        w("")


def main():
    repositories = read("repositories.json", [])
    findings = read("findings.json", [])
    rejected = read("rejected-candidates.json", [])
    issues = read("lincheck-issues.json", [])
    classic = read("classic-checks.json", {"lincheck": None, "timeout_seconds": None, "checks": []})
    classic_by_id = {c["id"]: c for c in classic["checks"] if c["kind"] == "finding"}
    f1 = [f for f in findings if f["run"] == 1]
    f2 = [f for f in findings if f["run"] == 2]
    f3 = [f for f in findings if f["run"] == 3]
    r1 = [r for r in rejected if r["run"] == 1]
    r2 = [r for r in rejected if r["run"] == 2]
    r3 = [r for r in rejected if r["run"] == 3]
    top100 = json.loads((H / "selection" / "run3" / "top100.json").read_text()) \
        if (H / "selection" / "run3" / "top100.json").exists() else {"picked": [], "skipped": []}

    def checker(f, name):
        recheck = classic_by_id.get(f["id"]) if name == "classic" else None
        value = str(recheck["status"] if recheck else (f.get("checkers") or {}).get(name) or "").upper()
        return next((s for s in ("FAIL", "PASS", "TIMEOUT") if value.startswith(s)),
                    "ERROR" if value.startswith(("CRASH", "CHECKER ERROR")) else "–")

    def verdict_counts(rows):
        return Counter(r["verdict"] for r in rows)

    lines = []
    w = lines.append
    n1 = sum(1 for r in repositories if r["run"] == 1)
    n2 = sum(1 for r in repositories if r["run"] == 2)
    n3 = sum(1 for r in repositories if r["run"] == 3)
    verdict_rows = (("LINCHECK-FALSE-POSITIVE", "Lincheck false report"),
                    ("SPEC-ONLY", "allowed by the Java model only, by no hardware"),
                    ("BY-DESIGN", "allowed by the documentation"),
                    ("WRONG-TEST", "wrong test"),
                    ("UNVERIFIED", "unverified"))
    w(f"# Lincheck bug hunt: {len(findings)} bugs in {n1 + n2 + n3} JVM repositories")
    w("")
    w(f"Concurrent code of {n1 + n2 + n3} open-source JVM repositories tested with Lincheck in three runs;")
    w(f"the third took the {len(top100['picked'])} most-starred GitHub repositories with JVM code.")
    w("Every report has a verdict: a bug of the library, or rejected with the reason below.")
    w("Nothing was reported upstream.")
    w("")
    found = sum(1 for f in findings if checker(f, "classic") == "FAIL")
    w("| | Run 1 | Run 2 | Run 3 | Total |")
    w("|---|---|---|---|---|")
    w(f"| Repositories | {n1} | {n2} | {n3} | {n1 + n2 + n3} |")

    def row(label, count):
        a_, b_, c_ = count(f1), count(f2), count(f3)
        w(f"| {label} | {a_} | {b_} | {c_} | {a_ + b_ + c_} |")

    row("Bugs", len)
    row("— found by `classic`, Lincheck's default model checker",
        lambda rows: sum(1 for f in rows if checker(f, "classic") == "FAIL"))
    for key, label in (("interleaving", "concurrent interleaving"), ("single-thread", "single thread"),
                       ("relaxed-x86", "relaxed memory, x86"), ("relaxed-arm", "relaxed memory, Arm")):
        row(f"— {label}", lambda rows, key=key: sum(1 for f in rows if f.get("category") == key))
    for sev in SEVERITIES:
        row(f"— {sev}", lambda rows, sev=sev: sum(1 for f in rows if f.get("severity") == sev))
    for verdict, label in verdict_rows:
        a_, b_, c_ = verdict_counts(r1)[verdict], verdict_counts(r2)[verdict], verdict_counts(r3)[verdict]
        w(f"| Rejected, `{verdict}`: {label} | {a_} | {b_} | {c_} | {a_ + b_ + c_} |")
    w("")
    w("## Where to look")
    w("")
    w("- [`report/index.html`](report/index.html): every bug with Lincheck's output, the test and the logs;")
    w("  filters by checker, memory model, severity and cause; grouping by repository, cause or severity.")
    w("  Open the file from a clone, no server needed. Rebuild: `python3 site/build.py report` (`jinja2`, `pygments`).")
    w("- [`REPORT.md`](REPORT.md): the same lists as tables.")
    w("- [`LINCHECK-OPEN-DEFECTS.md`](LINCHECK-OPEN-DEFECTS.md): Lincheck defects that are open or partly fixed.")
    w("- [`data/`](data): `findings.json`, `causes.json`, `rejected-candidates.json`, `lincheck-issues.json`,")
    w("  `repositories.json`, `classic-checks.json`.")
    w("- [`repos/<slug>/`](repos): `tests/` (`Finding*Test.kt` reproduce the bugs), `logs/`, `jcstress/`, `herd/`,")
    w("  `RESULT.md` (inventory of concurrent code), `VERIFY.md`.")
    w("")
    w("## Reproducing")
    w("")
    w(f"Linux x86-64, JDK 17 (JDK 21 for {sum(1 for r in repositories if r.get('jdk') == 21)} repositories), "
      "`git`, `curl`, `unzip`, `python3`; `herd7` 7.58 for the litmus files.")
    w("")
    w("```bash")
    w("git clone --branch lincheck-bug-hunt --single-branch https://github.com/JetBrains/lincheck.git hunt && cd hunt")
    w("./setup.sh                                          # tools, Lincheck at the pinned commit, harness")
    w("./setup.sh --lincheck-ref develop                   # ... or any commit, tag or branch of JetBrains/lincheck")
    w("./setup.sh --lincheck-src ~/src/lincheck            # ... or a local checkout")
    w("python3 scripts/run_findings.py F01                 # fetch the library, compile, run the reproducers of F01")
    w("python3 scripts/run_findings.py --repo jctools      # all bugs of one repository")
    w("python3 scripts/run_findings.py                     # all of them (hours)")
    w("```")
    w("")
    w("By hand, for one repository:")
    w("")
    w("```bash")
    w("bin/hunt-fetch    repos/jctools $(cat repos/jctools/coordinates.txt)   # jars -> lib/, sources -> sources/")
    w("bin/hunt-compile  repos/jctools                                        # tests/*.kt -> out/classes")
    w("bin/hunt-run      repos/jctools FindingMpscOfferFullTest sc            # PASS")
    w("bin/hunt-run      repos/jctools FindingMpscOfferFullTest jmm           # FAIL")
    w("bin/hunt-jcstress repos/jctools JCToolsMpscOfferFull                   # the same outcome on x86 hardware")
    w("bin/hunt-herd     repos/jctools/herd/*.litmus                          # JAM21 (*.java.litmus) and the Arm model")
    w("```")
    w("")
    w("`data/findings.json` records which test methods fail for every bug; `scripts/run_findings.py` compares.")
    w("`setup.sh` pins a public Lincheck commit (`DEFAULT_LINCHECK_REF`). The built commit is in `lincheck-libs/LINCHECK_COMMIT`.")
    w("The third run records results from an experimental Lincheck build. A rerun at the public pin can produce different outcomes.")
    w("")
    w("## Layout")
    w("")
    w("```")
    w("README.md  REPORT.md         entry points")
    w("report/                      the web report")
    w("data/                        bugs, causes, rejected reports, Lincheck defects, repositories (JSON)")
    w("repos/<slug>/                tests, reproducers, litmus files, notes and logs per repository")
    w("bin/ harness/ gradle-stub/   fetch, compile and run scripts; the test harness; build glue")
    w("setup.sh  scripts/           kit set-up; the reproducer runner")
    w("herd/                        JAM21 model file, notes on the Arm mapping of Java accesses")
    w("GUIDE*.md                    the method, as given to the testing agents")
    w("selection/  site/  review/  publish/    how the lists, the report and these files were produced")
    w("lincheck-dev/                litmus tests separating Lincheck's relaxed model from JAM21 (L10, L11)")
    w("```")
    (TARGET / "README.md").write_text("\n".join(lines) + "\n")

    # ------------------------------------------------------------------------------------------------- REPORT.md
    # Tables only: the web report (report/index.html) shows the same bugs with Lincheck's output.
    causes = read("causes.json", {"clusters": [], "findings": {}})
    cause_name = {c["id"]: c["name"] for c in causes["clusters"]}
    stars = {r["slug"]: r.get("stars") or 0 for r in repositories}
    repo_name = {r["slug"]: r["repo"] for r in repositories}

    lines = []
    w = lines.append
    w(f"# Lincheck bug hunt: {len(findings)} bugs in {len({f['slug'] for f in findings})} of {len(repositories)} repositories")
    w("")
    w("Web report: [`report/index.html`](report/index.html) (filters, grouping, Lincheck's output for every bug).")
    w("`classic` is Lincheck's default model checker (`InterleavingTree`); `sc` and `jmm` are the event-structure checker")
    w("under sequential consistency and under the Java memory model.")
    w("")
    found = [f for f in findings if checker(f, "classic") == "FAIL"]
    w("| | Bugs | Found by `classic` |")
    w("|---|---|---|")
    w(f"| All | {len(findings)} | {len(found)} |")
    for key, label in (("interleaving", "Interleaving"), ("single-thread", "Single thread"),
                       ("relaxed-x86", "Relaxed memory, x86"), ("relaxed-arm", "Relaxed memory, Arm")):
        rows = [f for f in findings if f.get("category") == key]
        w(f"| {label} | {len(rows)} | {sum(1 for f in rows if f in found)} |")
    for sev in SEVERITIES:
        rows = [f for f in findings if f.get("severity") == sev]
        w(f"| Severity {sev} | {len(rows)} | {sum(1 for f in rows if f in found)} |")
    for cluster in sorted(causes["clusters"], key=lambda c: -sum(1 for v in causes["findings"].values() if v == c["id"])):
        rows = [f for f in findings if causes["findings"].get(f["id"]) == cluster["id"]]
        w(f"| Cause: {cluster['name']} | {len(rows)} | {sum(1 for f in rows if f in found)} |")
    w("")
    w(f"## Bugs ({len(findings)})")
    w("")
    w("| Id | Repository | Bug | Severity | Memory model | Cause | classic | sc | jmm |")
    w("|---|---|---|---|---|---|---|---|---|")
    order = {s: i for i, s in enumerate(SEVERITIES)}
    for f in sorted(findings, key=lambda f: (-stars.get(f["slug"], 0), f["slug"], order.get(f.get("severity"), 9),
                                             int(f["id"][1:]))):
        w(f"| [{f['id']}](report/bugs/{f['id']}.html) | {repo_name.get(f['slug'], f['slug'])} | {cell(f['title'])} | "
          f"{f.get('severity')} | {f.get('category')} | {cause_name.get(causes['findings'].get(f['id']), '')} | "
          f"{checker(f, 'classic')} | {checker(f, 'sc')} | {checker(f, 'jmm')} |")
    w("")
    w(f"## Rejected reports ({len(rejected)})")
    w("")
    w("| Verdict | Repository | Class | Report | Lincheck defects |")
    w("|---|---|---|---|---|")
    verdict_order = [v for v, _ in verdict_rows]
    for r in sorted(rejected, key=lambda r: (verdict_order.index(r["verdict"]) if r["verdict"] in verdict_order else 9,
                                             -stars.get(r["slug"], 0))):
        kind = f" ({r['fp_kind']})" if r.get("fp_kind") else ""
        w(f"| `{r['verdict']}`{kind} | {repo_name.get(r['slug'], r['slug'])} | {cell(r.get('structure'))} | "
          f"{cell(r['what'])} | {', '.join(r.get('lincheck_issues') or []) or '–'} |")
    w("")
    w(f"## Lincheck defects ({len(issues)})")
    w("")
    w("| Id | Kind | Defect | Status |")
    w("|---|---|---|---|")
    for issue in issues:
        w(f"| {issue['id']} | {issue['kind']} | {cell(issue['title'])} | {cell(issue_status(issue))} |")
    w("")
    if top100["picked"]:
        top100_section(w, top100, repositories, findings)
    w(f"## Repositories ({len(repositories)})")
    w("")
    w("| Run | Repository | Stars | Artifacts tested | Tag | Commit | JDK | Bugs |")
    w("|---|---|---|---|---|---|---|---|")
    count = Counter(f["slug"] for f in findings)
    for r in sorted(repositories, key=lambda r: -(r.get("stars") or 0)):
        artifacts = ", ".join(r.get("artifacts") or []) or ("sources" if r.get("commit") else "")
        w(f"| {r['run']} | [{r['repo']}](https://github.com/{r['repo']}) | {r.get('stars') or ''} | "
          f"{cell(artifacts)} | {cell(r.get('tag') or '')} | {cell((r.get('commit') or '')[:12])} | "
          f"{r.get('jdk', 17)} | {count[r['slug']]} |")
    w("")
    (TARGET / "REPORT.md").write_text("\n".join(lines) + "\n")
    print(f"README.md, REPORT.md written ({len(findings)} findings, {len(rejected)} rejected, {len(issues)} issues)")


if __name__ == "__main__":
    main()
