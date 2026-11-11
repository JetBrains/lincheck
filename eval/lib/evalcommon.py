"""Shared helpers for the evaluation scripts: configuration, paths, process control, result records."""
import json
import os
import platform
import shutil
import signal
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CONFIG = ROOT / "config" / "tools.json"
TOOLS = ROOT / "tools"
SOURCES = TOOLS / "src"
RUNTIME = TOOLS / "runtime"
RESULTS = ROOT / "results"


def load_config():
    return json.loads(CONFIG.read_text())


def utc_now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def write_json(path, data):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, sort_keys=False) + "\n")


def read_json(path):
    return json.loads(Path(path).read_text())


def runtime_file(name):
    path = RUNTIME / f"{name}.json"
    if not path.is_file():
        raise SystemExit(f"Missing {path}: run `./setup` first (tool `{name.split('-')[0]}`).")
    return read_json(path)


def provenance(tool):
    path = SOURCES / tool / "EVAL-PROVENANCE.json"
    return read_json(path) if path.is_file() else None


def host_info():
    def read(cmd):
        try:
            out = subprocess.run(cmd, capture_output=True, text=True, timeout=10)
            return (out.stdout + out.stderr).strip() if out.returncode == 0 else None
        except (OSError, subprocess.TimeoutExpired):
            return None
    cpu = None
    try:
        for line in Path("/proc/cpuinfo").read_text().splitlines():
            if line.startswith("model name"):
                cpu = line.split(":", 1)[1].strip()
                break
    except OSError:
        pass
    return {"platform": platform.platform(), "machine": platform.machine(), "cpu_model": cpu,
            "logical_cpus": os.cpu_count(), "kernel": read(["uname", "-r"])}


def run_timed(command, cwd, log_path, timeout, env=None, on_timeout=None):
    """Run a command in its own process group, tee output to a log, enforce a wall-clock timeout.

    Returns (returncode, wall_seconds, timed_out).  The log holds stdout and stderr interleaved.
    """
    log_path = Path(log_path)
    log_path.parent.mkdir(parents=True, exist_ok=True)
    full_env = dict(os.environ)
    if env:
        full_env.update(env)
    start = time.perf_counter()
    timed_out = False
    with log_path.open("w") as log:
        proc = subprocess.Popen(command, cwd=cwd, stdout=log, stderr=subprocess.STDOUT,
                                env=full_env, start_new_session=True)
        try:
            rc = proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            os.killpg(proc.pid, signal.SIGTERM)
            if on_timeout:
                on_timeout()
            try:
                rc = proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(proc.pid, signal.SIGKILL)
                rc = proc.wait()
    return rc, time.perf_counter() - start, timed_out


def base_record(suite, tool, case, repeat, command, cwd, timeout):
    return {"suite": suite, "tool": tool, "case": case, "repeat": repeat,
            "started_utc": utc_now(), "timeout_seconds": timeout,
            "command": [str(c) for c in command], "cwd": str(cwd),
            "host": host_info(), "tool_provenance": provenance(tool.split("-")[0])}


def result_path(suite, tool, case, repeat, results_dir=None):
    safe = case.replace("(", "_").replace(")", "").replace(" ", "")
    return Path(results_dir or RESULTS) / suite / tool / f"{safe}-rep{repeat}.json"


def existing_result(path):
    return read_json(path) if Path(path).is_file() else None


def which(program):
    return shutil.which(program)


# ---- Lincheck output parsing ----------------------------------------------------------------------
import re

RE_ITERATION = re.compile(r"Iteration finished: (\d+) invocations run")
RE_STATS_BLOCK = "Event structure exploration statistics:"
RE_STATS = {
    # Two label spellings: the older labels (`#Discarded invocations`, `execution graph`) and the
    # mirrored public commit 10e1c436 (`#Discarded early`, `exec graph`, `event struct`).
    "total_invocations": re.compile(r"#Total invocations\s*=\s*(\d+)"),
    "consistent": re.compile(r"#consistent\s*=\s*(\d+)"),
    "inconsistent": re.compile(r"#inconsistent\s*=\s*(\d+)"),
    "blocked": re.compile(r"#blocked\s*=\s*(\d+)"),
    "discarded": re.compile(r"#Discarded (?:invocations|early)\s*=\s*(\d+)"),
    "lock_violations": re.compile(r"#Lock\s+violations\s*=\s*(\d+)"),
    "atomicity_violations": re.compile(r"#Atom\.\s+violations\s*=\s*(\d+)"),
    "release_acquire_violations": re.compile(r"#RelAcq\s+violations\s*=\s*(\d+)"),
    "final_field_violations": re.compile(r"#Final\s+violations\s*=\s*(\d+)"),
    "sequential_consistency_violations": re.compile(r"#SeqCst\s+violations\s*=\s*(\d+)"),
    "sc_coherence_phase_violations": re.compile(r"#coher\.\s+phase\s*=\s*(\d+)"),
    "sc_replay_phase_violations": re.compile(r"#replay\s+phase\s*=\s*(\d+)"),
    "avg_execution_events": re.compile(r"#Events per exec(?:ution)? graph\s*\(avg\)\s*=\s*([\d.]+)"),
    "avg_event_structure_events": re.compile(r"#Events per event struct(?:ure)?\s*\(avg\)\s*=\s*([\d.]+)"),
    "max_execution_events": re.compile(r"#Events in exec(?:ution)? graph\s*\(max\)\s*=\s*(\d+)"),
    "max_event_structure_events": re.compile(r"#Events in event struct(?:ure)?\s*\(max\)\s*=\s*(\d+)"),
}


