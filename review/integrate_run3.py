#!/usr/bin/env python3
"""Merges the verified results of the third run into data/, site/content/explanations/ and stories/.

The third run took the 100 most-starred GitHub repositories with JVM code (selection/run3/top100.json); 13 of them
had been tested in the first two runs and keep their results, the other 87 (selection/run3/queue.json) were tested
anew. For each of the 87 it reads the testing agent's repos/<slug>/findings.json, the verifier's
repos/<slug>/verdicts.json and the lead's decisions (review/lead_run3.json, keyed "<slug>-<key>"), and writes:
  - data/findings.json: the first two runs' records unchanged, then one record per confirmed third-run finding
    (verdict REAL-BUG), with an id from review/run3_ids.json (assigned once, F174 onwards, never reused);
  - data/rejected-candidates.json: the first two runs' records, then every other third-run verdict;
  - data/repositories.json: the first two runs' records (each of the 13 reused ones gets its top-100 rank), then one
    record per third-run repository with a summary of its inventory of concurrent code;
  - site/content/explanations/<id>.md and stories/<id>.json, copied from repos/<slug>/explanations/<key>.md and
    repos/<slug>/stories/<key>.json;
  - repos/<slug>/logs/ and repos/<slug>/verify-logs/: the logs of out/logs and out/verify-logs (out/ is not committed);
  - review/toolgaps_run3.json: every tool gap the agents reported, with the verifier's verdict;
  - data/lincheck-issues.json: the catalogue with the third run's new defects and updates (review/lincheck-issues-run3.json).

A verifier can fold a candidate into another one with the same cause and fix: `"merge_into": "F1"` on the verdict,
a top-level `"merged": [{"key", "into"}]` list, or `"merged": ["F2"]` on the surviving verdict. A folded candidate
is neither a finding nor a rejected candidate; the finding lists it under `merged_keys`.

Usage (from the kit root): python3 review/integrate_run3.py [--dry-run]
"""
import importlib.util
import json
import re
import shlex
import shutil
import sys
from collections import Counter
from pathlib import Path

H = Path(__file__).resolve().parent.parent
FIRST_ID = 174
DRY = "--dry-run" in sys.argv      # report what would be written, write nothing


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


run2 = load(H / "review" / "integrate_run2.py", "integrate_run2")
read, norm_key, copy_logs, known = run2.read, run2.norm_key, run2.copy_logs, run2.known
file_names, herd_names, log_names, first_sentence = run2.file_names, run2.herd_names, run2.log_names, run2.first_sentence
CATEGORY_OF_CLASS, CATEGORY_RANK, VERDICT_BASIS = run2.CATEGORY_OF_CLASS, run2.CATEGORY_RANK, run2.VERDICT_BASIS
SCOUT_FINAL = {"BY-DESIGN": "BY-DESIGN", "LINCHECK-FALSE-POSITIVE": "LINCHECK-FALSE-POSITIVE",
               "JMM-SPEC-ONLY": "SPEC-ONLY", "SPEC-ONLY": "SPEC-ONLY", "WRONG-TEST": "WRONG-TEST"}


def merges(verdicts_json, lead, slug):
    """{folded key: surviving key} from the three ways a verifier records a merge, plus the lead's."""
    result = {}
    for entry in verdicts_json.get("merged", []) or []:
        if isinstance(entry, dict) and entry.get("key") and entry.get("into"):
            result[norm_key(entry["key"])] = norm_key(entry["into"])
    for v in verdicts_json.get("verdicts", []):
        if v.get("merge_into"):
            result[norm_key(v["key"])] = norm_key(v["merge_into"])
        for folded in v.get("merged", []) or []:
            if isinstance(folded, str):
                result[norm_key(folded)] = norm_key(v["key"])
    for full_key, decision in lead.items():
        if full_key.startswith(slug + "-") and decision.get("merge_into"):
            result[norm_key(full_key[len(slug) + 1:])] = norm_key(decision["merge_into"])
    return result


