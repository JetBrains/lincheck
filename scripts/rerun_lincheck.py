#!/usr/bin/env python3
"""Re-runs every case of the hunt against another Lincheck build: the findings, the classic checks and the defects.

Usage (from the kit root):
    python3 scripts/rerun_lincheck.py <label> <libs-dir> <harness-jar> [kind ...]
e.g. python3 scripts/rerun_lincheck.py integration experimental build harness/build-integration/harness.jar
     python3 scripts/rerun_lincheck.py 64b0c39d-now lincheck-libs harness/build/harness.jar defect toolgap false-positive

Kinds of cases (all by default):
  finding         every reproducer of data/findings.json, with its expected status;
  classic         every run of data/classic-checks.json (the `classic` method of every finding's and rejected
                  candidate's Lincheck tests), expected as recorded there;
  defect          every `bin/hunt-run` command of LINCHECK-OPEN-DEFECTS.md, under its defect, with the outcome its
                  comment gives on 64b0c39d where there is one;
  toolgap         every run of the TOOL-GAP table of review/rerun-64b0c39d.md, with its defect;
  false-positive  the `sc` and `jmm` methods of the tests of the rejected candidates with the verdict
                  LINCHECK-FALSE-POSITIVE, with their defects.
Logs go to review/rerun-<label>-logs/<slug>/, the records to review/rerun-<label>.json (one per run). A run that
already has a record is skipped, so an interrupted pass resumes; delete the record to run it again.

    python3 scripts/rerun_lincheck.py <label> <libs-dir> <harness-jar> --retry-timeouts <seconds>
runs every TIMEOUT of the pass again with the longer timeout (a loaded machine stretches the 300 s ones) and keeps the
outcome in the record's `retry` field; logs go to review/rerun-<label>-long-logs/<slug>/.
"""
import json
import os
import re
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_classic  # noqa: E402  (test discovery, repository preparation, status parsing)

H = run_classic.H
TIMEOUT = 300


def finding_cases(findings):
    for f in findings:
        for run in f.get("repro") or []:
            yield dict(kind="finding", id=f["id"], slug=f["slug"], cls=run["class"], method=run["method"],
                       expected=run.get("expect", "FAIL"), timeout=run.get("timeout", TIMEOUT))


def classic_cases():
    data = json.loads((H / "data" / "classic-checks.json").read_text())
    for check in data["checks"]:
        for test in check["tests"]:
            yield dict(kind="classic", id=check["id"], slug=check["slug"], cls=test["cls"], method="classic",
                       expected=test["status"], timeout=TIMEOUT)


def defect_cases():
    defect = None
    for line in (H / "LINCHECK-OPEN-DEFECTS.md").read_text().splitlines():
        heading = re.match(r"^## (L\d+)\b", line)
        if heading:
            defect = heading.group(1)
            continue
        run = re.match(r"^\s*bin/hunt-run\s+repos/(\S+)\s+(\S+)\s+(\w+)(?:\s+(\d+))?\s*(?:#\s*(.*))?$", line)
        if defect and run:
            comment = run.group(5) or ""
            before = next((s for s in ("TIMEOUT", "CRASH", "FAIL", "PASS") if re.search(rf"\b{s}\b", comment)),
                          "PASS" if re.search(r"\bpasses\b", comment) else None)
            yield dict(kind="defect", id=defect, slug=run.group(1), cls=run.group(2), method=run.group(3),
                       expected=before, note=comment, timeout=int(run.group(4) or TIMEOUT))


def toolgap_cases():
    text = (H / "review" / "rerun-64b0c39d.md").read_text()
    table = text.partition("## Tests the testing agents marked TOOL-GAP")[2].partition("\n## ")[0]
    for row in re.finditer(r"^\| `([^/`]+)/([\w.$]+)\.(\w+)` \| [^|]* \| ([^|]*) \| ([^|]*) \|$", table, re.M):
        now = row.group(4).strip()
        yield dict(kind="toolgap", id=row.group(5).strip(), slug=row.group(1), cls=row.group(2), method=row.group(3),
                   expected=now.split(":")[0].strip(), note=now, timeout=TIMEOUT)


def false_positive_cases():
    rejected = {r.get("key"): r for r in json.loads((H / "data" / "rejected-candidates.json").read_text())}
    for item in run_classic.checks():
        if item["kind"] != "rejected" or item["verdict"] != "LINCHECK-FALSE-POSITIVE":
            continue
        issues = ", ".join((rejected.get(item["key"]) or {}).get("lincheck_issues") or []) or "?"
        for info in item["runnable"]:
            text = (H / info["file"]).read_text(errors="replace")
            for method in ("sc", "jmm"):
                if re.search(rf"fun\s+{method}\s*\(", text):
                    yield dict(kind="false-positive", id=f"{item['key']} ({issues})", slug=item["slug"],
                               cls=info["fq"], method=method, expected="FAIL", timeout=TIMEOUT)


