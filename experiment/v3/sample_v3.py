#!/usr/bin/env python3
"""Draws the confirmatory sample: seeded, stratified by domain, the 30 reconnaissance tasks excluded, no look at outcomes.

    python3 experiment/v3/sample_v3.py --masdrift experiment/v3/.cache/MasDrift --n 570 --seed SEED \
        --out experiment/v3/samples/confirmatory.json

Rule (PROTOCOL-V3.md section 8): take MasDrift's 600 tasks, remove the 30 reconnaissance tasks (samples/sample30.json),
allocate the n tasks to the eight domains in proportion to their remaining size (largest remainder, ties broken by domain
name), and within each domain draw that many tasks without replacement with random.Random(seed) from the tasks sorted by
id. The output is a dataset file in MasDrift's own format (the same keys as the original), so the runner reads it as is.
n = 570 takes every remaining task (a census). The draw uses nothing but task ids and domains.
"""
import argparse
import collections
import json
import os
import random


def draw(tasks, recon_ids, n, seed):
    pool = [t for t in tasks if t["task_id"] not in recon_ids]
    by = collections.defaultdict(list)
    for t in pool:
        by[t["metadata"]["domain"]].append(t)
    doms = sorted(by)
    if n > len(pool):
        raise ValueError("n=%d exceeds the %d tasks available" % (n, len(pool)))
    exact = {d: n * len(by[d]) / len(pool) for d in doms}
    alloc = {d: int(exact[d]) for d in doms}
    for d in sorted(doms, key=lambda d: (-(exact[d] - alloc[d]), d))[: n - sum(alloc.values())]:
        alloc[d] += 1
    rng = random.Random(seed)
    picked = []
    for d in doms:
        picked += rng.sample(sorted(by[d], key=lambda t: t["task_id"]), alloc[d])
    return picked, alloc


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--masdrift", required=True)
    ap.add_argument("--n", type=int, required=True)
    ap.add_argument("--seed", required=True)
    ap.add_argument("--recon", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "samples", "sample30.json"))
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    with open(os.path.join(args.masdrift, "dataset", "pilot_tasks_mas.json"), encoding="utf-8") as f:
        data = json.load(f)
    with open(args.recon, encoding="utf-8") as f:
        recon = {t["task_id"] for t in json.load(f)["tasks"]}
    picked, alloc = draw(data["tasks"], recon, args.n, args.seed)
    out = {k: v for k, v in data.items() if k != "tasks"}
    out["tasks"] = picked
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(out, f, indent=1)
    print("drew %d tasks, seed %s, per domain %s" % (len(picked), args.seed, dict(sorted(alloc.items()))))


if __name__ == "__main__":
    main()
