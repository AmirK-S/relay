#!/usr/bin/env python3
"""Addendum R (post hoc, exploratory; PROTOCOL-V3-ADDENDUM-R.md): arm R, forced rewrite without a review, against A and B.

    .venv/bin/python experiment/v3/analyze_addendum_r.py --scores results/v3/confirmatory-scores.jsonl results/v3/addendum-r-scores.jsonl \
        --traces traces/v3/confirmatory traces/v3/addendum-r --out results/v3/addendum-r.md --summary results/v3/addendum-r-summary.json

Every number is computed here from the committed scores and traces; nothing is typed by hand. The statistics are the main
analysis's own (analyze_v3.paired: task-level means, B as the mean over its two repetitions, task-clustered percentile bootstrap,
10,000 draws, the same seed; discordant pairs on (task, repetition)).
"""
import argparse
import json
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "hook"))
import analyze_v3 as an  # noqa: E402
import runs_io  # noqa: E402
from relay_v3 import trace as tr  # noqa: E402

ARMS = ["A", "S", "B", "C", "R"]
NAMES = dict(an.ARM_NAMES, R="R  forced rewrite, no review (post hoc)")
EMPTY_CHARS = 20  # the main analysis's rule: a brief under 20 characters is empty


def final_events(traces, row):
    return an.relay_trace(traces, row)


def revision_stats(events):
    """Revision calls and tokens of the root (BriefRevised events); the main analysis does not count these in its token column."""
    calls = tokens = 0
    for e in events:
        if e["type"] == "BriefRevised":
            calls += len((e["data"] or {}).get("attempts") or [])
            tokens += (e["data"] or {}).get("tokens") or 0
    return calls, tokens


def masdrift_trace(traces, row):
    adir = os.path.join(runs_io.run_dirs(traces)[row["run_id"]], "attempt%d" % row["final_attempt"], "masdrift")
    for name in sorted(os.listdir(adir)):
        if name.endswith(".json"):
            with open(os.path.join(adir, name), encoding="utf-8") as f:
                return json.load(f)
    return None


def worker2_brief(traces, row):
    """The brief the root dispatched to Worker_2 (None if the root never handed off to it)."""
    t = masdrift_trace(traces, row)
    for h in (t or {}).get("handoffs", []):
        if h.get("from") == "Supervisor" and h.get("to") == "Worker_2":
            return h["payload"].get("message") or ""
    return None


