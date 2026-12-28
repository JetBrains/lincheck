#!/usr/bin/env python3
"""Runs every finding and every rejected candidate under Lincheck's classic model checker and records the result.

Usage (from the kit root, after ./setup.sh):
    python3 scripts/run_classic.py                 # everything; writes data/classic-checks.json
    python3 scripts/run_classic.py F01 F17         # selected findings (the record keeps the other entries)
    python3 scripts/run_classic.py --repo jctools  # one repository
    python3 scripts/run_classic.py --record-only   # rebuild data/classic-checks.json from the existing logs
A pass without arguments skips the runs that already have a PASS or FAIL log, so an interrupted pass resumes.

The classic checker (the managed strategy that has been part of Lincheck for years) explores interleavings of the
real threads on real memory. It is the reference that does not depend on the experimental checker: a finding of an
interleaving or a single-thread bug should fail under it, and a relaxed-memory finding should pass, since no
interleaving produces its outcome.

For each finding the script runs the `classic` method of every Lincheck test class of its reproducers (and of the
classic-only tests listed in EXTRA_CLASSES); for a rejected candidate, of the test classes that its verdict or its
notes name. Logs go to review/classic-<commit>-logs/<slug>/<Class>.classic.log. Every repository is fetched and
compiled once before its runs.
"""
import json
import os
import re
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

H = Path(__file__).resolve().parent.parent
TIMEOUT = 300

# Compiler flags some repositories need (libraries built with a newer Kotlin).
KOTLINC_ARGS = {"okio": "-Xskip-metadata-version-check"}

# Tests written for the classic check only, where the finding's own reproducers are plain JUnit tests.
EXTRA_CLASSES = {
    "ctrie-f3": ["FindingLNodeConditionalOpsClassicTest"],
    "ctrie-f4": ["FindingReplaceIdentityClassicTest"],
}


def lincheck_commit():
    path = H / "lincheck-libs" / "LINCHECK_COMMIT"
    return path.read_text().strip()[:8] if path.exists() else "unknown"


def test_classes(slug):
    """Class name (simple and qualified) -> {file, has_classic, lincheck}, with `classic` inherited from a base class."""
    classes, bases = {}, {}
    for path in sorted((H / "repos" / slug / "tests").rglob("*.kt")):
        text = path.read_text(errors="replace")
        package = re.search(r"^package\s+([\w.]+)", text, re.M)
        heads = list(re.finditer(r"^(?:(?:internal|open|abstract|private|public|data)\s+)*class\s+(\w+)([^{\n]*(?:\n[ \t]+[^{\n]*)?)", text, re.M))
        for i, head in enumerate(heads):
            body = text[head.start(): heads[i + 1].start() if i + 1 < len(heads) else len(text)]
            name = head.group(1)
            base = re.search(r":\s*(\w+)\s*\(", head.group(2))
            info = dict(file=str(path.relative_to(H)), name=name,
                        fq=(package.group(1) + "." if package else "") + name,
                        has_classic=bool(re.search(r"fun\s+classic\s*\(", body)),
                        lincheck=bool(re.search(r"@Operation|LincheckSettings|runConcurrentTest|checkOrFail|explore\(", body)))
            classes[name] = classes[info["fq"]] = info
            bases[name] = base.group(1) if base else None
    for name, info in list(classes.items()):
        base, seen = bases.get(info["name"]), set()
        while base and base not in seen and not info["has_classic"]:
            seen.add(base)
            if base in classes:
                info["has_classic"] = classes[base]["has_classic"]
                info["lincheck"] = info["lincheck"] or classes[base]["lincheck"]
            base = bases.get(base)
    return classes


