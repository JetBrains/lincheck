"""Writes the per-repository briefs of the third run (selection/prompts-run3/<slug>.md)."""
import json, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from repos_run3 import H

TEMPLATE = """# Brief: {repo} (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/{slug}/`. Work only inside that directory.

## Your repository
- GitHub: {repo} — rank {rank} of the run, {stars} stars on 2026-12-12, primary language {language}
- Description: {description}
- Default branch `{branch}`, pinned commit `{commit}`
- Directory: `./repos/{slug}/`
- Where the code is: {artifacts}
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

{hints}
"""

def main():
    d = json.load(open(HERE / "top100.json"))
    out = HERE.parent / "prompts-run3"; out.mkdir(exist_ok=True)
    rows = []
    for i, r in enumerate(d["picked"], 1):
        if r["done"]:
            continue
        slug, artifacts, hints = H[r["repo"]]
        art = ("not published as a library: upstream sources at the pinned commit (`GUIDE-RUN3.md` §3)"
               if artifacts == "upstream" else f"{artifacts} — check the newest release; fall back to upstream sources for unpublished modules")
        (out / f"{slug}.md").write_text(TEMPLATE.format(
            repo=r["full_name"], rank=i, stars=r["stars"], language=r["language"], description=r["description"] or "-",
            branch=r["default_branch"], commit=r["commit"], slug=slug, artifacts=art, hints=hints))
        rows.append(dict(order=i, slug=slug, repo=r["full_name"]))
    json.dump(rows, open(HERE / "queue.json", "w"), indent=1)
    print(len(rows), "briefs written")

main()
