# Verifier tool (leakcanary, run 3): usage python3 -I deadcode.py <jar> <class-file-path|ALL>
# Lists bytecode that is unreachable from a method's entry and its exception handlers
# (the shape that makes Lincheck's BasicBlockControlFlowGraph reject a method).
import struct, sys, zipfile

def u1(b, o): return b[o]
def u2(b, o): return struct.unpack_from('>H', b, o)[0]
def s2(b, o): return struct.unpack_from('>h', b, o)[0]
def s4(b, o): return struct.unpack_from('>i', b, o)[0]

LEN = {}
for op in range(0x00, 0x10): LEN[op] = 1
LEN.update({0x10: 2, 0x11: 3, 0x12: 2, 0x13: 3, 0x14: 3})
for op in range(0x15, 0x1a): LEN[op] = 2
for op in range(0x1a, 0x36): LEN[op] = 1
for op in range(0x36, 0x3b): LEN[op] = 2
for op in range(0x3b, 0x84): LEN[op] = 1
LEN[0x84] = 3
for op in range(0x85, 0x99): LEN[op] = 1
for op in range(0x99, 0xa9): LEN[op] = 3
LEN[0xa9] = 2
for op in range(0xac, 0xb2): LEN[op] = 1
for op in range(0xb2, 0xb9): LEN[op] = 3
LEN.update({0xb9: 5, 0xba: 5, 0xbb: 3, 0xbc: 2, 0xbd: 3, 0xbe: 1, 0xbf: 1, 0xc0: 3, 0xc1: 3,
            0xc2: 1, 0xc3: 1, 0xc5: 4, 0xc6: 3, 0xc7: 3, 0xc8: 5, 0xc9: 5})
NAMES = {0xa7: 'goto', 0xc8: 'goto_w', 0xbf: 'athrow', 0xb1: 'return', 0xac: 'ireturn', 0xad: 'lreturn',
         0xae: 'freturn', 0xaf: 'dreturn', 0xb0: 'areturn', 0xaa: 'tableswitch', 0xab: 'lookupswitch'}

def insns(code):
    pc = 0
    while pc < len(code):
        op = code[pc]
        if op == 0xaa:
            p = (pc + 4) & ~3
            lo, hi = s4(code, p + 4), s4(code, p + 8)
            targets = [pc + s4(code, p)] + [pc + s4(code, p + 12 + 4 * i) for i in range(hi - lo + 1)]
            n = p + 12 + 4 * (hi - lo + 1) - pc
            yield pc, op, n, targets
        elif op == 0xab:
            p = (pc + 4) & ~3
            n = s4(code, p + 4)
            targets = [pc + s4(code, p)] + [pc + s4(code, p + 8 + 8 * i + 4) for i in range(n)]
            n = p + 8 + 8 * n - pc
            yield pc, op, n, targets
        elif op == 0xc4:
            n = 6 if code[pc + 1] == 0x84 else 4
            yield pc, op, n, []
        else:
            n = LEN[op]
            t = []
            if 0x99 <= op <= 0xa8 or op in (0xc6, 0xc7): t = [pc + s2(code, pc + 1)]
            if op == 0xc8: t = [pc + s4(code, pc + 1)]
            yield pc, op, n, t
        pc += n

def analyse(data):
    o = 8
    cpn = u2(data, o); o += 2
    utf = {}
    i = 1
    while i < cpn:
        tag = data[o]
        if tag == 1:
            ln = u2(data, o + 1); utf[i] = data[o + 3:o + 3 + ln].decode('utf-8', 'replace'); o += 3 + ln
        elif tag in (3, 4): o += 5
        elif tag in (5, 6): o += 9; i += 1
        elif tag in (7, 8, 16, 19, 20): o += 3
        elif tag in (9, 10, 11, 12, 17, 18): o += 5
        elif tag == 15: o += 4
        else: raise ValueError(tag)
        i += 1
    o += 6
    o += 2 * u2(data, o) + 2
    for _ in range(u2(data, o) if False else 0): pass
    nf = u2(data, o); o += 2
    for _ in range(nf):
        o += 6; na = u2(data, o); o += 2
        for _ in range(na): o += 6 + struct.unpack_from('>I', data, o + 2)[0]
    nm = u2(data, o); o += 2
    out = []
    for _ in range(nm):
        name, desc = utf[u2(data, o + 2)], utf[u2(data, o + 4)]
        na = u2(data, o + 6); o += 8
        for _ in range(na):
            an = utf[u2(data, o)]; al = struct.unpack_from('>I', data, o + 2)[0]
            if an == 'Code':
                cl = struct.unpack_from('>I', data, o + 10)[0]
                code = data[o + 14:o + 14 + cl]
                p = o + 14 + cl
                ne = u2(data, p); p += 2
                handlers = [u2(data, p + 8 * k + 4) for k in range(ne)]
                ins = list(insns(code))
                at = {pc: (op, n, t) for pc, op, n, t in ins}
                seen, work = set(), [0] + handlers
                while work:
                    pc = work.pop()
                    if pc in seen or pc not in at: continue
                    seen.add(pc)
                    op, n, t = at[pc]
                    work.extend(t)
                    if op not in NAMES: work.append(pc + n)
                dead = [pc for pc, *_ in ins if pc not in seen]
                if dead:
                    prev = max(pc for pc, *_ in ins if pc < dead[0])
                    out.append((name + desc, cl, dead, NAMES.get(at[prev][0], hex(at[prev][0])), prev,
                                [hex(at[d][0]) for d in dead[:8]]))
            o += 6 + al
    return out

jar, cls = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(jar) as z:
    names = [n for n in z.namelist() if n.endswith('.class')] if cls == 'ALL' else [cls]
    for c in names:
        res = analyse(z.read(c))
        if not res and cls == 'ALL': continue
        print(f'{c}: {len(res)} method(s) with unreachable bytecode')
        for m, cl, dead, prevname, prev, ops in res:
            print(f'  {m}: code length {cl}, unreachable pcs {dead[:12]}{"..." if len(dead) > 12 else ""} '
                  f'({len(dead)} insns) after {prevname} at pc {prev}; first ops {ops}')
