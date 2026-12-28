#!/usr/bin/env python3
"""Re-runs the demonstrating checker runs of the first-run findings against another Lincheck build.

Usage: python3 review/rerun.py <lincheck-libs-dir-name> <label> [finding-key ...]
Writes review/rerun-<label>.json (one record per run: original status, new status) and the logs under
review/rerun-<label>/<slug>/. Runs go through bin/hunt-run, i.e. they queue on the shared JVM slots.
"""
import json, os, re, subprocess, sys
from pathlib import Path
H = Path(__file__).resolve().parent.parent
libs, label, only = sys.argv[1], sys.argv[2], set(sys.argv[3:])
JVM_ARGS = {
    "agrona": "--add-opens java.base/jdk.internal.misc=ALL-UNNAMED -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote",
    "cats-effect": "-Dcats.effect.tracing.mode=none",
}
def status_of(path):
    if not path.exists():
        return "no log"
    m = re.findall(r"^HUNT_RESULT .*status=(\w+)", path.read_text(errors="replace"), re.M)
    return m[-1] if m else "no result"
findings = json.loads((H / "review" / "findings88.json").read_text())
out_path = H / "review" / f"rerun-{label}.json"
records = json.loads(out_path.read_text()) if out_path.exists() else []
done = {(r["key"], r["cls"], r["method"]) for r in records}
for f in findings:
    if only and f["key"] not in only:
        continue
    for run in f["runs"]:
        if (f["key"], run["cls"], run["method"]) in done:
            continue
        repo = H / "repos" / f["slug"]
        log_dir = H / "review" / f"rerun-{label}" / f["slug"]
        env = dict(os.environ, HUNT_LINCHECK_LIBS=libs, HUNT_LOG_DIR=str(log_dir))
        if f["jdk"] != 17:
            env["HUNT_JAVA_HOME"] = f"/usr/lib/jvm/java-{f['jdk']}-openjdk-amd64"
        if f["slug"] in JVM_ARGS:
            env["HUNT_JVM_ARGS"] = JVM_ARGS[f["slug"]]
        subprocess.run([str(H / "bin" / "hunt-run"), str(repo), run["cls"], run["method"], "240"], env=env,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        rec = dict(id=f["id"], key=f["key"], slug=f["slug"], cls=run["cls"], method=run["method"],
                   original=status_of(repo / "out" / "logs" / run["log"]),
                   now=status_of(log_dir / f"{run['cls']}.{run['method']}.log"))
        rec["same"] = rec["original"] == rec["now"]
        records.append(rec)
        out_path.write_text(json.dumps(records, indent=1))
        print(f"{rec['id']} {rec['key']} {run['cls']}.{run['method']}: {rec['original']} -> {rec['now']}", flush=True)
print("runs:", len(records), "changed:", sum(1 for r in records if not r["same"]))
