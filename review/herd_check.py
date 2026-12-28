#!/usr/bin/env python3
"""Re-runs every litmus file referenced by a finding with herd7 (JAM21 for *.java.litmus, the Arm model otherwise)
and records the observations in review/herd-check.json. Free: no JVM involved."""
import json, re, subprocess
from pathlib import Path
H = Path(__file__).resolve().parent.parent
findings = json.loads((H / "data" / "findings.json").read_text())
out = []
for f in findings:
    for name in f.get("litmus", []):
        path = H / "repos" / f["slug"] / "herd" / name
        if not path.exists():
            out.append(dict(id=f["id"], key=f["key"], file=name, model=None, observation="file missing")); continue
        if name.endswith(".ppc-litmus"):
            cmd = ["herd7", "-model", "ppc.cat", str(path)]; model = "POWER (ppc.cat)"
            env = {"HERDLIB": str(H / "herd/herdtools7-7.58/herd/libdir")}
            r = subprocess.run(cmd, capture_output=True, text=True, env={**__import__("os").environ, **env})
            text = r.stdout
        else:
            model = "JAM21" if name.endswith(".java.litmus") else "Arm (aarch64.cat)"
            r = subprocess.run([str(H / "bin" / "hunt-herd"), str(path)], capture_output=True, text=True)
            text = r.stdout
        m = re.search(r"^Observation \S+ (\w+)", text, re.M)
        out.append(dict(id=f["id"], key=f["key"], cls=f["class"], file=name, model=model,
                        observation=m.group(1) if m else "no observation"))
(H / "review" / "herd-check.json").write_text(json.dumps(out, indent=1))
by = {}
for o in out:
    by.setdefault((o["id"], o["key"], o.get("cls")), []).append(f"{o['file']}={o['observation']}")
for k, v in by.items():
    print(k[0], k[1], k[2], "|", "; ".join(v))
print(len(out), "litmus runs")
