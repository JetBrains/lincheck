"""Minimal class-file reader: prints the invoke/checkcast/athrow instructions and line numbers of one method."""
import struct
import sys

path, method_name, method_desc = sys.argv[1], sys.argv[2], sys.argv[3]
data = open(path, 'rb').read()
pos = 8
(cp_count,) = struct.unpack('>H', data[pos:pos + 2]); pos += 2
cp = [None] * cp_count
i = 1
while i < cp_count:
    tag = data[pos]; pos += 1
    if tag == 1:
        (ln,) = struct.unpack('>H', data[pos:pos + 2]); pos += 2
        cp[i] = ('utf8', data[pos:pos + ln].decode('utf-8', 'replace')); pos += ln
    elif tag in (3, 4):
        cp[i] = ('num', data[pos:pos + 4]); pos += 4
    elif tag in (5, 6):
        cp[i] = ('num8', data[pos:pos + 8]); pos += 8; i += 1
    elif tag in (7, 8, 16, 19, 20):
        cp[i] = (tag, struct.unpack('>H', data[pos:pos + 2])[0]); pos += 2
    elif tag in (9, 10, 11, 12, 17, 18):
        cp[i] = (tag,) + struct.unpack('>HH', data[pos:pos + 4]); pos += 4
    elif tag == 15:
        cp[i] = (tag, data[pos], struct.unpack('>H', data[pos + 1:pos + 3])[0]); pos += 3
    else:
        raise SystemExit('bad tag %d' % tag)
    i += 1


def utf(idx):
    return cp[idx][1]


def name(idx):
    e = cp[idx]
    if e[0] == 7:
        return utf(e[1])
    if e[0] in (9, 10, 11):
        cls = utf(cp[e[1]][1]); nt = cp[e[2]]
        return '%s.%s%s' % (cls, utf(nt[1]), utf(nt[2]))
    return str(e)


pos += 6
(ic,) = struct.unpack('>H', data[pos:pos + 2]); pos += 2 + 2 * ic


def skip_members(pos, want=None):
    (n,) = struct.unpack('>H', data[pos:pos + 2]); pos += 2
    found = None
    for _ in range(n):
        _, ni, di, ac = struct.unpack('>HHHH', data[pos:pos + 8]); pos += 8
        for _ in range(ac):
            an, al = struct.unpack('>HI', data[pos:pos + 6])
            if want and utf(ni) == want[0] and utf(di) == want[1] and utf(an) == 'Code':
                found = pos + 6
            pos += 6 + al
    return pos, found


pos, _ = skip_members(pos)
pos, code_at = skip_members(pos, (method_name, method_desc))
p = code_at
max_stack, max_locals, code_len = struct.unpack('>HHI', data[p:p + 8]); p += 8
code = data[p:p + code_len]; p += code_len
(el,) = struct.unpack('>H', data[p:p + 2]); p += 2 + 8 * el
(ac,) = struct.unpack('>H', data[p:p + 2]); p += 2
lines = []
for _ in range(ac):
    an, al = struct.unpack('>HI', data[p:p + 6])
    if utf(an) == 'LineNumberTable':
        (n,) = struct.unpack('>H', data[p + 6:p + 8])
        for k in range(n):
            lines.append(struct.unpack('>HH', data[p + 8 + 4 * k:p + 12 + 4 * k]))
    p += 6 + al
lines.sort()


def line_of(pc):
    cur = None
    for start, ln in lines:
        if start <= pc:
            cur = ln
    return cur


# operand lengths of the opcodes that occur in ordinary Kotlin code
LEN = {0x10: 1, 0x11: 2, 0x12: 1, 0x13: 2, 0x14: 2, 0x15: 1, 0x16: 1, 0x17: 1, 0x18: 1, 0x19: 1,
       0x36: 1, 0x37: 1, 0x38: 1, 0x39: 1, 0x3a: 1, 0x84: 2, 0xa9: 1, 0xb2: 2, 0xb3: 2, 0xb4: 2, 0xb5: 2,
       0xb6: 2, 0xb7: 2, 0xb8: 2, 0xb9: 4, 0xba: 4, 0xbb: 2, 0xbc: 1, 0xbd: 2, 0xc0: 2, 0xc1: 2, 0xc5: 3,
       0xc6: 2, 0xc7: 2, 0xc8: 4, 0xc9: 4}
for op in range(0x99, 0xa9):
    LEN[op] = 2
NAMES = {0xb6: 'invokevirtual', 0xb7: 'invokespecial', 0xb8: 'invokestatic', 0xb9: 'invokeinterface',
         0xc0: 'checkcast', 0xbf: 'athrow', 0xc6: 'ifnull', 0xc7: 'ifnonnull', 0xb4: 'getfield', 0xbb: 'new'}
pc = 0
while pc < len(code):
    op = code[pc]
    if op in (0xaa, 0xab):
        raise SystemExit('switch not supported')
    n = LEN.get(op, 0)
    if op in NAMES:
        arg = ''
        if op in (0xb6, 0xb7, 0xb8, 0xb9, 0xc0, 0xb4, 0xbb):
            arg = name(struct.unpack('>H', code[pc + 1:pc + 3])[0])
        print('line %s pc %d %s %s' % (line_of(pc), pc, NAMES[op], arg))
    pc += 1 + n
