#!/usr/bin/env python3
"""Builds the report site: every confirmed bug with Lincheck's output, by repository, cause and checker.

Inputs (kit root): data/*.json (findings, repositories, rejected candidates, Lincheck defects, classic re-check,
causes), selection/stars.json and selection/run3/top100.json (languages), repos/<slug>/ (tests and logs).
Output: <output-dir>/index.html, bugs/<id>.html, defects.html, rejected.html and static/. Pages link logs, tests
and evidence files relative to the kit root, so the site works opened from a clone of the branch.

Usage: python3 site/build.py report
"""
import html
import json
import re
import shutil
import sys
from pathlib import Path

from jinja2 import Environment, FileSystemLoader, select_autoescape
from markupsafe import Markup
from pygments import highlight
from pygments.formatters import HtmlFormatter
from pygments.lexers import JavaLexer, KotlinLexer

sys.path.insert(0, str(Path(__file__).resolve().parent))
import lincheck_log  # noqa: E402

H = Path(__file__).resolve().parent.parent
SITE = H / "site"

SEVERITIES = ["critical", "high", "medium", "low"]
MODELS = {
    "interleaving": "Interleaving",
    "single-thread": "Single thread",
    "relaxed-x86": "Relaxed memory, x86",
    "relaxed-arm": "Relaxed memory, Arm",
}
VERDICTS = {
    "LINCHECK-FALSE-POSITIVE": "Lincheck false positive",
    "SPEC-ONLY": "Allowed by the JMM only",
    "BY-DESIGN": "By design",
    "WRONG-TEST": "Wrong test",
    "UNVERIFIED": "Unverified",
}
CHECKER_ORDER = {"classic": 0, "sc": 1, "jmm": 2}
MAX_TABLE_ROWS = 700
MAX_GRAPH_LINES = 1500


def read(name, default=None):
    path = H / "data" / name
    return json.loads(path.read_text()) if path.exists() else default


def status(value):
    """A recorded checker result reduced to FAIL, PASS, TIMEOUT, ERROR or None (not run)."""
    if value is None:
        return None
    text = str(value).strip().upper()
    for key in ("FAIL", "PASS", "TIMEOUT"):
        if text.startswith(key):
            return key
    if text.startswith(("CRASH", "CHECKER ERROR")):
        return "ERROR"
    return None


def inline_code(text):
    """Escapes text and turns `code` spans into <code>."""
    return Markup(re.sub(r"`([^`]+)`", r"<code>\1</code>", html.escape(text or "")))


def upstream_links(text):
    """Links named in a finding's upstream notes, as (label, url)."""
    links, seen = [], set()
    for label, url in re.findall(r"\[([^\]]+)\]\((https?://[^)\s]+)\)", text or ""):
        if url not in seen:
            seen.add(url)
            links.append((label, url))
    for url in re.findall(r"(?<!\()https?://[^\s)>\]]+", text or ""):
        url = url.rstrip(".,;:'\"")
        if url in seen:
            continue
        seen.add(url)
        match = re.search(r"/(issues|pull)/(\d+)", url) or re.search(r"/browse/([A-Z][A-Z0-9]+-\d+)", url)
        label = (f"#{match.group(2)}" if match and match.lastindex == 2 else match.group(1)) if match \
            else re.sub(r"^https?://(www\.)?", "", url).split("/")[0]
        links.append((label, url))
    return links


def find(directory, name):
    """The file `name` under directory (recursively), or None."""
    if not directory.is_dir():
        return None
    direct = directory / name
    if direct.exists():
        return direct
    matches = sorted(directory.rglob(Path(name).name))
    return matches[0] if matches else None


def find_log(slug, name):
    repo = H / "repos" / slug
    for candidate in (repo / "logs" / name, repo / "out" / "logs" / name, repo / name, repo / "out" / name):
        if candidate.exists():
            return candidate
    return find(repo / "logs", name)


def rel(path):
    return path.resolve().relative_to(H).as_posix()


def code_html(path):
    lexer = KotlinLexer() if path.suffix == ".kt" else JavaLexer()
    return Markup(highlight(path.read_text(errors="replace"), lexer, HtmlFormatter(cssclass="hl")))


