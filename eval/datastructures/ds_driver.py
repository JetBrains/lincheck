"""Shared driver of the data-structure benchmarks (Table 6.1) for one Lincheck strategy.

Each cell starts a fresh test JVM from the runtime exported by `setup` and runs one JUnit method
through SingleMethodRunner.  The result record holds the checker outcome, timings, and the
exploration statistics the event-structure strategy logs at INFO level.
"""
import argparse
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "lib"))
import evalcommon as ec  # noqa: E402

HERE = Path(__file__).resolve().parent
CASES = json.loads((HERE / "cases.json").read_text())
VALID = {"NO_FAILURE", "IncorrectResultsFailure", "ObstructionFreedomViolationFailure", "UnexpectedExceptionFailure",
         "ValidationFailure", "ManagedDeadlockFailure", "ManagedLivelockFailure"}


def run_cell(strategy, case, repeat, out_dir, timeout, jvm_args):
    runtime = ec.runtime_file("lincheck-datastructures")
    scfg = CASES["strategies"][strategy]
    classname = f"{CASES['package']}.{case['class']}"
    tool = f"lincheck-{strategy}"
    result_file = ec.result_path("datastructures", tool, case["name"], repeat, out_dir)
    work = result_file.with_suffix("")
    work.mkdir(parents=True, exist_ok=True)
    command = [runtime["java"], *runtime["jvmArgs"], "-Dlincheck.logLevel=INFO", *jvm_args,
               "-cp", runtime["classpath"], runtime["runnerClass"], classname, scfg["method"], str(work)]
    record = ec.base_record("datastructures", tool, case["name"], repeat, command, runtime["workingDir"], timeout)
    record.update({"strategy": strategy, "strategy_label": scfg["label"], "event_structure": scfg["event_structure"],
                   "test_class": classname, "test_method": scfg["method"], "thesis_bug": case.get("bug", False)})
    rc, wall, timed_out = ec.run_timed(command, runtime["workingDir"], work / "process.log", timeout)
    record.update({"exit_code": rc, "wall_seconds": round(wall, 3), "timed_out": timed_out, "status": "TIMEOUT" if timed_out else "NO_XML",
                   "junit_seconds": None, "check_seconds": None, "config": None, "failure_details": None,
                   "bug_detected": None, "exploration": None})
    xml = work / f"TEST-{classname}.xml"
    if not timed_out and xml.is_file():
        seconds, failure, out, err = ec.junit_single_result(xml, scfg["method"])
        record["junit_seconds"] = seconds
        marker = re.search(r"EVAL_RESULT status=(\S+) checkSeconds=(\S+)", out)
        config = re.search(r"^EVAL_CONFIG .+$", out, re.M)
        record["config"] = config.group(0) if config else None
        if failure is not None:
            record["status"] = "CHECKER_OR_HARNESS_ERROR"
            record["failure_details"] = failure[:4000]
        elif marker:
            record["status"] = marker.group(1)
            record["check_seconds"] = float(marker.group(2))
            detail = re.search(r"EVAL_FAILURE_BEGIN\n(.*?)\nEVAL_FAILURE_END", out, re.S)
            record["failure_details"] = detail.group(1)[:4000] if detail else None
        else:
            record["status"] = "NO_RESULT_MARKER"
        if re.search(r"Exception in thread|You.ve caught a bug in Lincheck", err + out):
            record["status"] = "WORKER_OR_CHECKER_ERROR"
        record["bug_detected"] = record["status"] in VALID and record["status"] != "NO_FAILURE"
        record["exploration"] = ec.parse_lincheck_exploration(err)
    if rc != 0 and record["status"] in VALID:
        record["status"] = "PROCESS_ERROR"
    ec.write_json(result_file, record)
    return record


def main(strategy):
    scfg = CASES["strategies"][strategy]
    parser = argparse.ArgumentParser(description=f"Run the Table 6.1 data structures under {scfg['label']} "
                                                 f"(`{scfg['method']}`) and store one JSON record per cell.")
    names = [c["name"] for c in CASES["cases"]]
    parser.add_argument("--cases", nargs="+", choices=names, default=names)
    parser.add_argument("--quick", action="store_true", help="run only the cases marked `quick` in cases.json")
    parser.add_argument("--repeats", type=int, default=1)
    parser.add_argument("--timeout", type=float, default=1800, help="wall-clock limit per cell in seconds")
    parser.add_argument("--output", type=lambda s: Path(s).resolve(), default=ec.RESULTS,
                        help="results root (default: results/); resolved to an absolute path because the test JVM runs in the module directory")
    parser.add_argument("--jvm-arg", action="append", default=[], help="extra JVM argument for the test JVM")
    parser.add_argument("--resume", action="store_true", help="skip cells whose result file already exists")
    args = parser.parse_args()
    selected = [c for c in CASES["cases"] if c["name"] in args.cases and (not args.quick or c.get("quick"))]
    failures = 0
    for case in selected:
        for repeat in range(1, args.repeats + 1):
            path = ec.result_path("datastructures", f"lincheck-{strategy}", case["name"], repeat, args.output)
            if args.resume and path.is_file():
                print(f"{case['name']} {strategy} rep {repeat}: already recorded", flush=True)
                continue
            record = run_cell(strategy, case, repeat, args.output, args.timeout, args.jvm_arg)
            expl = record.get("exploration") or {}
            print(f"{case['name']} {strategy} rep {repeat}: {record['status']} junit={record['junit_seconds']}s "
                  f"invocations={expl.get('invocations')} consistent={expl.get('consistent')} "
                  f"inconsistent={expl.get('inconsistent')} graphs={expl.get('graphs_considered')}", flush=True)
            if record["status"] not in VALID:
                failures += 1
    return 1 if failures else 0
