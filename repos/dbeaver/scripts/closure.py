#!/usr/bin/env python3
"""Approximate source closure of Java files over the dbeaver + dbeaver-common source trees.
Usage: closure.py [--stop FQN,...] FQN [FQN...]   prints the files of the closure (stop types are not expanded)."""
import os, re, sys
ROOT = './repos/dbeaver/upstream'
roots = []
for base in [os.path.join(ROOT, 'plugins'), os.path.join(ROOT, 'dbeaver-common', 'modules')]:
    for d in sorted(os.listdir(base)):
        for src in (os.path.join(base, d, 'src', 'main', 'java'), os.path.join(base, d, 'src')):
            if os.path.isdir(src):
                roots.append(src); break
index = {}
for r in roots:
    for dp, dn, fn in os.walk(r):
        for f in fn:
            if f.endswith('.java'):
                p = os.path.join(dp, f)
                fqn = os.path.relpath(p, r)[:-5].replace(os.sep, '.')
                index.setdefault(fqn, p)
ident = re.compile(r'\b([A-Z][A-Za-z0-9_]*)\b')
def refs(fqn):
    p = index[fqn]
    txt = open(p, encoding='utf-8', errors='replace').read()
    code = re.sub(r'/\*.*?\*/', ' ', txt, flags=re.S)
    code = re.sub(r'//[^\n]*', ' ', code)
    pkg = fqn.rsplit('.', 1)[0]
    out = set()
    wild = [pkg]
    for m in re.finditer(r'^\s*import\s+(static\s+)?([\w.]+)(\.\*)?\s*;', code, re.M):
        name = m.group(2)
        if m.group(3):
            wild.append(name)
            # static wildcard on a class
            if name in index: out.add(name)
        else:
            parts = name.split('.')
            for i in range(len(parts), 1, -1):
                cand = '.'.join(parts[:i])
                if cand in index:
                    out.add(cand); break
    body = re.sub(r'^\s*(import|package)\s+[^;]*;', ' ', code, flags=re.M)
    ids = set(ident.findall(body))
    for w in wild:
        for i in ids:
            if w + '.' + i in index:
                out.add(w + '.' + i)
    for m in re.finditer(r'\b((?:[a-z]\w*\.)+[A-Z]\w*)', body):
        if m.group(1) in index: out.add(m.group(1))
    out.discard(fqn)
    return out
args = sys.argv[1:]
stop = set()
if args and args[0] == '--stop':
    stop = set(args[1].split(',')); args = args[2:]
seen = set(); todo = list(args)
while todo:
    f = todo.pop()
    if f in seen: continue
    if f not in index:
        print('MISSING', f, file=sys.stderr); continue
    seen.add(f)
    if f in stop: continue
    for r in refs(f):
        if r not in seen: todo.append(r)
for f in sorted(seen):
    print(f + ('  [stop]' if f in stop else ''))
print(len(seen), 'files', file=sys.stderr)
