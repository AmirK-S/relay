"""Finds run directories across several trace directories. A phase can be built from rounds: `--traces round2 round1` means a
run id found in round2 is taken from there, and only the ids it lacks are taken from round1 (for example arms A and S, which do
not depend on the contract and were not repeated). Every directory is kept as committed; nothing is copied."""
import functools
import json
import os


def run_dirs(trace_dirs):
    return _run_dirs(tuple(trace_dirs))


@functools.lru_cache(maxsize=8)
def _run_dirs(trace_dirs):
    found = {}
    for d in trace_dirs:
        runs = os.path.join(d, "runs")
        if not os.path.isdir(runs):
            continue
        for rid in sorted(os.listdir(runs)):
            if rid not in found and os.path.exists(os.path.join(runs, rid, "run.json")):
                found[rid] = os.path.join(runs, rid)
    return found


def run_json(path):
    with open(os.path.join(path, "run.json"), encoding="utf-8") as f:
        return json.load(f)
