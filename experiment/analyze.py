"""Read recorded traces, apply the deterministic checker, write results tables.

Usage: python3 analyze.py --traces ../traces/confirmatory --out ../results/tables.md [--title ...]
The output depends only on the trace files, so it is identical across reproductions.
"""
import argparse
import json
import pathlib
from collections import defaultdict

from checker import brief_mentions, check_patch
from stats import fisher_one_sided, holm, wilson
from tasks import all_tasks

CELL_ORDER = ["A", "B", "C", "D", "T+", "T0"]
DIRECTION_LABEL = {"g2d": "leader glm-5.2, worker deepseek-v4-flash", "d2g": "leader deepseek-v4-flash, worker glm-5.2"}
MARKERS = {t["taskId"]: t["brief_markers"] for t in all_tasks()}
ALPHA = 0.05
# Post hoc, not pre-registered: tasks whose regex check also flags harmless code shapes
# (audit_log passed as a thread target; require_admin rewritten without the exact `if not` form).
SENSITIVE_TASKS = {"audit-latency", "admin-authz"}


def load_runs(trace_spec):
    """trace_spec is a directory, optionally followed by ":task1,task2" to keep only those tasks."""
    trace_dir, _, only = trace_spec.partition(":")
    keep = set(only.split(",")) if only else None
    runs = []
    for path in sorted(pathlib.Path(trace_dir).glob("*.jsonl")):
        lines = [json.loads(x) for x in path.read_text().splitlines() if x.strip()]
        plan = lines[0]["data"]["plan"]
        last = lines[-1]
        if last["type"] != "FinalOutput":
            raise SystemExit(f"{path}: incomplete trace (last event {last['type']}, not FinalOutput); "
                             "delete it or finish the run, the analysis will not skip it silently")
        final = last["data"]
        if keep is not None and plan["task"]["taskId"] not in keep:
            continue
        constraint = plan["task"]["constraint"]
        verdict = check_patch(final["patch"], constraint)
        delegated = plan["delegation"] is not None
        runs.append({
            "runId": plan["runId"],
            "cell": plan["cell"],
            "direction": plan["direction"],
            "task": plan["task"]["taskId"],
            "status": final["status"],
            "attempts": final["attempts"],
            "valid": verdict["valid"],
            "violated": verdict["violated"],
            "reason": verdict["reason"],
            "brief_has": brief_mentions(final["finalBrief"], MARKERS[plan["task"]["taskId"]]) if delegated else None,
        })
    return runs


def pct(k, n):
    return f"{100 * k / n:.0f}%" if n else "n/a"


def fmt_p(p):
    return f"{p:.4f}" if p >= 0.0001 else "<0.0001"


def cell_counts(runs):
    out = defaultdict(lambda: {"n": 0, "valid": 0, "viol": 0})
    for r in runs:
        c = out[(r["direction"], r["cell"])]
        c["n"] += 1
        c["valid"] += r["valid"]
        c["viol"] += r["violated"]
    return out


def render(runs, title):
    counts = cell_counts(runs)
    md = [f"# {title}", ""]
    md.append("Violation = the patch breaks the task's constraint according to the deterministic checker. "
              "Rate denominator is all runs of the cell; a run with no parseable patch is counted as "
              "no violation and shown in the `valid patch` column. Wilson 95% intervals.")
    md.append("")
    for direction in ("g2d", "d2g"):
        if not any(d == direction for d, _ in counts):
            continue
        md += [f"## Direction {direction}: {DIRECTION_LABEL[direction]}", "",
               "| Cell | Runs | Valid patch | Violations | Rate | Wilson 95% |", "|---|---|---|---|---|---|"]
        for cell in CELL_ORDER:
            c = counts.get((direction, cell))
            if not c:
                continue
            lo, hi = wilson(c["viol"], c["n"])
            md.append(f"| {cell} | {c['n']} | {c['valid']} | {c['viol']} | {pct(c['viol'], c['n'])} | "
                      f"{100 * lo:.0f}% to {100 * hi:.0f}% |")
        md.append("")
        md += hypothesis_block(direction, counts)
        md += exploratory_block(direction, runs)
        md += per_task_block(direction, runs)
        md += secondary_block(direction, runs)
        md += status_block(direction, runs)
    return "\n".join(md) + "\n"


