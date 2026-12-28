#!/usr/bin/env python3
"""Exports the 88 findings of the first run (site/content) as review/findings88.json, with the ids of the published site."""
import importlib.util, json, re, sys
from pathlib import Path
H = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(H / "site" / "content"))
def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path); m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m); return m
findings = load(H / "site" / "content" / "findings.py", "findings").FINDINGS
repos = {r["slug"]: r for r in load(H / "selection" / "repos.py", "repos").REPOS}
rank = {"BUG-JMM-SB": 0, "BUG-JMM-WEAK": 1, "BUG-SC": 2}
# Runs that demonstrate a finding but were not attached to its page in the first report.
EXTRA_LOGS = {
    "resilience4j-time-window": ["LockFreeSlidingTimeWindowMetricsTest.classic.log"],
    "resilience4j-ratelimiter-config": ["FindingRateLimiterConfigLostUpdateTest.classic.log"],
}
# The JDK the tests of a repository really ran on (selection/repos.py only says what was planned).
JDK21 = {"elasticsearch", "neo4j"}
out = []
for n, f in enumerate(sorted(findings, key=lambda f: rank[f["cls"]]), start=1):
    runs = []
    # Logs referenced by the first report; findings that referenced none get the log of the run that showed them.
    logs = list(f.get("logs", [])) + EXTRA_LOGS.get(f["key"], [])
    for log in logs:
        m = re.fullmatch(r"(?:.*/)?(.+)\.([A-Za-z0-9_]+)\.log", log)
        if m and not m.group(1).startswith("jcstress"):
            runs.append(dict(cls=m.group(1), method=m.group(2), log=log))
    def text(v):
        return v if isinstance(v, str) else (None if v is None else str(v))
    out.append(dict(id=f"F{n:02d}", key=f["key"], slug=f["slug"], cls=f["cls"], title=text(f.get("title")),
                    one_line=text(f.get("one_line")), structure=text(f.get("structure")), version=text(f.get("version")),
                    checks=f.get("checks"), hardware_reproduced=f.get("hardware_reproduced"),
                    evidence_short=text(f.get("evidence_short")), confidence=text(f.get("confidence")),
                    upstream=text(f.get("upstream")), known_upstream=f.get("known_upstream"),
                    models_disagree=f.get("models_disagree"), tests=f.get("tests", []), jcstress=f.get("jcstress", []),
                    litmus=f.get("litmus", []), logs=logs, runs=runs,
                    jdk=21 if f["slug"] in JDK21 else 17))
(H / "review" / "findings88.json").write_text(json.dumps(out, indent=1))
print(len(out), "findings;", sum(len(f["runs"]) for f in out), "runs;", sum(1 for f in out if not f["runs"]), "without a checker log")
for f in out:
    if not f["runs"]: print("  no run:", f["id"], f["key"], f["logs"])