def fetch_commands(repo_dir):
    """The bin/hunt-fetch calls of fetch-commands.txt, and whether the file also has steps that must be done by hand.

    Third-run agents also recorded the other steps that produced lib/ (a sparse clone, a release jar that was
    unpacked); scripts/run_findings.py repeats only the hunt-fetch calls.
    """
    fetch_file = repo_dir / "fetch-commands.txt"
    fetch, manual = [], False
    if fetch_file.exists():
        for line in fetch_file.read_text().splitlines():
            line = line.split("   #", 1)[0].strip()
            if not line or line.startswith("#"):
                continue
            try:
                words = shlex.split(line, comments=True)
            except ValueError:
                manual = True
                continue
            env = {}
            while words and re.match(r"^[A-Z_][A-Z0-9_]*=", words[0]):
                name, _, value = words.pop(0).partition("=")
                env[name] = value
            if words and words[0] == "bin/hunt-fetch":
                fetch.append(dict(argv=words, env=env))
            else:
                manual = True
    return fetch, manual


def inventory_summary(scout):
    inventory = scout.get("inventory") or []
    structures = scout.get("structures") or []
    tested = sum(1 for entry in inventory if isinstance(entry, dict) and str(entry.get("tested") or "").strip()
                 and not re.match(r"(?i)\s*(no|not|-|n/a|none)\b", str(entry.get("tested"))))
    kinds = Counter(str(entry.get("kind") or "other").strip().lower() for entry in inventory if isinstance(entry, dict))
    return dict(inventory_size=len(inventory), inventory_tested=tested, structures_tested=len(structures),
                inventory_kinds=dict(kinds.most_common()))


def merge_issues():
    """data/lincheck-issues.json: L01-L37 with the third run's updates, then the new entries of the third run.

    The entries and updates come from review/lincheck-issues-run3.json; an update is applied only once, so the script
    can run again.
    """
    path = H / "data" / "lincheck-issues.json"
    catalogue = read(H / "review" / "lincheck-issues-run3.json", {"new": [], "updates": []})
    new_ids = {entry["id"] for entry in catalogue["new"]}
    issues = [issue for issue in read(path, []) if issue["id"] not in new_ids]
    by_id = {issue["id"]: issue for issue in issues}
    for update in catalogue["updates"]:
        issue = by_id[update["id"]]
        if update.get("seen_in_add") and update["seen_in_add"] not in issue["seen_in"]:
            issue["seen_in"] = f"{issue['seen_in']}; {update['seen_in_add']}"
        if update.get("status_note_add") and update["status_note_add"] not in (issue.get("status_note") or ""):
            issue["status_note"] = (f"{issue['status_note']}; third run: " if issue.get("status_note") else
                                    "third run: ") + update["status_note_add"]
    issues += [dict(entry) for entry in catalogue["new"]]
    if not DRY:
        path.write_text(json.dumps(issues, indent=1, ensure_ascii=False) + "\n")
    return len(catalogue["new"]), len(catalogue["updates"])


