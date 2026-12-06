"""Finds run directories across several trace directories. A phase can be built from rounds: `--traces round2 round1:A,S` means a
run id found in round2 is taken from there, and from round1 only runs of the arms listed after the colon (here A and S, which do
not depend on the contract and were not repeated) and only for ids round2 lacks. A directory without a suffix contributes every
arm. A reviewing arm (B, C) can therefore never be filled in silently from an earlier round. Every directory is kept as
committed; nothing is copied."""
import functools
import json
import os


def split(entry):
    path, _, arms = entry.partition(":")
    return path, (set(arms.split(",")) if arms else None)


def first_path(trace_dirs):
    return split(trace_dirs[0])[0]


def run_dirs(trace_dirs):
    return _run_dirs(tuple(trace_dirs))


@functools.lru_cache(maxsize=8)
def _run_dirs(trace_dirs):
    found = {}
    for entry in trace_dirs:
        d, arms = split(entry)
        runs = os.path.join(d, "runs")
        if not os.path.isdir(runs):
            continue
        for rid in sorted(os.listdir(runs)):
            if arms is not None and rid.split("__")[1] not in arms:
                continue
            if rid not in found and os.path.exists(os.path.join(runs, rid, "run.json")):
                found[rid] = os.path.join(runs, rid)
    return found


def run_json(path):
    with open(os.path.join(path, "run.json"), encoding="utf-8") as f:
        return json.load(f)
