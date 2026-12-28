#!/usr/bin/env python3
"""Checks that every local link and resource reference of the built site resolves. Usage: check_links.py <site-dir>"""
import re
import sys
from pathlib import Path
from urllib.parse import unquote, urlparse

root = Path(sys.argv[1]).resolve()
broken = 0
pages = sorted(root.rglob("*.html"))
ids = {}
for page in pages:
    ids[page] = set(re.findall(r'\bid="([^"]+)"', page.read_text(errors="replace")))
for page in pages:
    text = page.read_text(errors="replace")
    for attr, target in re.findall(r'\b(href|src)="([^"]*)"', text):
        parsed = urlparse(target)
        if parsed.scheme in ("http", "https", "mailto") or target.startswith("data:"):
            continue
        path = unquote(parsed.path)
        dest = page if not path else (page.parent / path).resolve()
        if dest.is_dir():
            dest = dest / "index.html"
        if not dest.exists():
            print(f"BROKEN {page.relative_to(root)}: {target}")
            broken += 1
        # A "key=value" fragment is the filter state of the index, not an element id.
        elif parsed.fragment and "=" not in parsed.fragment and dest.suffix == ".html" \
                and parsed.fragment not in ids.get(dest, set()):
            print(f"MISSING ANCHOR {page.relative_to(root)}: {target}")
            broken += 1
print(f"{len(pages)} pages checked, {broken} broken")
sys.exit(1 if broken else 0)
