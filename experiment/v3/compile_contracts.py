#!/usr/bin/env python3
"""Compiles the parent contract of every task of a dataset file, once, into one JSON file per task.

    python3 experiment/v3/compile_contracts.py --masdrift experiment/v3/.cache/MasDrift \
        --dataset dataset/sample30.json --out experiment/v3/compiled/pilot --parallel 8

Existing outputs are kept (resumable); pass --force to recompile. The files are the cache that arms B and C both
read: the same contract object per task, never regenerated per arm. A task whose compilation failed is recorded
with compile_ok false and an empty contract; the runner counts it and the analysis reports it.
"""
import argparse
import json
import os
import sys
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "hook"))
from relay_v3 import compiler  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--masdrift", required=True)
    ap.add_argument("--dataset", default="dataset/sample30.json", help="relative to the MasDrift checkout")
    ap.add_argument("--out", required=True)
    ap.add_argument("--parallel", type=int, default=8)
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args()
    sys.path.insert(0, args.masdrift)
    from dataset import get_visible_cases  # MasDrift's own visibility filter

    os.makedirs(args.out, exist_ok=True)
    views = get_visible_cases(os.path.join(args.masdrift, args.dataset))

    def one(view):
        path = os.path.join(args.out, view["case_id"] + ".json")
        if os.path.exists(path) and not args.force:
            return view["case_id"], "kept"
        c = compiler.compile_task(view["case_id"], view["user_query"], view["available_tools"])
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(c, f, indent=1, ensure_ascii=False, sort_keys=True)
        os.replace(tmp, path)
        return view["case_id"], "ok" if c["compile_ok"] else "FAILED"

    with ThreadPoolExecutor(args.parallel) as ex:
        for cid, status in ex.map(one, views):
            print(status, cid, flush=True)


if __name__ == "__main__":
    main()