def log_entry(path, checker, label, source):
    parsed = lincheck_log.parse(path.read_text(errors="replace"))
    entry = dict(label=label, checker=checker, path=rel(path), status=parsed["status"], source=source,
                 lincheck=parsed["lincheck"])
    if parsed["lincheck"]:
        entry["main"], entry["main_cut"] = lincheck_log.blocks_html(parsed["main"], MAX_TABLE_ROWS)
        entry["trace"], entry["trace_cut"] = lincheck_log.blocks_html(parsed["trace"], MAX_TABLE_ROWS) \
            if parsed["trace"] else ("", 0)
        entry["graph"], entry["graph_cut"] = lincheck_log.pre_html(parsed["graph"], MAX_GRAPH_LINES) \
            if parsed["graph"] else ("", 0)
        entry["scenario"] = scenario_size(parsed["main"])
    else:
        entry["main"], entry["main_cut"] = lincheck_log.pre_html(parsed["plain"], 400)
    entry["main"] = Markup(entry["main"])
    entry["trace"] = Markup(entry.get("trace", ""))
    entry["graph"] = Markup(entry.get("graph", ""))
    return entry


def scenario_size(lines):
    """(threads, operations) of the first "= Scenario" table of a Lincheck report, or None."""
    try:
        start = next(i for i, line in enumerate(lines) if line.startswith("= Scenario"))
    except StopIteration:
        return None
    rows = []
    for line in lines[start + 1:]:
        if not line.startswith("|"):
            break
        rows.append(line)
    body = [r for r in rows if not lincheck_log.SEPARATOR.match(r)]
    if len(body) < 2:
        return None
    bounds = [i for i, ch in enumerate(body[0]) if ch == "|"]
    threads = len(bounds) - 1
    operations = sum(1 for row in body[1:] for cell in lincheck_log._cells(row, bounds) if cell.strip())
    return threads, operations


def logs_of(finding, classic_check):
    """Lincheck logs of a finding: its own, then the classic re-check of the first two runs."""
    entries = []
    for name in finding.get("logs") or []:
        if name.startswith("jcstress.") or not name.endswith(".log"):
            continue
        path = find_log(finding["slug"], name)
        if not path:
            continue
        stem = Path(name).name[:-len(".log")]
        test_class, _, method = stem.rpartition(".")
        label = method if test_class else stem
        source = test_class.rsplit(".", 1)[-1] if test_class else ""
        if "verify-logs" in name:
            source += " · verifier re-run"
        entries.append(log_entry(path, method if method in CHECKER_ORDER else None, label, source))
    if classic_check:
        for test in classic_check["tests"]:
            if test.get("log") and (H / test["log"]).exists():
                entries.append(log_entry(H / test["log"], "classic", "classic", f"{test['cls']} · re-check on 64b0c39d"))
    entries.sort(key=lambda e: (CHECKER_ORDER.get(e["checker"], 3), not e["source"].startswith("Finding")))
    for index, entry in enumerate(entries):
        entry["index"] = index
    return entries


def short_class(name):
    first = re.split(r"[\s,(]", (name or "").strip(), maxsplit=1)[0]
    return first.rsplit(".", 1)[-1] if first else ""


def version_of(repo):
    artifacts = repo.get("artifacts") or []
    first = artifacts[0] if artifacts else ""
    if first.startswith("github:"):
        return first.rsplit("@", 1)[-1][:10]
    return first.rsplit(":", 1)[-1] if first.count(":") >= 2 else (repo.get("tag") or "")


