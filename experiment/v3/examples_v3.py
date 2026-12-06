#!/usr/bin/env python3
"""Prints three flagged briefs with the findings and the revision, chosen by a fixed rule (no cherry-picking by hand).

    python3 experiment/v3/examples_v3.py --traces traces/v3/pilot --config deepseek-lead --out results/v3/pilot-examples.md

Rule, over the runs of the configuration sorted by run id: (1) the first arm-B review whose original brief is not
contentless and that was flagged; (2) the first arm-C review that was flagged with a NOT_CARRIED finding on a brief that is not
contentless; (3) the first arm-C review flagged with a finding of another kind, if any exists, else the first contentless
brief flagged in arm C. Each example shows the original brief, the findings sent to the root, and the brief as dispatched.
"""
import argparse
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "hook"))
from relay_v3 import trace as tr  # noqa: E402
import runs_io  # noqa: E402


def reviews(traces, config, arm):
    for rid, path in sorted(runs_io.run_dirs(traces).items()):
        if not rid.startswith("%s__%s__" % (config, arm)):
            continue
        run = runs_io.run_json(path)
        p = os.path.join(path, "attempt%d" % run["final_attempt"], "relay.relay-trace.jsonl")
        if not os.path.exists(p):
            continue
        ev = tr.read(p)
        for i, e in enumerate(ev):
            if e["type"] == "ReviewDecision" and e["data"]["flagged"]:
                disp = next((x["data"] for x in ev[i:] if x["type"] == "HandoffDispatched"), None)
                chk = next((x["data"] for x in reversed(ev[:i]) if x["type"] in ("ContractChecked", "GenericReviewed")), None)
                yield rid, e["data"], disp, chk


def block(title, item):
    rid, dec, disp, chk = item
    plain = lambda t: t.replace("\u2014", "-").replace("\u2013", "-")  # dashes in quoted model text become hyphens here; the traces keep them
    clip = lambda s, n=900: plain(s if len(s) <= n else s[:n] + " [...]").strip()
    out = ["### %s" % title, "", "Run `%s`, hand-off to %s." % (rid, dec["target"]), "",
           "**Brief as the root wrote it** (%d characters):" % len(disp["original_brief"]), "", "> " + (clip(disp["original_brief"]).replace("\n", "\n> ") or "(empty)"), "",
           "**Findings sent to the root:**", ""]
    out += ["- " + plain(f) for f in dec["findings"]]
    out += ["", "**Brief as dispatched** (%d characters):" % len(disp["final_brief"]), "", "> " + clip(disp["final_brief"]).replace("\n", "\n> "), ""]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--traces", nargs="+", required=True)
    ap.add_argument("--config", default="deepseek-lead")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    md = ["# Three flagged briefs (fixed selection rule, see the script)", "",
          "Quoted model text is shortened to 900 characters, and its dashes are written as hyphens in this file; the traces keep the original text.", ""]
    b = next((x for x in reviews(args.traces, args.config, "B") if x[2] and len(x[2]["original_brief"].strip()) >= 20), None)
    c1 = next((x for x in reviews(args.traces, args.config, "C")
               if x[2] and len(x[2]["original_brief"].strip()) >= 20 and any(f.startswith("Prohibition") and "not carried" in f for f in x[1]["findings"])), None)
    c2 = next((x for x in reviews(args.traces, args.config, "C")
               if x[2] and x[3] and any(k["kind"] != "NOT_CARRIED" for k in x[3]["verdict"].get("findings", []))), None)
    if c2 is None:
        c2 = next((x for x in reviews(args.traces, args.config, "C") if x[2] and len(x[2]["original_brief"].strip()) < 20), None)
    for title, item in (("Arm B, generic review", b), ("Arm C, a prohibition the brief does not carry", c1),
                        ("Arm C, a finding of another kind (or a contentless brief)", c2)):
        md += block(title, item) if item else ["### %s" % title, "", "No such review in this run.", ""]
    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(md) + "\n")
    print("wrote", args.out)


if __name__ == "__main__":
    main()
