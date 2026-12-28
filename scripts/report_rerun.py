#!/usr/bin/env python3
"""Writes review/rerun-<after>.md: every case of the hunt on a new Lincheck build, compared with 64b0c39d.

Usage: python3 scripts/report_rerun.py <after-label> <before-label>
Inputs: review/rerun-<label>.json of both passes (scripts/rerun_lincheck.py).
An optional review/<after-label>-build.json records the tested commit and notes.
"""
import json
import sys
from collections import Counter
from pathlib import Path

H = Path(__file__).resolve().parent.parent


def cell(text):
    return (str(text) if text is not None else "").replace("|", "\\|").replace("\n", " ").strip()


def shown(r):
    """The status of a run, with the outcome of its re-run with a longer timeout if it timed out."""
    if not r:
        return "not run"
    retry = r.get("retry")
    if not retry:
        return r["status"]
    took = f" in {retry['millis'] // 1000} s" if retry.get("millis") and retry["status"] != "TIMEOUT" else ""
    return f"{r['status']}; {retry['status']}{took} with {retry['timeout']} s"


def final(r):
    return (r.get("retry") or r)["status"]


def main():
    after, before = sys.argv[1:3]
    runs = json.loads((H / "review" / f"rerun-{after}.json").read_text())
    base = {(r["slug"], r["cls"], r["method"]): r for r in json.loads((H / "review" / f"rerun-{before}.json").read_text())}
    build_path = H / "review" / f"{after}-build.json"
    build = json.loads(build_path.read_text()) if build_path.exists() else {}
    lines = []
    w = lines.append
    w(f"# Every case of the hunt on the {after} build of Lincheck")
    w("")
    if build.get("summary"):
        w(build["summary"].strip())
        w("")
    if build.get("commit"):
        w(f"Lincheck commit: {build['commit']}.")
        w("")
    for note in build.get("build_notes", []):
        w(f"- {note}")
    if build.get("build_notes"):
        w("")
    if build.get("unit_tests"):
        w("## Lincheck's own tests")
        w("")
        w(build["unit_tests"].strip())
        w("")

    findings = [r for r in runs if r["kind"] == "finding"]
    bad = [r for r in findings if r["status"] != r["expected"]]
    retried = [r for r in bad if final(r) == r["expected"]]
    w(f"## Finding reproducers ({len(findings)} runs)")
    w("")
    w(f"Every reproducer of `data/findings.json` with its expected status: {len(findings) - len(bad)} of {len(findings)} "
      f"end as expected" + (f", {len(retried)} more when a timeout is run again with a longer one" if retried else "")
      + ("." if not bad else "; the others:"))
    w("")
    if bad:
        w("| Finding | Run | Expected | Got | Log |")
        w("|---|---|---|---|---|")
        for r in bad:
            log = (r.get("retry") or {}).get("log") or r.get("log") or ""
            w(f"| {r['id']} | `{r['cls']}.{r['method']}` | {r['expected']} | {shown(r)} | `{log}` |")
        w("")
    notes = build.get("finding_notes", {})
    for key, note in notes.items():
        w(f"- **{key}.** {note}")
    if notes:
        w("")

    classic = [r for r in runs if r["kind"] == "classic"]
    changed = [r for r in classic if r["status"] != r["expected"]]
    w(f"## Classic model checker ({len(classic)} runs)")
    w("")
    w(f"The `classic` runs of `data/classic-checks.json`, compared with their status on 64b0c39d: "
      f"{len(classic) - len(changed)} unchanged" + ("." if not changed else "; changed:"))
    w("")
    if changed:
        w("| Finding or candidate | Run | 64b0c39d | Now | Log |")
        w("|---|---|---|---|---|")
        for r in changed:
            log = (r.get("retry") or {}).get("log") or r.get("log") or ""
            w(f"| {r['id']} | `{r['cls']}.classic` | {r['expected']} | {shown(r)} | `{log}` |")
        w("")
    for key, note in build.get("classic_notes", {}).items():
        w(f"- **{key}.** {note}")
    if build.get("classic_notes"):
        w("")

    def defect_table(kind, title, intro):
        rows = [r for r in runs if r["kind"] == kind]
        if not rows:
            return
        w(f"## {title} ({len(rows)} runs)")
        w("")
        w(intro)
        w("")
        w("| Defect | Run | 64b0c39d (catalogue) | 64b0c39d (now) | Now |")
        w("|---|---|---|---|---|")
        for r in sorted(rows, key=lambda r: (int(r["id"][1:3]) if r["id"][:1] == "L" and r["id"][1:3].isdigit() else 99, r["slug"], r["cls"])):
            b = base.get((r["slug"], r["cls"], r["method"]))
            defect = r["id"].split()[0]
            w(f"| {cell(r['id'] if kind != 'defect' else defect)} | `{r['slug']}/{r['cls']}.{r['method']}` | "
              f"{cell(r.get('note') or r.get('expected') or '')} | {shown(b)} | {shown(r)} |")
        w("")

    defect_table("defect", "The reproductions of the defect catalogue",
                 "Every `bin/hunt-run` command of `LINCHECK-OPEN-DEFECTS.md`, under its defect: the outcome the catalogue "
                 "gives, the same run on 64b0c39d now, and on the new build.")
    defect_table("toolgap", "The tests the testing agents marked TOOL-GAP",
                 "The runs of the TOOL-GAP table of `review/rerun-64b0c39d.md`, with the defect named there.")
    defect_table("false-positive", "The tests of the false reports",
                 "The `sc` and `jmm` methods of the tests of the rejected candidates with the verdict "
                 "`LINCHECK-FALSE-POSITIVE` (on 64b0c39d they fail falsely; a test class may also hold the scenario "
                 "of a real finding, which keeps failing).")
    counts = Counter(r["status"] for r in runs)
    w(f"All runs: {len(runs)} ({', '.join(f'{k} {v}' for k, v in sorted(counts.items()))}); logs in "
      f"`review/rerun-{after}-logs/<slug>/`, records in `review/rerun-{after}.json`.")
    (H / "review" / f"rerun-{after}.md").write_text("\n".join(lines) + "\n")
    print(f"review/rerun-{after}.md: {len(runs)} runs, {len(bad)} finding mismatches, {len(changed)} classic changes")


if __name__ == "__main__":
    main()
