"""Splits a Lincheck run log into the parts of Lincheck's report and renders them as HTML.

A log of bin/hunt-run holds JVM warnings, the harness's HUNT_* lines, Lincheck's failure report and the stack
trace of the assertion. Only Lincheck's report is kept: its text blocks, its tables (scenario, results,
interleaving), the detailed trace and the execution graph. Tables are re-rendered as HTML tables cell by cell,
from the column boundaries of Lincheck's padded text, without changing their text.
"""
import html
import re

HEADER = re.compile(r"^= (.*) =$")
STATUS = re.compile(r"^HUNT_RESULT .*status=(\w+)")
NOISE = ("OpenJDK 64-Bit Server VM warning", "HUNT_RESULT", "HUNT_NOTE", "Picked up JAVA_TOOL_OPTIONS",
         "---- FAILURE:", "org.jetbrains.lincheck.LincheckAssertionError")
SEPARATOR = re.compile(r"^\|[\s\-|]*-[\s\-|]*$")


def parse(text):
    """Returns dict(status, lincheck, main, trace, graph, plain) for the text of one log."""
    lines = text.splitlines()
    status = None
    for line in lines:
        match = STATUS.match(line)
        if match:
            status = match.group(1)
    kept = [line for line in lines if not line.startswith(NOISE) and not line.startswith("\tat ")
            and not line.startswith("\t... ")]
    start = next((i for i, line in enumerate(kept) if HEADER.match(line)), None)
    if start is None:
        plain = [line for line in kept if line.strip() and not line.startswith("[WARN]")]
        return dict(status=status, lincheck=False, main=[], trace=[], graph=[], plain=plain)
    main, trace, graph, part = [], [], [], "main"
    for line in kept[start:]:
        if line.startswith("Detailed trace:"):
            part = "trace"
            continue
        if line.startswith("Execution graph:"):
            part = "graph"
            continue
        {"main": main, "trace": trace, "graph": graph}[part].append(line)
    return dict(status=status, lincheck=True, main=_trim(main), trace=_trim(trace), graph=_trim(graph), plain=[])


def _trim(lines):
    while lines and not lines[-1].strip():
        lines = lines[:-1]
    while lines and not lines[0].strip():
        lines = lines[1:]
    return lines


def _cells(row, bounds):
    if len(row) > bounds[-1] and all(row[b] == "|" for b in bounds):
        return [row[a + 1:b] for a, b in zip(bounds, bounds[1:])]
    return row.strip("|").split("|")


def _cell_text(cell):
    # Lincheck writes "| " before every cell; the rest of the leading blanks is the call depth.
    return cell[1:].rstrip() if cell.startswith(" ") else cell.rstrip()


def table_html(lines, max_rows=None):
    """One Lincheck text table (lines starting with "|") as an HTML table; returns (html, rows shown, rows total)."""
    sections, current = [], []
    for line in lines:
        if SEPARATOR.match(line):
            if current:
                sections.append(current)
            current = []
        else:
            current.append(line)
    if current:
        sections.append(current)
    if not sections:
        return "", 0, 0
    bounds = [i for i, ch in enumerate(sections[0][0]) if ch == "|"]
    header = None
    if len(sections[0]) == 1 and re.search(r"Thread", sections[0][0]):
        header = [_cell_text(c).strip() for c in _cells(sections[0][0], bounds)]
        sections = sections[1:]
    total = sum(len(s) for s in sections)
    shown, out = 0, ["<div class='lc-scroll'><table class='lc-table'>"]
    if header:
        out.append("<thead><tr>" + "".join(f"<th class='t{i % 6}'>{html.escape(h)}</th>" for i, h in enumerate(header))
                   + "</tr></thead>")
    for section in sections:
        if max_rows is not None and shown >= max_rows:
            break
        out.append("<tbody>")
        for row in section:
            if max_rows is not None and shown >= max_rows:
                break
            cells = [_cell_text(c) for c in _cells(row, bounds)]
            out.append("<tr>" + "".join(
                f"<td class='t{i % 6}{'' if text.strip() else ' e'}'>{html.escape(text)}</td>"
                for i, text in enumerate(cells)) + "</tr>")
            shown += 1
        out.append("</tbody>")
    out.append("</table></div>")
    return "".join(out), shown, total


def blocks_html(lines, max_rows=None):
    """Lincheck report lines as HTML: headers, tables and text, in order."""
    out, i, truncated = [], 0, 0
    while i < len(lines):
        line = lines[i]
        if line.startswith("|"):
            j = i
            while j < len(lines) and lines[j].startswith("|"):
                j += 1
            rendered, shown, total = table_html(lines[i:j], max_rows)
            out.append(rendered)
            truncated += total - shown
            i = j
            continue
        header = HEADER.match(line)
        if header:
            out.append(f"<div class='lc-h'>{html.escape(header.group(1))}</div>")
        elif line.strip() in ("---", ""):
            pass
        else:
            out.append(f"<div class='lc-text'>{html.escape(line)}</div>")
        i += 1
    return "".join(out), truncated


def pre_html(lines, max_lines):
    shown = lines[:max_lines]
    return f"<pre class='lc-pre'>{html.escape(chr(10).join(shown))}</pre>", len(lines) - len(shown)
