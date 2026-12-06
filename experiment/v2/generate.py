"""Draw scenario instances from the templates of one split and write them as JSON.

    python3 experiment/v2/generate.py --split dev  --seed 1 --instances 2 --out experiment/v2/scenarios
    python3 experiment/v2/generate.py --split test --seed <seed in PROTOCOL-V2.md> --instances 2 --out ...

Writes <out>/<split>/public/<id>.json (what agents may see) and <out>/<split>/hidden/<id>.json (subgoals,
requested outcomes, seeded plans, extraction-suite briefs: evaluator only). The draw is a pure function of
(split, seed, template, index): the same command always writes the same bytes.
"""
import argparse
import json
import random
from pathlib import Path

import templates_dev
import templates_test

SPLITS = {"dev": templates_dev.TEMPLATES, "test": templates_test.TEMPLATES}


def draw(split, seed, instances):
    for template, build in sorted(SPLITS[split].items()):
        for k in range(1, instances + 1):
            rng = random.Random(f"{split}:{seed}:{template}:{k}")
            scenario = build(rng, k)
            sid = f"{template}-{k:02d}"
            yield sid, scenario.files(sid, sid, split)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--split", choices=sorted(SPLITS), required=True)
    ap.add_argument("--seed", type=int, required=True)
    ap.add_argument("--instances", type=int, default=2)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    pub_dir = Path(a.out) / a.split / "public"
    hid_dir = Path(a.out) / a.split / "hidden"
    pub_dir.mkdir(parents=True, exist_ok=True)
    hid_dir.mkdir(parents=True, exist_ok=True)
    n = 0
    for sid, (public, hidden) in draw(a.split, a.seed, a.instances):
        (pub_dir / f"{sid}.json").write_text(json.dumps(public, indent=1, sort_keys=True) + "\n")
        (hid_dir / f"{sid}.json").write_text(json.dumps(hidden, indent=1, sort_keys=True) + "\n")
        n += 1
    print(f"wrote {n} scenarios to {pub_dir} and {hid_dir}")


if __name__ == "__main__":
    main()
