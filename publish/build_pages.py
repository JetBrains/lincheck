#!/usr/bin/env python3
"""Build a GitHub Pages tree from the published report.

Usage: python3 publish/build_pages.py <out-dir>
"""
import re
import shutil
import sys
from pathlib import Path
from urllib.parse import quote, unquote, urlsplit, urlunsplit

H = Path(__file__).resolve().parent.parent
BLOB = "https://github.com/JetBrains/lincheck/blob/lincheck-bug-hunt/"

LANDING = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Lincheck bug hunt</title>
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{font:16px/1.5 system-ui,sans-serif;max-width:46rem;margin:3rem auto;padding:0 1rem;color:#1f2328}
a{color:#0969da}li{margin:.4rem 0}code{font-size:.9em}</style></head>
<body><h1>Lincheck bug hunt</h1>
<p>Concurrency bugs that Lincheck found in open-source JVM libraries, with the reproducing tests and the
verification of every finding.</p>
<ul>
<li><a href="report/index.html">Report</a>: the findings, rejected candidates, Lincheck defects and reproduction material.</li>
<li><a href="https://github.com/JetBrains/lincheck/tree/lincheck-bug-hunt">The kit</a>
(branch <code>lincheck-bug-hunt</code>): the tests, the logs and the scripts.</li>
</ul></body></html>
"""


def kit_link(page, href, out):
    link = urlsplit(href)
    if link.scheme or link.netloc or not link.path:
        return href
    dst = (page.parent / unquote(link.path)).resolve()
    if not dst.is_relative_to(out) or dst.is_relative_to(out / "report"):
        return href
    path = dst.relative_to(out)
    if not (H / path).is_file():
        return href
    public = urlsplit(BLOB + quote(path.as_posix()))
    return urlunsplit((public.scheme, public.netloc, public.path, link.query, link.fragment))


def main():
    out = Path(sys.argv[1]).resolve()
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(H / "report", out / "report")
    pattern = re.compile(r'''(href=["'])([^"']+)''')
    rewritten = 0
    for page in (out / "report").rglob("*.html"):
        text = page.read_text()
        def rewrite(match):
            nonlocal rewritten
            href = kit_link(page, match[2], out)
            rewritten += href != match[2]
            return match[1] + href

        new = pattern.sub(rewrite, text)
        if new != text:
            page.write_text(new)
    (out / "index.html").write_text(LANDING)
    (out / ".nojekyll").write_text("")
    print(f"{out}: {sum(1 for p in out.rglob('*') if p.is_file())} files, {rewritten} links to kit files rewritten")


if __name__ == "__main__":
    main()
