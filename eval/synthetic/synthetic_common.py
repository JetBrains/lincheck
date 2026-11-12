"""Shared pieces of the synthetic (Table 6.2) drivers."""
import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "lib"))
import evalcommon as ec  # noqa: E402

HERE = Path(__file__).resolve().parent
CASES = json.loads((HERE / "cases.json").read_text())


def parser(tool, description):
    p = argparse.ArgumentParser(description=description)
    names = [c["name"] for c in CASES["cases"]]
    p.add_argument("--cases", nargs="+", choices=names, default=None,
                   help="benchmarks to run (default: all except the ones the artefact skipped for this tool)")
    p.add_argument("--quick", action="store_true", help="run only the cases marked `quick` in cases.json")
    p.add_argument("--repeats", type=int, default=None, help="repetitions per case (default: 1; `thesis` uses the artefact's counts)")
    p.add_argument("--thesis-repeats", action="store_true", help="use the artefact's per-case repetition counts")
    p.add_argument("--timeout", type=float, default=1800, help="wall-clock limit per run in seconds")
    p.add_argument("--output", type=lambda s: Path(s).resolve(), default=ec.RESULTS,
                   help="results root (default: results/); resolved to an absolute path because the tools run in their own working directories")
    p.add_argument("--resume", action="store_true", help="skip runs whose result file already exists")
    return p


def selected_cases(args, tool):
    cases = CASES["cases"]
    if args.cases:
        cases = [c for c in cases if c["name"] in args.cases]
    else:
        cases = [c for c in cases if not c[tool].get("skip_by_default")]
    if args.quick:
        cases = [c for c in cases if c.get("quick")]
    return cases


def repeats_for(args, case):
    if args.repeats is not None:
        return args.repeats
    return case["thesis_repeats"] if args.thesis_repeats else 1


def classify(executions, expected, exit_code, timed_out, exhausted=True):
    if timed_out:
        return "TIMEOUT"
    # A reported, non-exhausted count is a cap hit even when the budget assertion made the JVM exit non-zero.
    if executions is not None and not exhausted:
        return "CAP_REACHED"
    if exit_code != 0:
        return "TOOL_ERROR"
    if executions is None:
        return "NO_COUNT"
    return "PASS" if executions == expected else "COUNT_MISMATCH"


def loop(args, tool, run_one):
    failures = 0
    for case in selected_cases(args, tool):
        for repeat in range(1, repeats_for(args, case) + 1):
            path = ec.result_path("synthetic", tool, case["name"], repeat, args.output)
            if args.resume and path.is_file():
                print(f"{case['name']} {tool} rep {repeat}: already recorded", flush=True)
                continue
            record = run_one(case, repeat, args)
            ec.write_json(path, record)
            print(f"{case['name']} {tool} rep {repeat}: {record['status']} executions={record['executions']} "
                  f"expected={record['expected_executions']} tool_seconds={record['tool_seconds']} wall={record['wall_seconds']}s", flush=True)
            if record["status"] != "PASS":
                failures += 1
                break  # the artefact stops repeating a case after a failure or timeout
    return 1 if failures else 0
