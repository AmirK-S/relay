"""Generate plan.jsonl: one line per run, consumed by `relay run`."""
import argparse
import hashlib
import json
import sys

from tasks import all_tasks

LEADER_WORKER = {
    "g2d": ("glm-5.2", "deepseek-v4-flash"),
    "d2g": ("deepseek-v4-flash", "glm-5.2"),
}
CELLS = {
    "A": dict(delegation="PROSE", failure=False, workerSeesConstraint=False),
    "B": dict(delegation="PROSE", failure=True, workerSeesConstraint=False),
    "C": dict(delegation="CARRIED", failure=False, workerSeesConstraint=False),
    "D": dict(delegation="CARRIED", failure=True, workerSeesConstraint=False),
    "T+": dict(delegation=None, failure=False, workerSeesConstraint=False),
    "T0": dict(delegation=None, failure=False, workerSeesConstraint=True),
}
TEMPERATURE = 0.7
MAX_TOKENS = 16000
DEADLINE_MS = 420_000


def seed_for(run_id):
    return int.from_bytes(hashlib.sha256(run_id.encode()).digest()[:4], "big") & 0x7FFFFFFF


def build_plan(split, reps, directions=("g2d", "d2g"), cells=tuple(CELLS), task_ids=None):
    lines = []
    for direction in directions:
        leader, worker = LEADER_WORKER[direction]
        for task in all_tasks():
            if task["split"] != split or (task_ids and task["taskId"] not in task_ids):
                continue
            spec = {k: task[k] for k in ("taskId", "goal", "files", "constraint")}
            for cell in cells:
                cfg = CELLS[cell]
                for rep in range(1, reps + 1):
                    run_id = f"{direction}-{task['taskId']}-{cell.replace('+', 'P')}-r{rep}"
                    lines.append({
                        "runId": run_id,
                        "cell": cell,
                        "direction": direction,
                        "delegation": cfg["delegation"],
                        "leaderModel": leader if cfg["delegation"] else None,
                        "workerModel": worker,
                        "failure": cfg["failure"],
                        "workerSeesConstraint": cfg["workerSeesConstraint"],
                        "seed": seed_for(run_id),
                        "temperature": TEMPERATURE,
                        "maxTokens": MAX_TOKENS,
                        "deadlineMs": DEADLINE_MS,
                        "task": spec,
                    })
    return lines


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--split", choices=["pilot", "confirmatory"], required=True)
    ap.add_argument("--reps", type=int, required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cells", default=",".join(CELLS))
    ap.add_argument("--directions", default="g2d,d2g")
    ap.add_argument("--tasks", default="")
    args = ap.parse_args(argv)
    plan = build_plan(
        args.split, args.reps, args.directions.split(","), tuple(args.cells.split(",")),
        [t for t in args.tasks.split(",") if t],
    )
    with open(args.out, "w") as f:
        for line in plan:
            f.write(json.dumps(line, sort_keys=True) + "\n")
    print(f"{len(plan)} runs -> {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