def repo_settings(findings):
    """Slug -> JVM arguments and slug -> JDK, as the findings of the repository give them."""
    jvm_args, jdks = {}, {}
    for f in findings:
        jvm_args.setdefault(f["slug"], f.get("jvm_args"))
        jdks.setdefault(f["slug"], f.get("jdk", 17))
    return jvm_args, jdks


def run_case(case, libs, harness, log_root, timeout, jdk, jvm_args, compiled=True):
    env = run_classic.repo_env(case["slug"], jdk, jvm_args)
    env.update(HUNT_LINCHECK_LIBS=libs, HUNT_HARNESS_JAR=str((H / harness).resolve()),
               HUNT_LOG_DIR=str(log_root / case["slug"]))
    env.setdefault("HUNT_SLOTS", "6")
    if compiled:
        subprocess.run(["bin/hunt-run", f"repos/{case['slug']}", case["cls"], case["method"], str(timeout)],
                       cwd=H, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    log = log_root / case["slug"] / f"{case['cls']}.{case['method']}.log"
    status, millis = run_classic.status_of(log)
    return status, millis, (str(log.relative_to(H)) if log.exists() else None)


def retry_timeouts(label, libs, harness, timeout):
    out_path = H / "review" / f"rerun-{label}.json"
    records = json.loads(out_path.read_text())
    todo = [r for r in records if r["status"] == "TIMEOUT" and "retry" not in r]
    print(f"{label}: {len(todo)} timeouts to run again with {timeout} s", flush=True)
    log_root = H / "review" / f"rerun-{label}-long-logs"
    jvm_args, jdks = repo_settings(json.loads((H / "data" / "findings.json").read_text()))

    def run(record):
        status, millis, log = run_case(record, libs, harness, log_root, timeout, jdks.get(record["slug"]),
                                       jvm_args.get(record["slug"]))
        record["retry"] = dict(timeout=timeout, status=status or "NO-RESULT", millis=millis, log=log)
        return record

    with ThreadPoolExecutor(6) as pool:
        for record in pool.map(run, todo):
            out_path.write_text(json.dumps(records, indent=1, ensure_ascii=True) + "\n")
            print(f"{record['kind']} {record['id']} {record['slug']} {record['cls']}.{record['method']}: "
                  f"{record['retry']['status']} in {record['retry']['millis']} ms (was {record.get('expected')})", flush=True)


def main():
    label, libs, harness = sys.argv[1:4]
    if sys.argv[4:5] == ["--retry-timeouts"]:
        return retry_timeouts(label, libs, harness, int(sys.argv[5]))
    kinds = set(sys.argv[4:]) or {"finding", "classic", "defect", "toolgap", "false-positive"}
    findings = json.loads((H / "data" / "findings.json").read_text())
    jvm_args, jdks = repo_settings(findings)
    cases = []
    for kind, source in (("finding", lambda: finding_cases(findings)), ("classic", classic_cases),
                         ("defect", defect_cases), ("toolgap", toolgap_cases),
                         ("false-positive", false_positive_cases)):
        if kind in kinds:
            cases += list(source())
    out_path = H / "review" / f"rerun-{label}.json"
    records = json.loads(out_path.read_text()) if out_path.exists() else []
    done = {(r["slug"], r["cls"], r["method"]) for r in records}
    todo, seen = [], set()
    for case in cases:
        key = (case["slug"], case["cls"], case["method"])
        if key not in done and key not in seen and (H / "repos" / case["slug"]).exists():
            seen.add(key)
            todo.append(case)
    print(f"{label}: {len(cases)} cases, {len(todo)} runs to do", flush=True)
    log_root = H / "review" / f"rerun-{label}-logs"

    prepared = {}
    for slug in sorted({c["slug"] for c in todo}):
        ok, _ = run_classic.prepare(slug, dict(jdk=jdks.get(slug), fetch=None))
        prepared[slug] = ok
        if not ok:
            print(f"{slug}: COMPILE FAILED", flush=True)

    def run(case):
        status, millis, log = run_case(case, libs, harness, log_root, case["timeout"], jdks.get(case["slug"]),
                                       jvm_args.get(case["slug"]), prepared.get(case["slug"]))
        return dict(case, status=status or ("NOT-COMPILED" if not prepared.get(case["slug"]) else "NO-RESULT"),
                    millis=millis, log=log)

    with ThreadPoolExecutor(6) as pool:
        for record in pool.map(run, todo):
            records.append(record)
            out_path.write_text(json.dumps(records, indent=1, ensure_ascii=True) + "\n")
            print(f"{record['kind']} {record['id']} {record['slug']} {record['cls']}.{record['method']}: "
                  f"{record['status']} (was {record.get('expected')})", flush=True)
    print(f"done: {len(records)} records in {out_path.relative_to(H)}", flush=True)


if __name__ == "__main__":
    main()