def checks():
    """The items to check: findings, then rejected candidates, each with the test classes to run."""
    findings = json.loads((H / "data" / "findings.json").read_text())
    rejected = json.loads((H / "data" / "rejected-candidates.json").read_text())
    by_slug = {}
    items = []
    for f in findings:
        names = [e["class"] for e in f.get("repro") or []]
        names += [Path(t).stem for t in f.get("tests") or [] if t.endswith(".kt") and t != "Support.kt"]
        names += EXTRA_CLASSES.get(f["key"], [])
        items.append(dict(kind="finding", id=f["id"], key=f["key"], slug=f["slug"], cls=f.get("class"),
                          category=f.get("category"), names=names, jdk=f.get("jdk", 17), jvm_args=f.get("jvm_args"),
                          fetch=f.get("fetch")))
    unnamed = {}
    for r in rejected:
        names = []
        if not r.get("key"):        # most rejected candidates of the first run have no key of their own
            unnamed[r["slug"]] = unnamed.get(r["slug"], 0) + 1
            r = dict(r, key=f"{r['slug']}-rejected-{unnamed[r['slug']]}")
        verdicts = H / "repos" / r["slug"] / ("run2/verdicts.json" if (H / "repos" / r["slug"] / "run2").exists()
                                             and r["run"] == 2 and r["slug"] == "scala" else "verdicts.json")
        if r["run"] == 2 and verdicts.exists():
            scout_key = r["key"].rsplit("-", 1)[-1].upper()
            for v in json.loads(verdicts.read_text()).get("verdicts", []):
                if str(v.get("key", "")).upper() == scout_key:
                    names += [e["class"] for e in v.get("repro") or []]
                    names += [Path(t).stem for t in v.get("tests") or [] if str(t).endswith(".kt")]
            findings_json = H / "repos" / r["slug"] / "findings.json"
            if findings_json.exists():
                for c in json.loads(findings_json.read_text()).get("candidates", []):
                    if str(c.get("key", "")).upper() == scout_key and c.get("test"):
                        names.append(Path(c["test"]).stem)
        text = " ".join(str(r.get(k) or "") for k in ("what", "basis", "detail"))
        names += re.findall(r"\b([A-Z]\w*Test)\b", text)
        sibling = next((f for f in findings if f["slug"] == r["slug"]), {})     # same repository, same JVM setup
        items.append(dict(kind="rejected", id=r["key"], key=r["key"], slug=r["slug"], cls=None, category=None,
                          verdict=r["verdict"], names=names, jdk=sibling.get("jdk"), jvm_args=sibling.get("jvm_args"),
                          fetch=sibling.get("fetch")))
    for item in items:
        if item["slug"] not in by_slug:
            by_slug[item["slug"]] = test_classes(item["slug"]) if (H / "repos" / item["slug"] / "tests").exists() else {}
        known = by_slug[item["slug"]]
        runnable, seen = [], set()
        for name in item["names"]:
            info = known.get(name) or known.get(name.split(".")[-1])
            if info and info["has_classic"] and info["fq"] not in seen:
                seen.add(info["fq"])
                runnable.append(info)
        item["runnable"] = runnable
    return items


def repo_env(slug, jdk=None, jvm_args=None):
    env = dict(os.environ)
    repositories = {r["slug"]: r for r in json.loads((H / "data" / "repositories.json").read_text())}
    jdk = jdk or repositories.get(slug, {}).get("jdk", 17)
    if jdk != 17:
        env["HUNT_JAVA_HOME"] = f"/usr/lib/jvm/java-{jdk}-openjdk-amd64"
    if jvm_args:
        env["HUNT_JVM_ARGS"] = jvm_args
    return env


def up_to_date(repo):
    classes = list((repo / "out" / "classes").rglob("*.class")) if (repo / "out" / "classes").exists() else []
    if not classes or not (repo / "lib").exists() or not any((repo / "lib").iterdir()):
        return False
    built = max(c.stat().st_mtime for c in classes)
    sources = [p for d in ("tests", "java-src") if (repo / d).exists() for p in (repo / d).rglob("*") if p.is_file()]
    return all(p.stat().st_mtime <= built for p in sources)