def parse_stats_block(text):
    """Parse one `EventStructureStrategy.Stats` printout; counters absent from older Lincheck are None."""
    block = {}
    for key, rx in RE_STATS.items():
        m = rx.search(text)
        block[key] = (float(m.group(1)) if key.startswith("avg") else int(m.group(1))) if m else None
    return block


def parse_lincheck_exploration(stderr_text):
    """Aggregate per-scenario INFO output of a Lincheck run.

    `Strategy.runIteration` logs the invocations run per scenario (any strategy);
    the event-structure strategy logs its `Stats` block when a scenario's strategy is closed.
    Returns totals over all scenarios, with None for counters the Lincheck revision does not print.
    """
    iterations = [int(m) for m in RE_ITERATION.findall(stderr_text)]
    blocks = [parse_stats_block(b) for b in stderr_text.split(RE_STATS_BLOCK)[1:]]
    blocks = [b for b in blocks if b["total_invocations"] is not None]
    agg = {"scenarios_logged": len(iterations), "invocations": sum(iterations) if iterations else None,
           "stats_blocks": len(blocks)}
    if not blocks:
        agg.update({k: None for k in ("graphs_total_invocations", "consistent", "inconsistent", "blocked",
                                       "discarded", "violations", "graphs_considered", "events")})
        return agg
    def total(key):
        vals = [b[key] for b in blocks]
        return None if any(v is None for v in vals) else sum(vals)
    agg["graphs_total_invocations"] = total("total_invocations")
    agg["consistent"] = total("consistent")
    agg["inconsistent"] = total("inconsistent")
    agg["blocked"] = total("blocked")
    agg["discarded"] = total("discarded")
    agg["violations"] = {k: total(k) for k in ("lock_violations", "atomicity_violations", "release_acquire_violations",
                                               "final_field_violations", "sequential_consistency_violations",
                                               "sc_coherence_phase_violations", "sc_replay_phase_violations")}
    agg["graphs_considered"] = (agg["graphs_total_invocations"] + agg["discarded"]
                                if agg["discarded"] is not None and agg["graphs_total_invocations"] is not None else None)
    if all(b["avg_execution_events"] is not None for b in blocks):
        n = sum(b["total_invocations"] for b in blocks)
        exec_sum = sum(b["avg_execution_events"] * b["total_invocations"] for b in blocks)
        es_sum = sum(b["avg_event_structure_events"] * b["total_invocations"] for b in blocks)
        agg["events"] = {
            "execution_events_sum": round(exec_sum), "event_structure_events_sum": round(es_sum),
            "avg_execution_events": exec_sum / n if n else None,
            "avg_event_structure_events": es_sum / n if n else None,
            "max_execution_events": max(b["max_execution_events"] for b in blocks),
            "max_event_structure_events": max(b["max_event_structure_events"] for b in blocks),
            "event_structure_to_execution_ratio": es_sum / exec_sum if exec_sum else None,
        }
    else:
        agg["events"] = None
    return agg


def junit_single_result(xml_path, method):
    """Read the one-method JUnit XML written by SingleMethodRunner: (seconds, failure_text, stdout, stderr)."""
    import xml.etree.ElementTree as ET
    suite = ET.parse(xml_path).getroot()
    testcase = next((tc for tc in suite.findall("testcase") if tc.get("name") == method), None)
    out = "\n".join(n.text or "" for n in suite.findall("system-out"))
    err = "\n".join(n.text or "" for n in suite.findall("system-err"))
    if testcase is None:
        return None, "testcase missing", out, err
    failure = testcase.find("failure")
    return float(testcase.get("time")), (failure.text or failure.get("message", "")) if failure is not None else None, out, err