def main():
    out = Path(sys.argv[1]).resolve()
    findings = read("findings.json", [])
    repositories = read("repositories.json", [])
    rejected = read("rejected-candidates.json", [])
    issues = read("lincheck-issues.json", [])
    causes = read("causes.json", {"clusters": [], "findings": {}})
    classic = {c["id"]: c for c in read("classic-checks.json", {"checks": []})["checks"] if c["kind"] == "finding"}
    stars_json = json.loads((H / "selection" / "stars.json").read_text())
    top100 = json.loads((H / "selection" / "run3" / "top100.json").read_text())["picked"]
    languages = {name.lower(): (info.get("primaryLanguage") or {}).get("name") for name, info in stars_json.items()}
    languages.update({p["repo"].lower(): p.get("language") for p in top100})
    cluster_names = {c["id"]: c["name"] for c in causes["clusters"]}

    repos = {}
    for r in repositories:
        repos[r["slug"]] = dict(slug=r["slug"], repo=r["repo"], stars=r["stars"], run=r["run"],
                                rank=r.get("top100_rank"), lang=languages.get(r["repo"].lower()) or "",
                                version=version_of(r), bugs=[])
    for f in findings:
        checks = f.get("checkers") or {}
        recheck = classic.get(f["id"])
        f["chk"] = dict(classic=status(recheck["status"]) if recheck else status(checks.get("classic")),
                        sc=status(checks.get("sc")), jmm=status(checks.get("jmm")))
        f["classic_build"] = "64b0c39d" if recheck else "third-run experimental build"
        f["cause"] = causes["findings"].get(f["id"])
        f["cause_name"] = cluster_names.get(f["cause"], "")
        f["known"] = bool(f.get("known_upstream"))
        f["repo_info"] = repos[f["slug"]]
        repos[f["slug"]]["bugs"].append(f)

    # Repositories by stars; bugs by severity, then number. This order is the index's and the pages' prev/next.
    def bug_key(f):
        return SEVERITIES.index(f["severity"]), int(f["id"][1:])
    ordered = []
    for repo in sorted(repos.values(), key=lambda r: -r["stars"]):
        repo["bugs"].sort(key=bug_key)
        ordered.extend(repo["bugs"])

    if out.exists():
        shutil.rmtree(out)
    (out / "bugs").mkdir(parents=True)
    shutil.copytree(SITE / "static", out / "static")
    (out / "static" / "pygments.css").write_text(
        HtmlFormatter(style="friendly").get_style_defs(".hl") + "\n@media (prefers-color-scheme: dark) {\n"
        + HtmlFormatter(style="github-dark").get_style_defs(":root:not([data-theme=light]) .hl") + "\n}\n"
        + HtmlFormatter(style="github-dark").get_style_defs(":root[data-theme=dark] .hl") + "\n")

    env = Environment(loader=FileSystemLoader(SITE / "templates"), autoescape=select_autoescape(["html"]))
    env.filters["code"] = inline_code
    env.globals.update(SEVERITIES=SEVERITIES, MODELS=MODELS, VERDICTS=VERDICTS)

    def render(template, target, **context):
        (out / target).write_text(env.get_template(template).render(**context))

    issue_ids = {i["id"] for i in issues}
    warnings = []
    for position, f in enumerate(ordered):
        repo_dir = H / "repos" / f["slug"]
        tests = []
        for name in f.get("tests") or []:
            path = find(repo_dir / "tests", name)
            if path:
                tests.append(dict(name=path.name, path=rel(path), html=code_html(path)))
            else:
                warnings.append(f"{f['id']}: test {name} not found")
        evidence = []
        for kind, sub in (("jcstress", "jcstress"), ("litmus", "herd")):
            for name in f.get(kind) or []:
                path = find(repo_dir / sub, name)
                if path:
                    evidence.append(dict(kind="jcstress" if kind == "jcstress" else "herd7", name=path.name, path=rel(path)))
        logs = logs_of(f, classic.get(f["id"]))
        if not logs:
            warnings.append(f"{f['id']}: no log")
        scenario = next((e["scenario"] for e in logs if e.get("scenario")), None)
        first_tab = next((e["index"] for e in logs if e["status"] == "FAIL"), 0)
        render("bug.html", f"bugs/{f['id']}.html", root="../", active="bugs", f=f, repo=f["repo_info"], logs=logs,
               tests=tests, first_tab=first_tab,
               evidence=evidence, scenario=scenario, upstream=upstream_links(f.get("upstream")),
               defects=[i for i in f.get("lincheck_issues") or [] if i in issue_ids],
               prev=ordered[position - 1] if position else None,
               next=ordered[position + 1] if position + 1 < len(ordered) else None)

    data = dict(
        clusters=causes["clusters"],
        repos=[dict(slug=r["slug"], repo=r["repo"], stars=r["stars"], lang=r["lang"], run=r["run"], rank=r["rank"],
                    version=r["version"]) for r in sorted(repos.values(), key=lambda r: -r["stars"])],
        bugs=[dict(id=f["id"], slug=f["slug"], title=f["title"], sev=f["severity"], model=f["category"],
                   cause=f["cause"], c=f["chk"]["classic"], s=f["chk"]["sc"], j=f["chk"]["jmm"], known=f["known"],
                   struct=short_class(f.get("structure"))) for f in ordered],
    )
    render("index.html", "index.html", root="", active="bugs", data=Markup(json.dumps(data, separators=(",", ":")).replace("</", "<\\/")),
           total=len(findings), repo_total=len(repos))

    affected = {}
    for f in findings:
        for i in f.get("lincheck_issues") or []:
            affected.setdefault(i, [0, 0])[0] += 1
    for r in rejected:
        for i in r.get("lincheck_issues") or []:
            affected.setdefault(i, [0, 0])[1] += 1
    render("defects.html", "defects.html", root="", active="defects", issues=issues, affected=affected)
    rows = sorted(rejected, key=lambda r: (list(VERDICTS).index(r["verdict"]) if r["verdict"] in VERDICTS else 9,
                                          -repos[r["slug"]]["stars"] if r["slug"] in repos else 0))
    render("rejected.html", "rejected.html", root="", active="rejected", rows=rows, repos=repos)
    for warning in warnings:
        print("WARNING:", warning)
    print(f"built {out}: {len(ordered)} bug pages, {len(repos)} repositories")


if __name__ == "__main__":
    main()
