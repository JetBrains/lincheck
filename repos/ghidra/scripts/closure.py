#!/usr/bin/env python3
"""Over-approximate the source closure of some upstream Java files.

Usage: closure.py <upstream-root> <root-file>...   (paths relative to <upstream-root>)
Prints the closure (one path per line) and, on stderr, the external imports.
A class is resolved by its import (explicit or wildcard of an upstream package) or by a simple name of
the same package; Javadoc and comments are stripped first so that {@link X} does not pull X in.
"""
import os, re, sys

root = sys.argv[1]
roots = sys.argv[2:]
files = [l.strip() for l in open(os.path.join(os.path.dirname(__file__), '..', 'upstream-files.txt'))]
files = [f for f in files if f.endswith('.java') and '/src/main/java/' in f]
by_fqn = {}
for f in files:
    fqn = f.split('/src/main/java/', 1)[1][:-5].replace('/', '.')
    by_fqn.setdefault(fqn, f)
pkgs = {}
for fqn, f in by_fqn.items():
    p, _, n = fqn.rpartition('.')
    pkgs.setdefault(p, {})[n] = f

def strip(src):
    src = re.sub(r'/\*.*?\*/', ' ', src, flags=re.S)
    src = re.sub(r'//[^\n]*', ' ', src)
    src = re.sub(r'"(?:\\.|[^"\\])*"', '""', src)
    return src

todo = list(roots); seen = set(); external = set()
while todo:
    f = todo.pop()
    if f in seen: continue
    seen.add(f)
    src = strip(open(os.path.join(root, f), encoding='utf-8', errors='replace').read())
    pkg = re.search(r'^\s*package\s+([\w.]+)\s*;', src, re.M).group(1)
    words = set(re.findall(r'\b[A-Z]\w*\b', src))
    for imp in re.findall(r'^\s*import\s+(?:static\s+)?([\w.]+(?:\.\*)?)\s*;', src, re.M):
        if imp.endswith('.*'):
            p = imp[:-2]
            if p in pkgs:
                for n, g in pkgs[p].items():
                    if n in words: todo.append(g)
            elif p.rsplit('.', 1)[0] in by_fqn or p in by_fqn:
                pass
            elif not imp.startswith('java'):
                external.add(imp)
            continue
        parts = imp.split('.')
        for i in range(len(parts), 0, -1):
            cand = '.'.join(parts[:i])
            if cand in by_fqn:
                todo.append(by_fqn[cand]); break
        else:
            if not imp.startswith(('java.', 'javax.', 'jdk.', 'sun.', 'org.w3c', 'org.xml')):
                external.add(imp)
    for n, g in pkgs.get(pkg, {}).items():
        if n in words: todo.append(g)
for f in sorted(seen): print(f)
for e in sorted(external): print('EXTERNAL', e, file=sys.stderr)
