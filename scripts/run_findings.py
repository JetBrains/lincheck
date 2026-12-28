#!/usr/bin/env python3
"""Runs the reproducers of the confirmed findings and compares the outcome with the recorded one.

Usage (from the kit root, after ./setup.sh):
    python3 scripts/run_findings.py              # every finding (hours on a small machine)
    python3 scripts/run_findings.py F01 F17      # selected findings by id
    python3 scripts/run_findings.py --repo jctools

For each finding it fetches the library (coordinates of data/findings.json), compiles the repository's tests once,
and runs every demonstrating test method through bin/hunt-run. A reproducer is *expected to fail*: the Lincheck
failure report in repos/<slug>/out/logs/<Class>.<method>.log is the evidence. Exit code 0 means every run ended
with its recorded status.
"""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

H = Path(__file__).resolve().parent.parent


def status_of(path):
    if not path.exists():
        return "no log"
    found = re.findall(r"^HUNT_RESULT .*status=(\w+)", path.read_text(errors="replace"), re.M)
    return found[-1] if found else "no result"


def kit_paths(args):
    """Resolve kit-relative tool and repository paths in recorded arguments."""
    return re.sub(r"(?<![\w./])\./(?=(?:repos|tools)/)", lambda _: f"{H}/", args)


def main():
    args = sys.argv[1:]
    repo_filter = None
    if "--repo" in args:
        repo_filter = args[args.index("--repo") + 1]
        args = [a for a in args if a not in ("--repo", repo_filter)]
    findings = json.loads((H / "data" / "findings.json").read_text())
    selected = [f for f in findings if (not args or f["id"] in args) and (not repo_filter or f["slug"] == repo_filter)]
    prepared, mismatches, total = set(), 0, 0
    for f in selected:
        repo = H / "repos" / f["slug"]
        env = dict(os.environ)
        if f.get("jdk", 17) != 17:
            env["HUNT_JAVA_HOME"] = f"/usr/lib/jvm/java-{f['jdk']}-openjdk-amd64"
        if f.get("jvm_args"):
            env["HUNT_JVM_ARGS"] = kit_paths(f["jvm_args"])
        if f["slug"] not in prepared:
            prepared.add(f["slug"])
            if f.get("fetch"):
                for command in f["fetch"]:      # e.g. ["bin/hunt-fetch", "repos/x", "g:a:v"] or with HUNT_INTRANSITIVE
                    fetch_env = dict(env, **command.get("env", {}))
                    subprocess.run(command["argv"], cwd=H, env=fetch_env, check=False)
            if any((repo / src).exists() for src in ("java-src", "kotlin-src", "scala-src")):
                javac_env = dict(env)        # upstream sources copied into the repository -> lib/local-src.jar
                if f.get("javac_kotlinc_args"):
                    javac_env["HUNT_KOTLINC_ARGS"] = kit_paths(f["javac_kotlinc_args"])
                subprocess.run(["bin/hunt-javac", f"repos/{f['slug']}"], cwd=H, env=javac_env, check=False)
            compile_env = dict(env)
            if f.get("kotlinc_args"):
                compile_env["HUNT_KOTLINC_ARGS"] = kit_paths(f["kotlinc_args"])
            subprocess.run(["bin/hunt-compile", f"repos/{f['slug']}"], cwd=H, env=compile_env, check=False)
        if not f.get("repro"):
            print(f"{f['id']} {f['key']}: no checker reproducer ({f.get('repro_note', 'see the finding page')})")
            continue
        for run in f["repro"]:
            subprocess.run(["bin/hunt-run", f"repos/{f['slug']}", run["class"], run["method"], str(run.get("timeout", 300))],
                           cwd=H, env=env, stdout=subprocess.DEVNULL)
            got = status_of(repo / "out" / "logs" / f"{run['class']}.{run['method']}.log")
            ok = got == run["expect"]
            total += 1
            mismatches += 0 if ok else 1
            print(f"{f['id']} {f['key']} {run['class']}.{run['method']}: expected {run['expect']}, got {got}"
                  f"{'' if ok else '   <-- MISMATCH'}", flush=True)
    print(f"{total} runs, {mismatches} mismatches")
    sys.exit(1 if mismatches else 0)


if __name__ == "__main__":
    main()
