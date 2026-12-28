#!/usr/bin/env python3
"""Merges the verified results of the second run into data/, site/content/explanations/ and stories/.

For every second-run repository (selection/repos_run2.py) it reads the testing agent's repos/<slug>/findings.json,
the verifier's repos/<slug>/verdicts.json and the lead's decisions (review/lead_run2.json, keyed "<slug>-<key>"),
and writes:
  - data/findings.json: the first run's records unchanged, then one record per confirmed second-run finding
    (verdict REAL-BUG), with an id from review/run2_ids.json (assigned once, F90 onwards, never reused);
    a first-run repository with repos/<slug>/run2/verdicts.json contributes the findings the second run made in it;
  - data/rejected-candidates.json: the first run's records, then every other second-run verdict;
  - site/content/explanations/<id>.md and stories/<id>.json, copied from repos/<slug>/explanations/<key>.md and
    repos/<slug>/stories/<key>.json;
  - repos/<slug>/logs/ and repos/<slug>/verify-logs/: the logs of out/logs and out/verify-logs (out/ is not committed).

Usage (from the kit root): python3 review/integrate_run2.py
"""
import importlib.util
import json
import re
import shutil
from pathlib import Path

H = Path(__file__).resolve().parent.parent
CATEGORY_OF_CLASS = {"BUG-JMM-SB": "relaxed-x86", "BUG-JMM-WEAK": "relaxed-arm", "BUG-SC": "interleaving",
                     "BUG-SINGLE-THREAD": "single-thread"}
CATEGORY_RANK = {"relaxed-x86": 0, "relaxed-arm": 1, "interleaving": 2, "single-thread": 3}
VERDICT_BASIS = {
    "BUG-JMM-SB": "Store buffering between the library's own accesses; reproduced on x86-64 hardware with jcstress on "
                  "the real classes, so the result does not depend on the checker's memory model.",
    "BUG-JMM-WEAK": "Impossible on x86; allowed by JAM21 and by the Arm architecture model for HotSpot's instructions "
                    "(herd7), two models that share no code with Lincheck.",
    "BUG-SC": "A plain interleaving of the threads, shown by Lincheck's classic model checker on real memory; no "
              "memory-model reasoning is involved.",
    "BUG-SINGLE-THREAD": "A sequential error: one thread is enough; no concurrency and no memory-model reasoning is "
                         "involved.",
}


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def read(path, default):
    return json.loads(path.read_text()) if path.exists() else default


def norm_key(key):
    return str(key).strip().upper()


LOG_LIMIT, LOG_HEAD, LOG_TAIL = 4 << 20, 1 << 20, 1 << 20


def copy_logs(repo_dir):
    """Copies the logs; one over LOG_LIMIT bytes keeps its first and last megabyte (the run's start and its verdict)."""
    for sub, target in (("logs", "logs"), ("verify-logs", "verify-logs")):
        source = repo_dir / "out" / sub
        if source.is_dir():
            for log in source.rglob("*.log"):           # with the subdirectories of earlier attempts
                copy = repo_dir / target / log.relative_to(source)
                copy.parent.mkdir(parents=True, exist_ok=True)
                size = log.stat().st_size
                if size <= LOG_LIMIT:
                    shutil.copy(log, copy)
                    continue
                with log.open("rb") as f:
                    head = f.read(LOG_HEAD)
                    f.seek(size - LOG_TAIL)
                    tail = f.read()
                marker = f"\n[... {size - LOG_HEAD - LOG_TAIL} bytes of {size} cut by review/integrate_run2.py ...]\n"
                copy.write_bytes(head + marker.encode() + tail)


def known(upstream):
    """True when the verifier found the bug reported or fixed upstream (its "known (#123)" / "fixed in ..." answers)."""
    return True if re.match(r"\s*(known|fixed)\b", upstream or "", re.I) else None


def file_names(paths):
    """Test and jcstress files by name, as the first run records them (agents wrote some as tests/<name>)."""
    return [Path(p).name for p in paths or []]


