"""Counts, per candidate repo, the files that use lock-free idioms (GitHub code search, default branch).

cas:     files mentioning compareAndSet
lazyset: files mentioning lazySet, the most common relaxed-ordering write
The counts feed the selection table of the report; they are a rough density signal, not a proof.
"""
import json, subprocess, sys, time

ROOT = "/work"
stars = json.load(open(f"{ROOT}/hunt/selection/stars.json"))
out_path = f"{ROOT}/hunt/selection/density.json"
try:
    out = json.load(open(out_path))
except Exception:
    out = {}

QUERIES = {
    "cas": "compareAndSet",
    "lazyset": "lazySet",
}

def search(q):
    for attempt in range(6):
        p = subprocess.run(["gh", "api", "-X", "GET", "search/code", "-f", f"q={q}", "--jq", ".total_count"],
                           capture_output=True, text=True, cwd=ROOT)
        if p.returncode == 0 and p.stdout.strip().isdigit():
            return int(p.stdout.strip())
        time.sleep(20 + 20 * attempt)  # secondary rate limit: back off
    return None

repos = [r for r, v in stars.items()
         if (v.get("primaryLanguage") or {}).get("name") in ("Java", "Kotlin", "Scala", "HTML")]
repos.sort(key=lambda r: -stars[r]["stargazerCount"])
for repo in repos:
    entry = out.setdefault(repo, {})
    for key, q in QUERIES.items():
        if entry.get(key) is not None:
            continue
        entry[key] = search(f"{q} repo:{repo}")
        json.dump(out, open(out_path, "w"), indent=1)
        time.sleep(6.5)
    print(repo, entry, flush=True)
