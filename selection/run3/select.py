"""The 100 repositories of the third run: the most-starred GitHub repositories with JVM code.

Ranking: every repository whose primary language (GitHub's linguist) is Java, Kotlin, Scala, Groovy or Clojure,
by stars (GitHub search API, 2026-12-12; the raw answers are top-<language>-<page>.tsv next to this file).
Skipped: repositories that hold no program of their own — tutorials and sample collections, interview and learning
notes, algorithm exercises, lists of links, a font, a PDF, a joke — listed in EXCLUDED with the reason.
Applications (Android apps, servers, desktop tools) and libraries both count.
The first 100 that remain are the run; those tested in the first two runs are marked `done` (results reused).
"""
import csv, json, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent

EXCLUDED = {
    "iluwatar/java-design-patterns": "tutorial: design-pattern examples",
    "tonsky/FiraCode": "a font (Clojure only in its build scripts)",
    "doocs/advanced-java": "interview notes",
    "MisterBooo/LeetCodeAnimation": "algorithm exercises",
    "TheAlgorithms/Java": "algorithm exercises",
    "kdn251/interviews": "interview notes",
    "bannedbook/fanqiang": "guides and binaries, no program sources",
    "android/architecture-samples": "sample collection",
    "ashishps1/awesome-system-design-resources": "list of links and notes",
    "eugenp/tutorials": "tutorial collection",
    "doocs/leetcode": "algorithm exercises",
    "geekxh/hello-algorithm": "algorithm exercises and interview notes",
    "xkcoding/spring-boot-demo": "tutorial collection",
    "ityouknow/spring-boot-examples": "tutorial collection",
    "wuyouzhuguli/SpringAll": "tutorial collection",
    "ashishps1/awesome-low-level-design": "interview notes with example code",
    "crossoverJie/JCSprout": "learning notes",
    "qiurunze123/miaosha": "learning project and notes",
    "hollischuang/toBeTopJavaer": "learning notes",
    "kunal-kushwaha/DSA-Bootcamp-Java": "course material",
    "EnterpriseQualityCoding/FizzBuzzEnterpriseEdition": "a joke",
    "android/compose-samples": "sample collection",
    "doocs/source-code-hunter": "learning notes",
    "android/nowinandroid": "sample app",
    "yudaocode/SpringBoot-Labs": "tutorial collection",
    "williamfiset/algorithms": "algorithm exercises",
    "ashishps1/awesome-leetcode-resources": "list of links",
    "itwanger/toBeBetterJavaer": "learning notes",
    "forezp/SpringCloudLearning": "tutorial collection",
    "android/sunflower": "sample app",
    "gyoogle/tech-interview-for-developer": "interview notes",
    "heibaiying/BigData-Notes": "learning notes",
    "winterbe/java8-tutorial": "tutorial",
    "JeffLi1993/springboot-learning-example": "tutorial collection",
    "dyc87112/SpringBoot-Learning": "tutorial collection",
    "android10/Android-CleanArchitecture": "sample app",
    "zhisheng17/flink-learning": "tutorial collection",
    "DuGuQiuBai/Java": "course material",
}

def load():
    rows = {}
    for f in sorted(HERE.glob("top-*.tsv")):
        for r in csv.reader(f.open(), delimiter="\t"):
            rows[r[0]] = dict(repo=r[0], stars=int(r[1]), language=r[2], archived=r[3] == "true", description=r[4])
    return sorted(rows.values(), key=lambda r: -r["stars"])

def main():
    done = {r["repo"].lower(): r["slug"] for r in json.load(open(HERE.parent.parent / "data/repositories.json"))}
    picked, skipped = [], []
    for rank, r in enumerate(load(), 1):
        if len(picked) == 100:
            break
        if r["repo"] in EXCLUDED:
            skipped.append(dict(r, rank=rank, reason=EXCLUDED[r["repo"]]))
            continue
        picked.append(dict(r, rank=rank, done=done.get(r["repo"].lower())))
    json.dump(dict(picked=picked, skipped=skipped), open(HERE / "top100.json", "w"), indent=1, ensure_ascii=False)
    for i, r in enumerate(picked, 1):
        print(f'{i:3} {r["rank"]:3} {r["repo"]:45} {r["stars"]:6} {r["language"]:7} {"DONE:"+r["done"] if r["done"] else ""}')
    print(len(skipped), "skipped;", sum(1 for r in picked if r["done"]), "done in runs 1-2")

main()