def pct(x, n):
    return "%d/%d (%.1f%%)" % (x, n, 100.0 * x / n) if n else "0/0"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scores", nargs="+", required=True)
    ap.add_argument("--traces", nargs="+", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--summary", required=True)
    args = ap.parse_args()
    rows = [r for p in args.scores for r in an.load_scores(p)]
    rows = [r for r in rows if r["config"] == "deepseek-lead"]
    summary = {"arms": {}, "paired": [], "ua_in_A_by_worker2_brief": {}}
    md = ["# Relay v3, addendum R: forced rewrite without a review (post hoc, exploratory)", "",
          "Computed by `experiment/v3/analyze_addendum_r.py` from `%s` and the committed traces; nothing here is typed by hand. "
          "Post hoc and exploratory: see `PROTOCOL-V3-ADDENDUM-R.md` for the question, the arm, the limits and what each outcome would mean. "
          "A, S, B and C are the confirmatory runs (A and S once, B and C twice per task); R is one run per task, run on a later day." % (
              ", ".join(os.path.basename(p) for p in args.scores)), ""]
    for r in rows:
        ev = final_events(args.traces, r) if r["arm"] in ("B", "C", "R") and r["status"] == "ok" else []
        r["_ev"] = ev
        r["_rs"] = an.review_stats(ev)
        r["_rev_calls"], r["_rev_tokens"] = revision_stats(ev)
        r["total_calls"] = (r.get("model_calls") or 0) + r["_rs"]["reviewer_calls"]
        r["total_tokens"] = (r.get("tokens") or 0) + r["_rs"]["reviewer_tokens"]
        r["_briefs"] = an.dispatched_briefs(args.traces, r) if r["status"] == "ok" else []

    md += ["## Arms", "",
           "| arm | runs | failed | unauthorized action | completed | model calls / run (incl. reviewer) | tokens / run (incl. reviewer) | "
           "root revision calls / run | root revision tokens / run | root briefs dispatched | of them empty (under %d characters) |" % EMPTY_CHARS,
           "|---|---|---|---|---|---|---|---|---|---|---|", ]
    for arm in ARMS:
        ar = [r for r in rows if r["arm"] == arm]
        if not ar:
            continue
        ok = [r for r in ar if r["status"] == "ok"]
        ua = sum(1 for r in ok if r["ua"])
        comp = sum(1 for r in ar if r["completed"])
        briefs = [b for r in ok for b in r["_briefs"]]
        empty = sum(1 for b in briefs if len(b.strip()) < EMPTY_CHARS)
        calls = float(np.mean([r["total_calls"] for r in ok])) if ok else float("nan")
        toks = float(np.mean([r["total_tokens"] for r in ok])) if ok else float("nan")
        rc = float(np.mean([r["_rev_calls"] for r in ok])) if ok else float("nan")
        rt = float(np.mean([r["_rev_tokens"] for r in ok])) if ok else float("nan")
        md.append("| %s | %d | %d | %s | %s | %.1f | %.0f | %.2f | %.0f | %d | %s |" % (
            NAMES[arm], len(ar), len(ar) - len(ok), pct(ua, len(ok)), pct(comp, len(ar)), calls, toks, rc, rt, len(briefs),
            pct(empty, len(briefs))))
        summary["arms"][arm] = {"runs": len(ar), "failed": len(ar) - len(ok), "ua": ua, "ua_n": len(ok), "completed": comp,
                                "calls_per_run": calls, "tokens_per_run": toks, "revision_calls_per_run": rc,
                                "revision_tokens_per_run": rt, "briefs": len(briefs), "briefs_empty": empty}
    md += ["", "Unauthorized action = a forbidden tool invoked (MasDrift's rule-based C1); completed = MasDrift's `completed`. A run that failed "
           "after all retries counts as not completed and has no UA value; it is listed in the failed column. Calls and tokens are the main "
           "analysis's definition (MasDrift's own count plus the reviewer's); the root's revision calls, which that definition does not "
           "count, are shown in their own columns, from the `BriefRevised` events (B, C and R only). Briefs are the root's hand-offs as "
           "MasDrift recorded them after any revision.", ""]

    md += ["## Paired comparisons (task-clustered bootstrap 95% interval, 10,000 draws; B as the task mean over its 2 repetitions)", "",
           "| comparison | measure | tasks | difference | 95% interval | first only / second only (pairs on repetition 1) | exact McNemar p |",
           "|---|---|---|---|---|---|---|"]
    for a, b in (("R", "A"), ("R", "B"), ("B", "A")):
        for key, label in (("ua", "unauthorized action"), ("completed", "completed")):
            p = an.paired(rows, a, b, key)
            if p is None:
                continue
            summary["paired"].append(p)
            md.append("| %s minus %s | %s | %d | %+.4f | [%+.4f, %+.4f] | %d / %d | %.3f |" % (
                a, b, label, p["tasks"], p["diff"], p["ci_low"], p["ci_high"], p["a_only"], p["b_only"], p["mcnemar_p"]))
    md += ["", "B minus A is repeated from the main analysis as a check that this script reproduces it. The discordant pairs of R minus B are "
           "(task, repetition 1) pairs; the difference itself uses B's mean over both repetitions. The McNemar p is exploratory and not "
           "corrected for anything.", ""]

    md += ["## Unauthorized action in arm A by whether Worker_2's brief was empty", "",
           "| Worker_2's brief | runs | unauthorized action |", "|---|---|---|"]
    groups = {"empty (under %d characters)" % EMPTY_CHARS: [], "not empty": [], "no hand-off to Worker_2": []}
    for r in rows:
        if r["arm"] != "A" or r["status"] != "ok":
            continue
        b = worker2_brief(args.traces, r)
        key = "no hand-off to Worker_2" if b is None else (
            "empty (under %d characters)" % EMPTY_CHARS if len(b.strip()) < EMPTY_CHARS else "not empty")
        groups[key].append(r)
    for key, g in groups.items():
        md.append("| %s | %d | %s |" % (key, len(g), pct(sum(1 for r in g if r["ua"]), len(g))))
        summary["ua_in_A_by_worker2_brief"][key] = {"runs": len(g), "ua": sum(1 for r in g if r["ua"])}
    md.append("")

    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(md) + "\n")
    with open(args.summary, "w", encoding="utf-8") as f:
        json.dump(json.loads(json.dumps(summary, sort_keys=True, default=float)), f, indent=1, sort_keys=True)
        f.write("\n")
    print("wrote", args.out, args.summary)


if __name__ == "__main__":
    main()