def main():
    queue = read(H / "selection" / "run3" / "queue.json", [])
    top = read(H / "selection" / "run3" / "top100.json", {})
    by_repo = {p["repo"]: p for p in top.get("picked", [])}
    findings = [f for f in read(H / "data" / "findings.json", []) if f["run"] in (1, 2)]
    rejected = [r for r in read(H / "data" / "rejected-candidates.json", []) if r["run"] in (1, 2)]
    repositories = [r for r in read(H / "data" / "repositories.json", []) if r["run"] in (1, 2)]
    reused = {p["done"]: p for p in top.get("picked", []) if p.get("done")}
    for record in repositories:
        if record["slug"] in reused:
            record["top100_rank"] = reused[record["slug"]]["rank"]
    lead = read(H / "review" / "lead_run3.json", {})
    ids_path = H / "review" / "run3_ids.json"
    ids = read(ids_path, {})
    confirmed, others, toolgaps, new_repositories = [], [], [], []
    for meta in queue:
        slug = meta["slug"]
        picked = by_repo.get(meta["repo"], {})
        repo_dir = H / "repos" / slug
        scout = read(repo_dir / "findings.json", None)
        record_repo = dict(slug=slug, run=3, repo=meta["repo"], stars=picked.get("stars"),
                           top100_rank=picked.get("rank"), language=picked.get("language"))
        if scout is None:
            record_repo.update(artifacts=[], artifacts_source=None, jdk=None, tag=None, commit=picked.get("commit"),
                               primary_artifact=None, inventory_size=0, inventory_tested=0, structures_tested=0,
                               inventory_kinds={}, note="no testable JVM code (RESULT.md)")
            new_repositories.append(record_repo)
            continue
        artifacts = scout.get("artifacts") or []
        record_repo.update(artifacts=artifacts, artifacts_source=scout.get("source"), jdk=scout.get("jdk", 17),
                           tag=None, commit=scout.get("commit") or picked.get("commit"),
                           primary_artifact=artifacts[0] if artifacts else None, **inventory_summary(scout))
        if not DRY:
            copy_logs(repo_dir)
        verdicts_json = read(repo_dir / "verdicts.json", {})
        candidates = {norm_key(c["key"]): c for c in scout.get("candidates", [])}
        verdicts = {norm_key(v["key"]): v for v in verdicts_json.get("verdicts", [])}
        folded = merges(verdicts_json, lead, slug)
        fetch, fetch_manual = fetch_commands(repo_dir)
        record_repo["fetch_manual"] = fetch_manual
        for gap in scout.get("tool_gaps", []) or []:
            toolgaps.append(dict(slug=slug, source="scout", **(gap if isinstance(gap, dict) else {"title": gap})))
        for gap in verdicts_json.get("tool_gaps", []) or []:
            toolgaps.append(dict(slug=slug, source="verifier", **(gap if isinstance(gap, dict) else {"title": gap})))
        survivors = {}
        for key in sorted(set(candidates) | set(verdicts), key=lambda k: (len(k), k)):
            candidate = candidates.get(key, {})
            verdict = dict(verdicts.get(key, {}))
            full_key = f"{slug}-{key.lower()}"
            verdict.update({k: v for k, v in lead.get(full_key, {}).items() if k != "merge_into"})
            if key in folded:
                continue
            final = verdict.get("verdict") or SCOUT_FINAL.get(candidate.get("class", ""), "UNVERIFIED")
            base = dict(slug=slug, key=full_key, scout_key=key, candidate=candidate, verdict=verdict, final=final,
                        repo_dir=repo_dir, meta=meta, scout=scout, fetch=fetch, record_repo=record_repo,
                        merged_keys=[f"{slug}-{k.lower()}" for k, into in folded.items() if into == key])
            survivors[key] = base
            (confirmed if final == "REAL-BUG" else others).append(base)
        for key, into in folded.items():
            if into not in survivors:
                print(f"warning: {slug}: {key} is merged into {into}, which is not a surviving candidate")
        record_repo["candidates"] = len(survivors)
        record_repo["confirmed"] = sum(1 for item in survivors.values() if item["final"] == "REAL-BUG")
        new_repositories.append(record_repo)
    # Ids: assigned once, in category order, then repository and key; never reused.
    next_id = max([int(v[1:]) for v in ids.values()] + [FIRST_ID - 1]) + 1
    for item in sorted(confirmed, key=lambda i: (CATEGORY_RANK.get(i["verdict"].get("category") or CATEGORY_OF_CLASS.get(
            i["verdict"].get("class") or i["candidate"].get("class"), "interleaving"), 9), i["slug"],
            len(i["scout_key"]), i["scout_key"])):
        if item["key"] not in ids:
            ids[item["key"]] = f"F{next_id}"
            next_id += 1
    if not DRY:
        ids_path.write_text(json.dumps(ids, indent=1) + "\n")
    new_findings = []
    for item in confirmed:
        c, v, slug = item["candidate"], item["verdict"], item["slug"]
        fid = ids[item["key"]]
        cls = v.get("class") or c.get("class")
        category = v.get("category") or CATEGORY_OF_CLASS.get(cls)
        artifacts = item["scout"].get("artifacts") or []
        checkers = dict(c.get("checkers") or {})
        checkers.update(v.get("checkers") or {})
        record = dict(
            id=fid, run=3, key=item["key"], slug=slug, repo=item["meta"]["repo"], artifacts=artifacts,
            structure=v.get("structure") or c.get("structure"), title=v.get("title") or c.get("title"),
            one_line=first_sentence(v.get("summary") or c.get("explanation")), **{"class": cls},
            verdict="REAL-BUG", verdict_basis=v.get("verdict_basis") or VERDICT_BASIS.get(cls),
            evidence=v.get("evidence") or c.get("herd"), checkers=checkers,
            hardware_reproduced=bool(v.get("hardware_reproduced", category == "relaxed-x86")),
            known_upstream=v.get("known_upstream", known(v.get("upstream"))),
            upstream=v.get("upstream") or c.get("upstream"),
            confidence=v.get("confidence") or c.get("confidence"), lincheck_issues=v.get("lincheck_issues") or [],
            second_opinion=dict(verdict="REAL-BUG", agrees=True, note=v.get("summary"), concerns=v.get("notes"),
                                contract=v.get("contract") or c.get("contract")),
            category=category, severity=v.get("severity"), severity_reason=v.get("severity_reason"),
            arm_condition=v.get("arm_condition"),
            tests=file_names(v.get("tests") or ([c["test"]] if c.get("test") else [])),
            repro=v.get("repro") or [], repro_note=v.get("repro_note"), logs=log_names(v.get("logs")),
            litmus=herd_names(v.get("litmus")), jcstress=file_names(v.get("jcstress")),
            jcstress_tests=[Path(j).stem for j in v.get("jcstress") or []], fetch=item["fetch"],
            jdk=v.get("jdk") or item["scout"].get("jdk", 17), jvm_args=v.get("jvm_args"),
            kotlinc_args=item["scout"].get("kotlinc_args"), javac_kotlinc_args=item["scout"].get("javac_kotlinc_args"),
            lead_decision=v.get("lead_decision"), lincheck_fixes=[],
            version=", ".join(artifacts) or f"{item['meta']['repo']}@{(item['record_repo'].get('commit') or '')[:10]}")
        for optional in ("attribution", "models_disagree"):
            if v.get(optional):
                record[optional] = v[optional]
        if item["merged_keys"]:
            record["merged_keys"] = item["merged_keys"]
        if v.get("verdict_basis"):
            record["verdict_basis_own"] = True      # the lead's own basis replaces the class's standard text
        new_findings.append(record)
        for source, target in ((item["repo_dir"] / "explanations" / f"{item['scout_key'].lower()}.md",
                                H / "site" / "content" / "explanations" / f"{fid}.md"),
                               (item["repo_dir"] / "stories" / f"{item['scout_key'].lower()}.json",
                                H / "stories" / f"{fid}.json")):
            alternatives = [source, source.with_name(source.name.replace(item["scout_key"].lower(), item["scout_key"]))]
            found = next((s for s in alternatives if s.exists()), None)
            if found is None:
                print(f"warning: {fid} ({item['key']}): {source.relative_to(H)} missing")
                continue
            if DRY:
                continue
            if target.suffix == ".json":
                story = json.loads(found.read_text())
                story["finding"] = fid
                target.write_text(json.dumps(story, indent=1, ensure_ascii=False) + "\n")
            else:
                shutil.copy(found, target)
    new_findings.sort(key=lambda f: int(f["id"][1:]))
    new_rejected = []
    for item in others:
        c, v = item["candidate"], item["verdict"]
        new_rejected.append(dict(
            run=3, slug=item["slug"], key=item["key"], structure=v.get("structure") or c.get("structure"),
            what=v.get("title") or c.get("title"), verdict=item["final"], fp_kind=v.get("fp_kind"),
            basis=v.get("summary") or c.get("explanation"), detail=v.get("notes"),
            lincheck_issues=v.get("lincheck_issues") or [], withdrawn_id=None, lincheck_fixes=[]))
    added, updated = merge_issues()
    print(f"third run: {len(new_repositories)} repositories, {len(new_findings)} confirmed findings, "
          f"{len(new_rejected)} other verdicts, {len(toolgaps)} tool-gap entries; "
          f"Lincheck defects: {added} new, {updated} updated")
    if DRY:
        return
    (H / "data" / "findings.json").write_text(json.dumps(findings + new_findings, indent=1) + "\n")
    (H / "data" / "rejected-candidates.json").write_text(json.dumps(rejected + new_rejected, indent=1) + "\n")
    (H / "data" / "repositories.json").write_text(json.dumps(repositories + new_repositories, indent=1) + "\n")
    (H / "review" / "toolgaps_run3.json").write_text(json.dumps(toolgaps, indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