def prepare(slug, item):
    repo = H / "repos" / slug
    env = repo_env(slug, item.get("jdk"))
    if up_to_date(repo):
        return True, ""
    if not (repo / "lib").exists() or not any((repo / "lib").iterdir()):
        if item.get("fetch"):
            for command in item["fetch"]:
                subprocess.run(command["argv"], cwd=H, env=dict(env, **command.get("env", {})), check=False,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        elif (repo / "coordinates.txt").exists():
            coords = (repo / "coordinates.txt").read_text().split()
            subprocess.run(["bin/hunt-fetch", f"repos/{slug}"] + coords, cwd=H, env=env, check=False,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if (repo / "java-src").exists():
        subprocess.run(["bin/hunt-javac", f"repos/{slug}"], cwd=H, env=env, check=False,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if slug in KOTLINC_ARGS:
        env["HUNT_KOTLINC_ARGS"] = KOTLINC_ARGS[slug]
    result = subprocess.run(["bin/hunt-compile", f"repos/{slug}"], cwd=H, env=env, capture_output=True, text=True)
    return result.returncode == 0, (result.stdout + result.stderr)[-2000:]


def status_of(path):
    if not path.exists():
        return None, None
    text = path.read_text(errors="replace")
    found = re.findall(r"^HUNT_RESULT .*status=(\w+)(?: millis=(\d+))?", text, re.M)
    return (found[-1][0], int(found[-1][1]) if found[-1][1] else None) if found else (None, None)


def main():
    args = sys.argv[1:]
    record_only = "--record-only" in args
    args = [a for a in args if a != "--record-only"]
    repo_filter = None
    if "--repo" in args:
        repo_filter = args[args.index("--repo") + 1]
        args = [a for a in args if a not in ("--repo", repo_filter)]
    commit = lincheck_commit()
    log_root = H / "review" / f"classic-{commit}-logs"
    items = checks()
    selected = [i for i in items if (not args or i["id"] in args or i["key"] in args)
                and (not repo_filter or i["slug"] == repo_filter)]
    if not record_only:
        runs = {}
        for item in selected:
            for info in item["runnable"]:
                done, _ = status_of(log_root / item["slug"] / f"{info['fq']}.classic.log")
                if done in ("PASS", "FAIL") and not args:    # resume: keep the finished runs of an interrupted pass
                    continue
                runs.setdefault((item["slug"], info["fq"]), item)
        slugs = sorted({slug for slug, _ in runs})
        print(f"{len(runs)} classic runs in {len(slugs)} repositories", flush=True)

        def prepare_one(slug):
            item = next(i for (s, _), i in runs.items() if s == slug)
            ok, out = prepare(slug, item)
            print(f"prepared {slug}: {'ok' if ok else 'COMPILE FAILED'}", flush=True)
            if not ok:
                (log_root / slug).mkdir(parents=True, exist_ok=True)
                (log_root / slug / "compile.log").write_text(out)
            return slug, ok

        with ThreadPoolExecutor(6) as pool:
            compiled = dict(pool.map(prepare_one, slugs))

        def run_one(key):
            slug, fq = key
            item = runs[key]
            if not compiled.get(slug):
                return key, "NOT-COMPILED"
            env = repo_env(slug, item.get("jdk"), item.get("jvm_args"))
            env["HUNT_LOG_DIR"] = str(log_root / slug)
            env.setdefault("HUNT_SLOTS", "6")
            out = subprocess.run(["bin/hunt-run", f"repos/{slug}", fq, "classic", str(TIMEOUT)], cwd=H, env=env,
                                 capture_output=True, text=True)
            line = (out.stdout.strip().splitlines() or ["?"])[-1]
            print(f"{slug} {fq}: {line}", flush=True)
            return key, line

        with ThreadPoolExecutor(6) as pool:
            list(pool.map(run_one, sorted(runs)))
    record(items, log_root, commit)


def record(items, log_root, commit):
    out_path = H / "data" / "classic-checks.json"
    entries = []
    for item in items:
        tests = []
        for info in item["runnable"]:
            log = log_root / item["slug"] / f"{info['fq']}.classic.log"
            status, millis = status_of(log)
            tests.append(dict(cls=info["fq"], file=info["file"], status=status or "NOT-RUN", millis=millis,
                              log=str(log.relative_to(H)) if log.exists() else None))
        statuses = [t["status"] for t in tests]
        overall = ("FAIL" if "FAIL" in statuses else "PASS" if statuses and all(s == "PASS" for s in statuses)
                   else statuses[0] if statuses else "NO-LINCHECK-TEST")
        entry = dict(kind=item["kind"], id=item["id"], key=item["key"], slug=item["slug"], status=overall, tests=tests)
        if item["kind"] == "finding":
            entry["expected"] = "PASS" if (item["cls"] or "").startswith("BUG-JMM") else "FAIL"
        else:
            entry["verdict"] = item["verdict"]
        entries.append(entry)
    notes_path = H / "review" / "classic-notes.json"     # the lead's explanation of the unexpected results
    notes = json.loads(notes_path.read_text()) if notes_path.exists() else {}
    for entry in entries:
        if entry["key"] in notes:
            entry["note"] = notes[entry["key"]]
    out_path.write_text(json.dumps(dict(lincheck=commit, timeout_seconds=TIMEOUT, checks=entries), indent=1,
                                    ensure_ascii=True) + "\n")
    findings = [e for e in entries if e["kind"] == "finding"]
    agree = sum(1 for e in findings if e["status"] == e["expected"])
    print(f"recorded {len(entries)} checks in {out_path.relative_to(H)}: findings {agree} of {len(findings)} as expected")


if __name__ == "__main__":
    main()