def herd_names(paths):
    """Litmus files relative to repos/<slug>/herd: "<name>", or "verify/<name>" for a verifier's control."""
    return [str(p).rsplit("herd/", 1)[1] if "herd/" in str(p) else Path(p).name for p in paths or []]


def log_names(paths):
    """Log names relative to repos/<slug>/logs: "<name>", or "verify-logs/<name>" for a verifier's log."""
    result = []
    for p in paths or []:
        p = re.sub(r"^(out/)?logs/", "", re.sub(r"^(out/)?verify-logs/", "verify-logs/", str(p)))
        result.append(p)
    return result


def first_sentence(text):
    text = (text or "").strip()
    match = re.match(r"(.+?[.!?])(\s|$)", text)
    return match.group(1) if match else text


def main():
    repos = load(H / "selection" / "repos_run2.py", "repos_run2").REPOS
    findings = [f for f in read(H / "data" / "findings.json", []) if f["run"] == 1]
    rejected = [r for r in read(H / "data" / "rejected-candidates.json", []) if r["run"] == 1]
    repositories = {r["slug"]: r for r in read(H / "data" / "repositories.json", [])}
    lead = read(H / "review" / "lead_run2.json", {})
    ids_path = H / "review" / "run2_ids.json"
    ids = read(ids_path, {})
    confirmed, others = [], []
    # A first-run repository can get findings of the second run (repos/<slug>/run2/verdicts.json): a bug the
    # first run missed and the second run found in a copy of its code. It has no testing agent's findings.json.
    run2_slugs = {meta["slug"] for meta in repos}
    addenda = []
    for path in sorted((H / "repos").glob("*/run2/verdicts.json")):
        slug = path.parent.parent.name
        if slug not in run2_slugs and slug in repositories:
            record_repo = repositories[slug]
            addenda.append(dict(slug=slug, repo=record_repo["repo"], coords=record_repo.get("artifacts", []),
                                jdk=record_repo.get("jdk", 17), addendum=True))
    for meta in list(repos) + addenda:
        slug = meta["slug"]
        repo_dir = H / "repos" / slug
        scout = {} if meta.get("addendum") else read(repo_dir / "findings.json", None)
        if scout is None:
            continue
        copy_logs(repo_dir)
        candidates = {norm_key(c["key"]): c for c in scout.get("candidates", [])}
        verdicts_path = repo_dir / ("run2/verdicts.json" if meta.get("addendum") else "verdicts.json")
        verdicts = {norm_key(v["key"]): v for v in read(verdicts_path, {}).get("verdicts", [])}
        fetch_file = repo_dir / "fetch-commands.txt"
        fetch = []
        if fetch_file.exists():
            for line in fetch_file.read_text().splitlines():
                env = dict(re.findall(r"^(?:([A-Z_]+)=(\S+) )", line))
                argv = line.split()
                while argv and "=" in argv[0] and argv[0].split("=")[0].isupper():
                    argv = argv[1:]
                fetch.append(dict(argv=argv, env=env))
        record_repo = repositories.get(slug, {})
        for key in sorted(set(candidates) | set(verdicts), key=lambda k: (len(k), k)):
            candidate = candidates.get(key, {})
            verdict = dict(verdicts.get(key, {}))
            full_key = f"{slug}-{key.lower()}"
            verdict.update(lead.get(full_key, {}))
            final = verdict.get("verdict")
            if not final:
                # No verifier verdict: the scout's own non-bug classifications are kept as they are,
                # a bug candidate without a verdict stays unverified.
                cls = candidate.get("class", "")
                final = {"BY-DESIGN": "BY-DESIGN", "LINCHECK-FALSE-POSITIVE": "LINCHECK-FALSE-POSITIVE",
                         "JMM-SPEC-ONLY": "SPEC-ONLY", "WRONG-TEST": "WRONG-TEST"}.get(cls, "UNVERIFIED")
            base = dict(slug=slug, key=full_key, scout_key=key, candidate=candidate, verdict=verdict, final=final,
                        repo_dir=repo_dir, meta=meta, scout=scout, fetch=fetch, record_repo=record_repo)
            (confirmed if final == "REAL-BUG" else others).append(base)
    # Ids: assigned once, in category order, then repository and key; never reused.
    next_id = max([int(v[1:]) for v in ids.values()] + [89]) + 1
    for item in sorted(confirmed, key=lambda i: (CATEGORY_RANK.get(i["verdict"].get("category") or CATEGORY_OF_CLASS.get(
            i["verdict"].get("class") or i["candidate"].get("class"), "interleaving"), 9), i["slug"], len(i["scout_key"]),
            i["scout_key"])):
        if item["key"] not in ids:
            ids[item["key"]] = f"F{next_id}"
            next_id += 1
    ids_path.write_text(json.dumps(ids, indent=1) + "\n")
    new_findings = []
    for item in confirmed:
        c, v, slug = item["candidate"], item["verdict"], item["slug"]
        fid = ids[item["key"]]
        cls = v.get("class") or c.get("class")
        category = v.get("category") or CATEGORY_OF_CLASS.get(cls)
        artifacts = item["scout"].get("artifacts") or item["record_repo"].get("artifacts") or item["meta"]["coords"]
        checkers = dict(c.get("checkers") or {})
        checkers.update(v.get("checkers") or {})
        record = dict(
            id=fid, run=2, key=item["key"], slug=slug, repo=item["meta"]["repo"], artifacts=artifacts,
            structure=v.get("structure") or c.get("structure"), title=v.get("title") or c.get("title"),
            one_line=first_sentence(v.get("summary") or c.get("explanation")), **{"class": cls},
            verdict="REAL-BUG", verdict_basis=v.get("verdict_basis") or VERDICT_BASIS.get(cls),
            evidence=v.get("evidence") or c.get("herd"), checkers=checkers,
            hardware_reproduced=bool(v.get("hardware_reproduced", category == "relaxed-x86")),
            known_upstream=v.get("known_upstream", known(v.get("upstream"))), upstream=v.get("upstream") or c.get("upstream"),
            confidence=v.get("confidence") or c.get("confidence"), lincheck_issues=v.get("lincheck_issues") or [],
            second_opinion=dict(verdict="REAL-BUG", agrees=True, note=v.get("summary"), concerns=v.get("notes"),
                                contract=v.get("contract") or c.get("contract")),
            category=category, severity=v.get("severity"), severity_reason=v.get("severity_reason"),
            arm_condition=v.get("arm_condition"), tests=file_names(v.get("tests") or ([c["test"]] if c.get("test") else [])),
            repro=v.get("repro") or [], repro_note=v.get("repro_note"), logs=log_names(v.get("logs")),
            litmus=herd_names(v.get("litmus")), jcstress=file_names(v.get("jcstress")),
            jcstress_tests=[Path(j).stem for j in v.get("jcstress") or []], fetch=item["fetch"],
            jdk=v.get("jdk") or item["scout"].get("jdk") or item["meta"].get("jdk", 17), jvm_args=v.get("jvm_args"),
            lead_decision=v.get("lead_decision"), lincheck_fixes=[], version=", ".join(artifacts))
        if v.get("models_disagree"):
            record["models_disagree"] = True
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
            run=2, slug=item["slug"], key=item["key"], structure=v.get("structure") or c.get("structure"),
            what=v.get("title") or c.get("title"), verdict=item["final"], fp_kind=v.get("fp_kind"),
            basis=v.get("summary") or c.get("explanation"), detail=v.get("notes"),
            lincheck_issues=v.get("lincheck_issues") or [], withdrawn_id=None, lincheck_fixes=[]))
    (H / "data" / "findings.json").write_text(json.dumps(findings + new_findings, indent=1) + "\n")
    (H / "data" / "rejected-candidates.json").write_text(
        json.dumps(rejected + new_rejected, indent=1) + "\n")
    print(f"second run: {len(new_findings)} confirmed findings, {len(new_rejected)} other verdicts")


if __name__ == "__main__":
    main()
