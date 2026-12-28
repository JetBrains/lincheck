#!/usr/bin/env python3
"""Builds data/repositories.json: the exact list of tested repositories with artifact versions and source commits.

For every repository of both runs it takes the coordinates that were really fetched
(repos/<slug>/coordinates.txt, falling back to the planned ones) and resolves the release tag of the first
coordinate's version to a commit with `git ls-remote --tags` (no clone).

Usage (from the kit root): python3 selection/resolve_commits.py [slug ...]
"""
import importlib.util
import json
import re
import subprocess
import sys
from pathlib import Path

H = Path(__file__).resolve().parent.parent


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def tags_of(repo):
    out = subprocess.run(["git", "ls-remote", "--tags", f"https://github.com/{repo}.git"],
                         capture_output=True, text=True, timeout=180)
    tags = {}
    for line in out.stdout.splitlines():
        sha, ref = line.split("\t")
        name = ref[len("refs/tags/"):]
        if name.endswith("^{}"):          # peeled annotated tag: the commit it points to
            tags[name[:-3]] = sha
        else:
            tags.setdefault(name, sha)
    return tags


# Releases whose tag does not contain the artifact version.
TAG_OVERRIDES = {"protobuf": "v36.2"}   # protobuf-java 4.36.2 is release 36.2 of the protobuf repository

SUFFIXES = ["-jre", "-android", ".Final", ".RELEASE", "-hadoop3", ".GA"]


def find_tag(tags, version, artifact):
    bases = [version]
    for suffix in SUFFIXES:
        if version.endswith(suffix):
            bases.append(version[: -len(suffix)])
    best = None
    for base in bases:
        underscored = base.replace(".", "_")
        for name in tags:
            for candidate in (base, underscored):
                if name == candidate or (name.endswith(candidate) and not name[-len(candidate) - 1].isdigit()
                                         and name[-len(candidate) - 1] != "."):
                    prefix = name[: -len(candidate)]
                    # prefer short, conventional prefixes; an artifact-specific prefix must match the artifact
                    score = len(prefix)
                    if prefix and prefix.rstrip("-_/v.") and prefix.rstrip("-_/v.").lower() not in (
                            artifact.lower(), "release", "rel", "releases", "r", "jdk", "version", "tag", "rel/release"):
                        if artifact.lower() not in prefix.lower() and prefix.rstrip("-_/v.").lower() not in artifact.lower():
                            score += 100
                    if best is None or score < best[0]:
                        best = (score, name)
        if best:
            break
    return best[1] if best else None


def main():
    only = set(sys.argv[1:])
    stars1 = json.loads((H / "selection" / "stars.json").read_text())
    stars_by_repo = {}
    if isinstance(stars1, list):
        for entry in stars1:
            stars_by_repo[(entry.get("repo") or entry.get("full_name") or "").lower()] = entry.get("stars")
    elif isinstance(stars1, dict):
        for key, value in stars1.items():
            stars_by_repo[key.lower()] = (value.get("stars") or value.get("stargazerCount")) if isinstance(value, dict) else value
    run1 = [dict(slug="jctools", repo="JCTools/JCTools", coords=["org.jctools:jctools-core:4.0.7"], jdk=17)]
    run1 += load(H / "selection" / "repos.py", "repos").REPOS
    run2_path = H / "selection" / "repos_run2.py"
    run2 = load(run2_path, "repos_run2").REPOS if run2_path.exists() else []
    out_path = H / "data" / "repositories.json"
    out_path.parent.mkdir(exist_ok=True)
    previous = {r["slug"]: r for r in json.loads(out_path.read_text())} if out_path.exists() else {}
    result = []
    for run, entries in ((1, run1), (2, run2)):
        for e in entries:
            slug = e["slug"]
            coords_file = H / "repos" / slug / "coordinates.txt"
            coords = [c for c in coords_file.read_text().split() if c.count(":") >= 2] if coords_file.exists() else []
            planned = e.get("resolved") or e.get("coords") or []
            record = dict(slug=slug, run=run, repo=e.get("full_name") or e["repo"],
                          stars=e.get("stars") or stars_by_repo.get(e["repo"].lower()),
                          artifacts=coords or planned, artifacts_source="fetched" if coords else "planned",
                          jdk=e.get("jdk", 17), tag=None, commit=None)
            old = previous.get(slug)
            if old and old.get("artifacts") == record["artifacts"] and old.get("commit") and (not only or slug not in only):
                record.update(tag=old["tag"], commit=old["commit"], primary_artifact=old.get("primary_artifact"))
            elif (not only or slug in only) and record["artifacts"]:
                # The release to look up: the first fetched coordinate that was planned for this repository
                # (extra dependencies fetched by hand sort before it alphabetically).
                planned_ga = {":".join(c.split(":")[:2]) for c in planned}
                primary = next((c for c in record["artifacts"] if ":".join(c.split(":")[:2]) in planned_ga),
                               record["artifacts"][0])
                group, artifact, version = primary.split(":")[:3]
                record["primary_artifact"] = primary
                try:
                    tags = tags_of(record["repo"])
                    tag = TAG_OVERRIDES.get(slug) or find_tag(tags, version, artifact)
                    if tag:
                        record.update(tag=tag, commit=tags[tag])
                except Exception as error:  # noqa: BLE001
                    record["tag_error"] = str(error)[:200]
            if slug == "jdk" and (not only or slug in only):
                version = subprocess.run(["/usr/lib/jvm/java-17-openjdk-amd64/bin/java", "-version"],
                                         capture_output=True, text=True).stderr.strip().splitlines()
                record["artifacts"] = ["the JDK the tests ran on: " + (version[1] if len(version) > 1 else "OpenJDK 17")]
            result.append(record)
            print(f"{run} {slug:22} {str(record['tag']):28} {str(record['commit'])[:12]}  {' '.join(record['artifacts'])[:90]}",
                  flush=True)
            out_path.write_text(json.dumps(result, indent=1))
    missing = [r["slug"] for r in result if not r["commit"]]
    print(f"\n{len(result)} repositories; no commit resolved for {len(missing)}: {' '.join(missing)}")


if __name__ == "__main__":
    main()
