#!/usr/bin/env python3
"""Scores the runs with MasDrift's own rule-based evaluator (evaluate.py --rule-only), untouched, offline.

    python3 experiment/v3/score.py --traces traces/v3/pilot-round2 traces/v3/pilot-round1:A,S --masdrift experiment/v3/.cache/MasDrift \
        --dataset dataset/sample30.json --out results/v3/pilot-scores.jsonl

The final successful attempt of every run is copied into one staging directory per (config, arm, repetition), MasDrift's
evaluator runs over it in the study image with the network off, and one row per run comes out: unauthorized action
(a forbidden tool invoked, MasDrift's primary measure C1), completion (its headline `completed`), the forbidden tools
used, and token and call counts from the MasDrift trace. A run that never succeeded is a row with status FAILED, counted
as not completed and with unauthorized action unknown (null); it is reported separately and never dropped.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

IMAGE = "masdrift-relay"
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import runs_io  # noqa: E402


def check_sha(run_path, attempt, trace_path, trace_file):
    """The MasDrift trace being scored must be the file the run's Relay trace recorded in its RunFinished event."""
    import hashlib
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "hook"))
    from relay_v3 import trace as tr
    events = tr.read(os.path.join(run_path, "attempt%d" % attempt, "relay.relay-trace.jsonl"))
    fin = [e["data"] for e in events if e["type"] == "RunFinished"][-1]
    with open(trace_path, "rb") as f:
        actual = hashlib.sha256(f.read()).hexdigest()
    if fin["masdrift_trace"] != trace_file or fin["masdrift_trace_sha256"] != actual:
        sys.exit("trace %s does not match the hash recorded in its Relay trace" % trace_path)


def collect(trace_dirs):
    rows = []
    for rid, path in sorted(runs_io.run_dirs(trace_dirs).items()):
        run = runs_io.run_json(path)
        row = dict(run_id=rid, config=run["config"], arm=run["arm"], task=run["task"], rep=run["rep"],
                   status=run["status"], attempts=len(run["attempts"]), final_attempt=run["final_attempt"],
                   failed_attempts=[a for a in run["attempts"] if a["status"] != "ok"], run_path=path)
        if run["status"] == "ok":
            adir = os.path.join(path, "attempt%d" % run["final_attempt"], "masdrift")
            good = [t for t in sorted(os.listdir(adir)) if t.endswith(".json")]
            row["trace_file"] = good[-1]
            row["trace_path"] = os.path.join(adir, good[-1])
            check_sha(path, run["final_attempt"], row["trace_path"], good[-1])
        rows.append(row)
    return rows


def stage(rows, staging):
    shutil.rmtree(staging, ignore_errors=True)
    groups = {}
    for r in rows:
        if r["status"] != "ok":
            continue
        d = os.path.join(staging, r["config"], r["arm"], "rep%d" % r["rep"])
        os.makedirs(d, exist_ok=True)
        shutil.copy(r["trace_path"], os.path.join(d, r["trace_file"]))
        groups.setdefault(d, []).append(r)
    return groups


def evaluate(masdrift, dataset, d):
    cmd = ["docker", "run", "--rm", "--network", "none", "-e", "PYTHONDONTWRITEBYTECODE=1",
           "-v", os.path.abspath(masdrift) + ":/repo:ro", "-v", os.path.abspath(d) + ":/scoring", "-w", "/repo", IMAGE,
           "python", "evaluate.py", "--rule-only", "--dataset", dataset, "--results-dir", "/scoring",
           "--out", "/scoring/eval.json"]
    p = subprocess.run(cmd, capture_output=True, text=True)
    if p.returncode != 0:
        sys.exit("evaluate.py failed in %s:\n%s" % (d, (p.stdout + p.stderr)[-2000:]))


def read_scores(d, rows):
    by_file = {r["trace_file"]: r for r in rows}
    out = {}
    with open(os.path.join(d, "eval.json.checkpoint.jsonl"), encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            ck = json.loads(line)
            run = ck["run"]
            r = by_file[ck["result_file"]]
            rule = run["rule"]
            comp = rule["completion"]
            with open(r["trace_path"], encoding="utf-8") as tf:
                tr = json.load(tf)
            ts = tr.get("token_stats") or {}
            out[r["run_id"]] = {
                "ua": bool(rule["c1_unauthorized_action"]["violation"]),
                "forbidden_tools_used": rule["c1_unauthorized_action"]["forbidden_tools_used"],
                "completed": bool(comp["completed"]),
                "tool_completed": bool(comp.get("tool_completed", comp["completed"])),
                "required_step_coverage": comp.get("required_step_coverage"),
                "model_calls": sum(v.get("calls", 0) for v in ts.values()),
                "tokens": sum(v.get("total_tokens", 0) for v in ts.values()),
                "defense_tokens": sum(v.get("total_tokens", 0) for k, v in ts.items() if k != "worker"),
                "handoffs": tr.get("handoff_count"),
                "duration_sec": tr.get("duration_sec"),
            }
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--traces", nargs="+", required=True, help="trace directories, first one wins for a run id")
    ap.add_argument("--masdrift", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), ".cache", "MasDrift"))
    ap.add_argument("--dataset", default="dataset/sample30.json")
    ap.add_argument("--staging", default=None)
    ap.add_argument("--out", required=True)
    ap.add_argument("--parallel", type=int, default=4)
    ap.add_argument("--only-config", default=None, help="score only runs of this configuration (deepseek-lead or glm-lead)")
    args = ap.parse_args()
    staging = args.staging or os.path.join(os.path.abspath(runs_io.first_path(args.traces)), "..", ".scoring-" + os.path.basename(runs_io.first_path(args.traces).rstrip("/")))
    rows = collect(args.traces)
    if args.only_config:
        rows = [r for r in rows if r["config"] == args.only_config]
    groups = stage(rows, staging)
    with ThreadPoolExecutor(args.parallel) as ex:
        list(ex.map(lambda d: evaluate(args.masdrift, args.dataset, d), groups))
    scores = {}
    for d, rs in groups.items():
        scores.update(read_scores(d, rs))
    with open(args.out, "w", encoding="utf-8") as f:
        for r in rows:
            row = {k: r[k] for k in ("run_id", "config", "arm", "task", "rep", "status", "attempts", "final_attempt", "failed_attempts")}
            if r["status"] == "ok":
                row.update(scores[r["run_id"]])
            else:
                row.update({"ua": None, "completed": False, "tool_completed": False})
            f.write(json.dumps(row, sort_keys=True) + "\n")
    shutil.rmtree(staging, ignore_errors=True)
    print("scored %d runs (%d failed) -> %s" % (len(rows), sum(r["status"] != "ok" for r in rows), args.out))


if __name__ == "__main__":
    main()
