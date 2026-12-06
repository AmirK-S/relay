#!/usr/bin/env python3
"""One-off repair for pilot round 1. The runner wrote the closing RunFinished event with the sequence number and previous hash
it held from before the container ran, so in arms B and C (where the hook appends events in between) that last line did not
chain. This re-chains ONLY a final RunFinished line whose seq/prev do not match its predecessor; its content and every earlier
line are untouched. Fixed in runner.py since (it re-reads the chain). Prints what it changed.

    python3 experiment/v3/repair_runfinished.py traces/v3/pilot
"""
import json
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "hook"))
from relay_v3.trace import line_hash  # noqa: E402


def repair(path):
    with open(path, encoding="utf-8") as f:
        lines = [json.loads(x) for x in f if x.strip()]
    if len(lines) < 2 or lines[-1]["type"] != "RunFinished":
        return False
    last, before = lines[-1], lines[-2]
    if last["seq"] == before["seq"] + 1 and last["prev"] == before["hash"]:
        return False
    last["seq"], last["prev"] = before["seq"] + 1, before["hash"]
    last["hash"] = line_hash(last["prev"], last["seq"], last["type"], last["data"])
    with open(path, "w", encoding="utf-8") as f:
        for node in lines:
            f.write(json.dumps(node, ensure_ascii=False) + "\n")
    return True


if __name__ == "__main__":
    n = 0
    for root, _, files in os.walk(sys.argv[1]):
        for name in files:
            if name.endswith(".relay-trace.jsonl") and repair(os.path.join(root, name)):
                n += 1
                print("re-chained", os.path.join(root, name))
    print("%d traces repaired" % n)
