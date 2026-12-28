#!/usr/bin/env python3
"""Second look at "known upstream?" for every confirmed finding.

For the class each finding is about, lists what the project's trackers hold: GitHub issues and pull requests
(search API, with the type qualifier it requires) and, for Apache projects, JIRA issues (public REST API).
GET requests only. The lists are read by the lead; nothing is decided here.

Output: review/upstream-recheck.json and review/upstream-recheck.txt.
"""
import json
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

H = Path(__file__).resolve().parent.parent
JIRA = {"cassandra": "CASSANDRA", "kafka": "KAFKA", "ratis": "RATIS", "ignite": "IGNITE", "groovy": "GROOVY",
        "artemis": "ARTEMIS", "cassandra-driver": "CASSJAVA", "lucene": "LUCENE", "hbase": "HBASE",
        "hadoop": "HADOOP", "zookeeper": "ZOOKEEPER", "bookkeeper": "BOOKKEEPER", "flink": "FLINK", "spark": "SPARK",
        "storm": "STORM", "activemq": "AMQ", "camel": "CAMEL", "solr": "SOLR", "avro": "AVRO", "geode": "GEODE",
        "httpcore": "HTTPCORE", "commons-pool": "POOL", "commons-lang": "LANG", "commons-collections": "COLLECTIONS",
        "mina": "DIRMINA", "cxf": "CXF", "commons-jcs": "JCS", "log4j2": "LOG4J2", "curator": "CURATOR"}


def class_names(structure):
    """Simple class names a finding's `structure` mentions, most specific first."""
    names = []
    for token in re.findall(r"[A-Za-z_][\w.$]*", structure or ""):
        simple = re.split(r"[.$]", token)[-1]
        if re.match(r"[A-Z][a-z]\w{3,}", simple) and simple not in names:
            names.append(simple)
    return names[:2]


def github(repo, word, kind):
    query = f"repo:{repo} {word} is:{kind}"
    result = subprocess.run(["gh", "api", "-X", "GET", "search/issues", "-f", f"q={query}", "-f", "per_page=20"],
                            capture_output=True, text=True, cwd="/work")
    time.sleep(2.3)                      # the search API allows 30 requests a minute
    if result.returncode != 0:
        return dict(error=(result.stderr or result.stdout).strip()[:200])
    data = json.loads(result.stdout)
    return dict(total=data["total_count"],
                items=[dict(number=i["number"], state=i["state"], title=i["title"], created=i["created_at"][:10])
                       for i in data["items"]])


def jira(project, word):
    jql = f'project = {project} AND text ~ "{word}" ORDER BY created DESC'
    url = "https://issues.apache.org/jira/rest/api/2/search?" + urllib.parse.urlencode(
        dict(jql=jql, maxResults=20, fields="summary,status,created"))
    try:
        with urllib.request.urlopen(url, timeout=30) as response:
            data = json.loads(response.read())
    except Exception as error:           # noqa: BLE001 - report and go on
        return dict(error=str(error)[:200])
    return dict(total=data["total"],
                items=[dict(key=i["key"], state=i["fields"]["status"]["name"], title=i["fields"]["summary"],
                            created=i["fields"]["created"][:10]) for i in data["issues"]])


def main():
    only = set(sys.argv[1:])
    findings = json.loads((H / "data" / "findings.json").read_text())
    repositories = json.loads((H / "data" / "repositories.json").read_text())
    repositories = repositories["repositories"] if isinstance(repositories, dict) else repositories
    repo_of = {r["slug"]: r.get("repo") for r in repositories}
    out_path = H / "review" / "upstream-recheck.json"
    cache = json.loads(out_path.read_text()) if out_path.exists() else {}
    for finding in findings:
        slug = finding["slug"]
        if only and slug not in only and finding["id"] not in only:
            continue
        repo = repo_of.get(slug)
        for word in class_names(finding.get("structure")):
            key = f"{slug}|{word}"
            if key in cache:
                continue
            entry = dict(repo=repo, word=word)
            if repo and repo != "openjdk/jdk":
                entry["issues"] = github(repo, word, "issue")
                entry["pulls"] = github(repo, word, "pull-request")
            if slug in JIRA:
                entry["jira"] = jira(JIRA[slug], word)
            cache[key] = entry
            out_path.write_text(json.dumps(cache, indent=1))
            print(key, {k: (v.get("total", v.get("error")) if isinstance(v, dict) else v) for k, v in entry.items()
                        if k in ("issues", "pulls", "jira")}, flush=True)
    lines = []
    for finding in findings:
        if only and finding["slug"] not in only and finding["id"] not in only:
            continue
        lines.append(f"\n=== {finding['id']} {finding['key']} [{finding['class']}] {finding['title'][:150]}")
        lines.append(f"    recorded: {str(finding.get('upstream') or finding.get('known_upstream'))[:300]}")
        for word in class_names(finding.get("structure")):
            entry = cache.get(f"{finding['slug']}|{word}", {})
            for source in ("issues", "pulls", "jira"):
                data = entry.get(source)
                if not data:
                    continue
                if "error" in data:
                    lines.append(f"  {source} '{word}': ERROR {data['error']}")
                    continue
                lines.append(f"  {source} '{word}': {data['total']}")
                for item in data["items"][:12]:
                    ident = item.get("key") or f"#{item['number']}"
                    lines.append(f"     {ident} [{item['state']}] {item['created']} {item['title'][:130]}")
    (H / "review" / "upstream-recheck.txt").write_text("\n".join(lines) + "\n")
    print("written", len(cache), "queries")


if __name__ == "__main__":
    main()
