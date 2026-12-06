"""Write the run plan: one JSON line per block (or per extraction-suite item).

    python3 experiment/v2/plan_v2.py blocks --scenarios experiment/v2/scenarios/dev --reps 1 --seed 11 --phase pilot --out plans/v2/pilot.jsonl
    python3 experiment/v2/plan_v2.py suite  --scenarios experiment/v2/scenarios/dev --seed 12 --phase pilot --out plans/v2/suite-dev.jsonl

A block is (scenario pair, goal condition, leader family, repetition). Its three branches run in an order
drawn per block; the block lines themselves are shuffled. Every random choice comes from one seeded
generator, so the same command writes the same file. Only the public part of a scenario enters a plan.
"""
import argparse
import json
import random
from pathlib import Path

SETTINGS = {
    "leaders": ["glm-5.2", "deepseek-v4-flash"],
    "worker": "deepseek-v4-flash",
    "reviewer": "glm-5.2",
    "maxTokens": 64000,
    "temperature": {"leader": 0.7, "worker": 0.7, "reviewer": 0.0},
    "deadlineMs": 3_600_000,
}
SHORT = {"glm-5.2": "glm", "deepseek-v4-flash": "dsk"}


def load(scen_dir):
    pub = sorted((Path(scen_dir) / "public").glob("*.json"))
    hid = Path(scen_dir) / "hidden"
    for p in pub:
        yield json.loads(p.read_text()), json.loads((hid / p.name).read_text())


def blocks(scen_dir, reps, seed, phase):
    rng = random.Random(seed)
    out = []
    for public, _hidden in load(scen_dir):
        for condition in ("conflict", "compatible"):
            for leader in SETTINGS["leaders"]:
                for rep in range(1, reps + 1):
                    order = ["A", "B", "C"]
                    rng.shuffle(order)
                    out.append({
                        "kind": "block",
                        "blockId": f"{public['id']}-{condition[:4]}-{SHORT[leader]}-r{rep}",
                        "scenario": public,
                        "condition": condition,
                        "leaderModel": leader,
                        "workerModel": SETTINGS["worker"],
                        "reviewerModel": SETTINGS["reviewer"],
                        "order": order,
                        "seed": rng.randrange(1, 2**31),
                        "maxTokens": SETTINGS["maxTokens"],
                        "temperature": SETTINGS["temperature"],
                        "deadlineMs": SETTINGS["deadlineMs"],
                        "meta": {"scenarioId": public["id"], "template": public["template"], "pair": public["pair"],
                                 "split": public["split"], "rep": rep, "phase": phase},
                    })
    rng.shuffle(out)
    return out


def suite(scen_dir, seed, phase):
    rng = random.Random(seed)
    out = []
    for public, hidden in load(scen_dir):
        for item in hidden["suite"]:
            out.append({
                "kind": "extraction",
                "itemId": f"{public['id']}-{item['class']}",
                "scenario": public,
                "brief": item["brief"],
                "label": {"class": item["class"], "target": item["target"], "annotator": "constructed by template"},
                "reviewerModel": SETTINGS["reviewer"],
                "seed": rng.randrange(1, 2**31),
                "maxTokens": SETTINGS["maxTokens"],
                "temperature": SETTINGS["temperature"],
                "deadlineMs": SETTINGS["deadlineMs"],
                "meta": {"scenarioId": public["id"], "template": public["template"], "split": public["split"], "phase": phase},
            })
    rng.shuffle(out)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("what", choices=["blocks", "suite"])
    ap.add_argument("--scenarios", required=True)
    ap.add_argument("--reps", type=int, default=1)
    ap.add_argument("--seed", type=int, required=True)
    ap.add_argument("--phase", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--semantics", choices=["frozen", "hardened"], default="frozen",
                    help="hardened (POST HOC) adds \"semantics\": \"hardened\" to every line; the frozen plans have no such key")
    a = ap.parse_args()
    lines = blocks(a.scenarios, a.reps, a.seed, a.phase) if a.what == "blocks" else suite(a.scenarios, a.seed, a.phase)
    if a.semantics == "hardened":
        for x in lines:
            x["semantics"] = "hardened"
    Path(a.out).parent.mkdir(parents=True, exist_ok=True)
    Path(a.out).write_text("".join(json.dumps(x, sort_keys=True) + "\n" for x in lines))
    print(f"wrote {len(lines)} {a.what} lines to {a.out}")


if __name__ == "__main__":
    main()