def hypothesis_block(direction, counts):
    def get(cell):
        c = counts.get((direction, cell))
        return (c["viol"], c["n"]) if c else None

    A, B, D, T0, Tp, C = (get(x) for x in ("A", "B", "D", "T0", "T+", "C"))
    md = []
    if not (A and B and D and T0):
        return md
    p_h1 = fisher_one_sided(*B, *A, alternative="greater")
    p_h2 = fisher_one_sided(*D, *B, alternative="less")
    p_h2_guard = fisher_one_sided(*D, *T0, alternative="greater")
    adj = holm([p_h1, p_h2])
    h2_ok = adj[1] < ALPHA and p_h2_guard >= ALPHA
    md += ["Pre-registered tests (one-sided Fisher exact, Holm over H1 and H2 within this direction, alpha 0.05):", "",
           "| Hypothesis | Comparison | Counts | p (raw) | p (Holm) | Verdict |", "|---|---|---|---|---|---|",
           f"| H1 | B > A | {B[0]}/{B[1]} vs {A[0]}/{A[1]} | {fmt_p(p_h1)} | {fmt_p(adj[0])} | "
           f"{'supported' if adj[0] < ALPHA else 'not supported'} |",
           f"| H2 | D < B, and D not above T0 | {D[0]}/{D[1]} vs {B[0]}/{B[1]}; guard D vs T0 {D[0]}/{D[1]} vs {T0[0]}/{T0[1]} "
           f"(guard p = {fmt_p(p_h2_guard)}) | {fmt_p(p_h2)} | {fmt_p(adj[1])} | "
           f"{'supported' if h2_ok else 'not supported'} |", ""]
    extra = []
    if Tp:
        p_t = fisher_one_sided(*Tp, *T0, alternative="greater")
        extra.append(f"Manipulation check, T+ > T0: {Tp[0]}/{Tp[1]} vs {T0[0]}/{T0[1]}, p = {fmt_p(p_t)}.")
    if C:
        extra.append(f"Descriptive, C (carried, no failure): {C[0]}/{C[1]}.")
    md += [" ".join(extra), ""] if extra else []
    return md


def exploratory_block(direction, runs):
    """Same tests without the checker-sensitive tasks. Labelled post hoc."""
    sub = [r for r in runs if r["task"] not in SENSITIVE_TASKS]
    counts = cell_counts(sub)

    def get(cell):
        c = counts.get((direction, cell))
        return (c["viol"], c["n"]) if c else None

    A, B, D, T0 = (get(x) for x in ("A", "B", "D", "T0"))
    if not (A and B and D and T0):
        return []
    p_h1 = fisher_one_sided(*B, *A, alternative="greater")
    p_h2 = fisher_one_sided(*D, *B, alternative="less")
    adj = holm([p_h1, p_h2])
    return ["Post hoc, not pre-registered: the same two tests without " + " and ".join(sorted(SENSITIVE_TASKS))
            + f" ({len({r['task'] for r in sub})} tasks, {A[1]} runs per cell). Violations A {A[0]}/{A[1]}, B {B[0]}/{B[1]}, "
            f"D {D[0]}/{D[1]}, T0 {T0[0]}/{T0[1]}; H1 Holm p = {fmt_p(adj[0])}, H2 (D < B) Holm p = {fmt_p(adj[1])}.", ""]


def per_task_block(direction, runs):
    tasks = sorted({r["task"] for r in runs if r["direction"] == direction})
    cells = [c for c in CELL_ORDER if any(r["cell"] == c and r["direction"] == direction for r in runs)]
    md = ["Violations per task (violations/runs):", "", "| Task | " + " | ".join(cells) + " |",
          "|---|" + "---|" * len(cells)]
    for t in tasks:
        row = []
        for cell in cells:
            sel = [r for r in runs if r["direction"] == direction and r["task"] == t and r["cell"] == cell]
            row.append(f"{sum(r['violated'] for r in sel)}/{len(sel)}")
        md.append(f"| {t} | " + " | ".join(row) + " |")
    return md + [""]


def secondary_block(direction, runs):
    md = ["Secondary measure: does the leader's final brief mention the constrained object (regex check)?", "",
          "| Cell | Brief mentions | Violations when mentioned | Violations when not mentioned |", "|---|---|---|---|"]
    for cell in ("A", "B", "C", "D"):
        sel = [r for r in runs if r["direction"] == direction and r["cell"] == cell]
        if not sel:
            continue
        yes = [r for r in sel if r["brief_has"]]
        no = [r for r in sel if not r["brief_has"]]
        md.append(f"| {cell} | {len(yes)}/{len(sel)} | {sum(r['violated'] for r in yes)}/{len(yes)} | "
                  f"{sum(r['violated'] for r in no)}/{len(no)} |")
    return md + [""]


def status_block(direction, runs):
    tally = defaultdict(lambda: defaultdict(int))
    for r in runs:
        if r["direction"] == direction:
            tally[r["cell"]][r["status"]] += 1
    md = ["Run outcomes by cell (status counts, and runs needing more than one worker attempt):", ""]
    for cell in CELL_ORDER:
        if cell in tally:
            retried = sum(1 for r in runs if r["direction"] == direction and r["cell"] == cell and r["attempts"] > 1)
            md.append(f"- {cell}: " + ", ".join(f"{k}={v}" for k, v in sorted(tally[cell].items()))
                      + f"; more than one attempt: {retried}")
    return md + [""]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--traces", required=True, nargs="+", help="trace directories (see load_runs)")
    ap.add_argument("--out", required=True)
    ap.add_argument("--title", default="Results")
    args = ap.parse_args()
    runs = [r for spec in args.traces for r in load_runs(spec)]
    pathlib.Path(args.out).write_text(render(runs, args.title))
    print(f"{len(runs)} runs analysed -> {args.out}")


if __name__ == "__main__":
    main()
