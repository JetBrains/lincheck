"""Writes the per-repository briefs of the second run (selection/prompts-run2/<slug>.md) from repos_run2.py."""
from pathlib import Path
from repos_run2 import REPOS

HERE = Path(__file__).resolve().parent
TEMPLATE = """# Brief: {repo} (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/{slug}/`. Work only inside that directory.

## Your repository
- GitHub: {repo} ({stars} stars on 2026-12-08)
- Directory: `./repos/{slug}/`
- Artifacts: {coords}
- First command: `cd . && {prefix}bin/hunt-fetch repos/{slug} {coords}`
- JDK {jdk}{jdk_note}

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

{hints}
"""

for r in REPOS:
    jdk = r.get("jdk", 17)
    text = TEMPLATE.format(
        repo=r["repo"], slug=r["slug"], stars=r["stars"], coords=" ".join(r["coords"]), jdk=jdk,
        prefix="HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 " if jdk == 21 else "",
        jdk_note=" — prefix every script call with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`." if jdk == 21
        else " (the default); switch to JDK 21 only if the class files need it.",
        hints=r["hints"])
    (HERE / "prompts-run2" / f"{r['slug']}.md").write_text(text)
print(len(REPOS), "briefs written")
