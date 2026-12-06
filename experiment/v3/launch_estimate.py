#!/usr/bin/env python3
"""Expected model calls, tokens and wall time of the confirmatory run, from the pilot's per-run numbers. No network.

    python3 experiment/v3/launch_estimate.py --scores results/v3/pilot-scores.jsonl --traces traces/v3/pilot \
        --tasks 570 --reps 1 --parallel 32 --compile-calls-per-task 1 --out results/v3/launch-estimate.md

Calls per run are MasDrift's own count plus the reviewer's calls (from the trace). Wall time assumes `parallel` runs at a time
at the pilot's mean seconds per run, so it is an estimate of the order of magnitude: the endpoint's speed under more concurrency is
the unknown the pilot cannot settle.
"""
import argparse
import json
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import analyze_v3 as an  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scores", required=True)
    ap.add_argument("--traces", nargs="+", required=True)
    ap.add_argument("--config", default="deepseek-lead")
    ap.add_argument("--tasks", type=int, required=True)
    ap.add_argument("--reps", type=int, required=True)
    ap.add_argument("--reps-by-arm", nargs="*", help="e.g. A=1 S=1 B=2 C=2")
    ap.add_argument("--parallel", type=int, required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    reps_by_arm = {a: args.reps for a in an.ARMS}
    for item in args.reps_by_arm or []:
        arm, _, n = item.partition("=")
        reps_by_arm[arm] = int(n)
    rows = [r for r in an.load_scores(args.scores) if r["config"] == args.config and r["status"] == "ok"]
    lines = ["# Expected size of the confirmatory run", "",
             "From the pilot (configuration `%s`): %d tasks, repetitions per arm %s = %d runs, %d at a time." % (
                 args.config, args.tasks, reps_by_arm, args.tasks * sum(reps_by_arm.values()), args.parallel), "",
             "| arm | model calls / run | tokens / run | mean wall seconds / run (pilot, 12 at a time) | runs | calls | tokens |", "|---|---|---|---|---|---|---|"]
    total_calls = total_tokens = total_wall = 0.0
    for arm in an.ARMS:
        ar = [r for r in rows if r["arm"] == arm]
        if not ar:
            continue
        calls, toks, walls = [], [], []
        for r in ar:
            rs = an.review_stats(an.relay_trace(args.traces, r)) if arm in ("B", "C") else {"reviewer_calls": 0, "reviewer_tokens": 0}
            calls.append((r.get("model_calls") or 0) + rs["reviewer_calls"])
            toks.append((r.get("tokens") or 0) + rs["reviewer_tokens"])
            meta = os.path.join(an.runs_io.run_dirs(args.traces)[r["run_id"]], "attempt%d" % r["final_attempt"], "meta.json")
            walls.append(json.load(open(meta))["wall_seconds"])
        runs = args.tasks * reps_by_arm[arm]
        lines.append("| %s | %.1f | %.0f | %.0f | %d | %.0f | %.1fM |" % (an.ARM_NAMES[arm], np.mean(calls), np.mean(toks), np.mean(walls), runs,
                                                                         runs * np.mean(calls), runs * np.mean(toks) / 1e6))
        total_calls += runs * np.mean(calls)
        total_tokens += runs * np.mean(toks)
        total_wall += runs * np.mean(walls)
    lines += ["", "Compiling the contracts adds one call per task (%d calls, several thousand reasoning tokens each)." % args.tasks, "",
              "Total: about %.0f model calls and %.0fM tokens. Wall time at %d runs at a time: about %.1f hours (sum of run times %.0f hours / %d)." % (
                  total_calls + args.tasks, total_tokens / 1e6, args.parallel, total_wall / args.parallel / 3600, total_wall / 3600, args.parallel)]
    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
