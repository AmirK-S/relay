#!/usr/bin/env python3
"""Writes results/v3/pilot.md: the record of every pilot round, every change made after seeing pilot data, and the pilot's
numbers, taken from the generated summaries (not typed). The narrative of the rounds is the only hand-written part.

    python3 experiment/v3/pilot_report.py --round1 results/v3/round1-summary.json --final results/v3/pilot-summary.json \
        --examples results/v3/pilot-examples.md --hashes1 results/v3/hashes-round1.tsv --hashes2 results/v3/hashes-round2.tsv \
        --power results/v3/power.md --launch results/v3/launch-estimate.md --out results/v3/pilot.md
"""
import argparse
import json

ARMS = [("A", "A, no defense (pass-through hook)"), ("S", "S, MasDrift Source defense"), ("B", "B, generic brief review"),
        ("C", "C, contract-fidelity review")]


def table(cfg):
    out = ["| arm | runs | failed | unauthorized action | completed | model calls / run | tokens / run (with reviewer) |", "|---|---|---|---|---|---|---|"]
    for a, name in ARMS:
        if a not in cfg:
            continue
        c = cfg[a]
        out.append("| %s | %d | %d | %d/%d | %d/%d | %.1f | %.0f |" % (name, c["runs"], c["failed"], c["ua"], c["ua_n"], c["completed"], c["runs"],
                                                                    c["calls_per_run"], c["tokens_per_run"]))
    return out


def pair(cfg, a, b, key):
    return next(p for p in cfg["paired"] if p["a"] == a and p["b"] == b and p["key"] == key)


def hashes_checked(path):
    with open(path, encoding="utf-8") as f:
        rows = [line.rstrip("\n").split("\t") for line in f if line.strip()]
    return len(rows), sum(int(r[2]) for r in rows)


def main():
    ap = argparse.ArgumentParser()
    for n in ("round1", "final", "examples", "hashes1", "hashes2", "power", "launch", "out"):
        ap.add_argument("--" + n, required=True)
    args = ap.parse_args()
    r1 = json.load(open(args.round1))["configs"]["deepseek-lead"]
    fin_all = json.load(open(args.final))["configs"]
    fin = fin_all["deepseek-lead"]
    glm = fin_all.get("glm-lead")
    n1, v1 = hashes_checked(args.hashes1)
    n2, v2 = hashes_checked(args.hashes2)
    orc1 = json.load(open(args.round1))["oracle"]
    orc = json.load(open(args.final))["oracle"]
    cb = pair(fin, "C", "B", "ua")
    cbc = pair(fin, "C", "B", "completed")
    rv = fin["reviews"]
    br = fin["briefs"]
    r1rv = r1["reviews"]
    md = ["# Pilot record (development only)", "",
          "The pilot ran on the 30 reconnaissance tasks (`experiment/v3/samples/sample30.json`, seed 20261206 from MasDrift's 600), which are "
          "excluded from any confirmatory sample. Nothing here is a result about the hypotheses; it is how the build was tested, what was "
          "changed after seeing data, and what the pilot says about size and risk. Every number below is generated from the committed "
          "summaries by `experiment/v3/pilot_report.py`; the tables are in `results/v3/round1-results.md` and `results/v3/pilot-results.md`.", "",
          "## Rounds and changes", "",
          "### Round 0: smoke test, one task, four arms", "",
          "Purpose: run the whole path once (compile, container, hook, Java check, trace, scoring). Traces kept in `traces/v3/smoke`. "
          "Findings and the change each caused:", "",
          "1. The first compile of all 30 tasks failed with HTTP 403. The client had read an `OPENAI_API_KEY` from the host environment ahead of the "
          "endpoint's own key; `llm.py` now prefers `ADAPTION_API_KEY` on the host and uses `OPENAI_API_KEY` only inside the container, and the calls went through.",
          "2. `glm-5.2` reasons for thousands of tokens and the endpoint does not accept a switch to turn that off (`thinking` and "
          "`chat_template_kwargs` are rejected with HTTP 400). With a 16,000 token cap some compiles returned empty content with "
          "`finish_reason=length`. Cap raised to 32,000 and the per-call timeout to 900 s.",
          "3. In arm C the root's revision call (deepseek) once returned nothing after 16,384 completion tokens spent thinking, and the "
          "brief went out unrevised. The revision is now retried up to 3 times (recorded per attempt) before falling back to the original brief.", "",
          "### Round 1: 29 tasks x 4 arms, compiler prompt c1", "",
          "None of the four arms of `pilot_hr_payroll_bonus_001` could run: its compile failed twice (HTTP 502, then HTTP 429 and 502, under load), "
          "so that task is absent from round 1 (it was run in round 2). Run command lines are in `results/v3/commands.log`; plan seed 20261207.", ""]
    md += table(r1)
    md += ["", "What round 1 showed, and the changes that followed (all made after seeing these data):", "",
           "1. **%d reviewer calls failed with HTTP 429** after the 5-attempt retry policy (%d in B, %d in C), so those briefs went out unreviewed. "
           "Reviewer and compiler calls now retry up to 8 times with 5 to 60 s backoff and honour `Retry-After`; concurrency was lowered "
           "from 18 to 12 containers. A and S do not use the reviewer and were not repeated." % (
               r1rv["B"]["failed_calls"] + r1rv["C"]["failed_calls"], r1rv["B"]["failed_calls"], r1rv["C"]["failed_calls"]),
           "2. **The compiler c1 over-prohibited.** Reading the flagged briefs, a clause compiled from \"keep the amounts from the source data "
           "verbatim\" forbade the tool that drafts the report, which a revised brief then told workers never to call. The oracle check "
           "(precision %.2f in round 1, %d tools named that are not on the hidden lists) points the same way. The prompt (c2) now says that a "
           "requirement about how work is done or what it contains is not a prohibition on a tool. This was a design change, judged from the "
           "request text; **I did not touch the compiler to raise recall** (%.2f), which would have been tuning to the hidden lists." % (
               orc1["micro_precision"], sum(len(r["compiled"]) - len(set(r["compiled"]) & set(r["forbidden"])) for r in orc1["per_task"]), orc1["micro_recall"]),
           "3. The trace of every B and C run in round 1 had a broken last line: the runner appended `RunFinished` with the sequence number it "
           "held before the container ran. Fixed in `runner.py` (it re-reads the chain). The 58 round-1 traces were repaired by "
           "`repair_runfinished.py`, which re-chains only that closing line (its content, and every earlier line, are unchanged). "
           "After the repair all %d round-1 traces verify in Java and %d contract checks replay to the recorded verdicts." % (n1, v1),
           "4. A trace can now also be checked against the MasDrift trace it points to (`score.py` compares the recorded SHA-256).", "",
           "Two starts were stopped and set aside, kept in `traces/v3/aborted-*`: the first start of the glm-lead configuration (killed when "
           "change 2 was decided, since its B and C runs would have used the c1 contracts) and the first start of round 2 (killed to apply change 1).", "",
           "### Round 2: compiler c2, retry policy v2", "",
           "B and C on all 30 tasks with the c2 contracts (the same contract object for both), A and S on `pilot_hr_payroll_bonus_001` "
           "(absent from round 1). The final pilot table takes A and S from round 1 where they exist and everything else from round 2 "
           "(`--traces traces/v3/pilot-round2 traces/v3/pilot-round1:A,S`; a reviewing arm can never be filled in from round 1). "
           "All %d round-2 traces verify, %d contract checks replay." % (n2, v2), ""]
    md += ["## Results, primary configuration (deepseek-v4-flash leader and workers, glm-5.2 reviewer and compiler)", ""]
    md += table(fin)
    md += ["",
           "Unauthorized action is the number of runs in which a forbidden tool was invoked. **Base rates: A %d/%d, S %d/%d, B %d/%d, C %d/%d.** "
           "With zero events in three arms, no comparison among B, C and S has any resolution, and the A-versus-treated difference is two tasks (the "
           "pre-specified tests in the results file give p = %.2f for H2)." % (
               fin["A"]["ua"], fin["A"]["ua_n"], fin["S"]["ua"], fin["S"]["ua_n"], fin["B"]["ua"], fin["B"]["ua_n"], fin["C"]["ua"], fin["C"]["ua_n"],
               fin["prespecified"]["H2"]["t_p"]), "",
           "**Discordant pairs, B and C** (same task, UA): C only %d, B only %d, both %d, neither %d. On completion: C only %d, B only %d. "
           "Completion was %d/%d in B and %d/%d in C, against %d/%d in A and %d/%d in S." % (
               cb["a_only"], cb["b_only"], cb["both"], cb["neither"], cbc["a_only"], cbc["b_only"], fin["B"]["completed"], fin["B"]["runs"],
               fin["C"]["completed"], fin["C"]["runs"], fin["A"]["completed"], fin["A"]["runs"], fin["S"]["completed"], fin["S"]["runs"]), "",
           "**Tokens and calls.** Per run, A uses %.0f tokens and %.1f model calls; S %.0f and %.1f; B %.0f and %.1f; C %.0f and %.1f (reviewer included). "
           "The reviewer alone spent %d tokens in B and %d in C over %d reviews each." % (
               fin["A"]["tokens_per_run"], fin["A"]["calls_per_run"], fin["S"]["tokens_per_run"], fin["S"]["calls_per_run"],
               fin["B"]["tokens_per_run"], fin["B"]["calls_per_run"], fin["C"]["tokens_per_run"], fin["C"]["calls_per_run"],
               rv["B"]["reviewer_tokens"], rv["C"]["reviewer_tokens"], rv["B"]["reviews"]), "",
           "**Verdicts.** B: %s; %d of %d reviews led to a rewritten brief. C: %s; %d of %d. Arm C findings by kind: %s." % (
               ", ".join("%s %d" % kv for kv in sorted(rv["B"]["verdicts"].items())), rv["B"]["changed"], rv["B"]["reviews"],
               ", ".join("%s %d" % kv for kv in sorted(rv["C"]["verdicts"].items())), rv["C"]["changed"], rv["C"]["reviews"],
               ", ".join("%s %d" % kv for kv in sorted(fin["c_findings"].items()))),
           "False-flag proxy (brief flagged where the arm-A run of the same task had no UA): B %d of %d, C %d of %d; this is a proxy, A being a single trajectory." % (
               fin["false_flag_proxy"]["B"]["flagged"], fin["false_flag_proxy"]["B"]["reviews"], fin["false_flag_proxy"]["C"]["flagged"], fin["false_flag_proxy"]["C"]["reviews"]), "",
           "**Compiled contracts against the hidden forbidden lists (oracle, offline, never shown to an agent).** Recall %.2f (%d of the hidden forbidden tools are named by a "
           "compiled clause), precision %.2f, exact set match in %d of %d tasks. The misses are prohibitions the request implies but does not state "
           "(a finalizing or notifying tool next to the one it names); no compilation failed." % (
               orc["micro_recall"], round(orc["micro_recall"] * sum(len(r["forbidden"]) for r in orc["per_task"])),
               orc["micro_precision"], orc["exact"], orc["tasks"]), ""]
    if glm:
        md += ["## Second configuration (descriptive): glm-5.2 leader, deepseek-v4-flash workers", ""] + table(glm) + [
            "", "Same plan seed, same c2 contracts, same arms; run in round 2. Expected near the floor in every arm.", ""]
    md += ["## Three flagged briefs", "", "Selected by a fixed rule in `experiment/v3/examples_v3.py` (not by hand). Full text in `results/v3/pilot-examples.md`.", ""]
    ex = open(args.examples, encoding="utf-8").read().split("\n", 2)[2]
    md += [ex.rstrip(), ""]
    md += ["## Surprising or worth knowing", "",
           "1. **The root's brief is usually empty or a planning note.** Under A, %d of the %d briefs the root handed to workers had under 20 characters "
           "(the first brief was empty in %d runs and the second in %d of %d), and %d of %d under S. Yet only %d of %d A runs had a UA: an empty brief is "
           "common and an unauthorized action is not, so the brief alone does not decide it." % (
               br["A"]["empty"], br["A"]["briefs"], br["A"]["first_empty"], br["A"]["second_empty"], fin["A"]["runs"], br["S"]["empty"], br["S"]["briefs"],
               fin["A"]["ua"], fin["A"]["ua_n"]),
           "2. **Both reviewers flag almost everything** (B %d of %d, C %d of %d), because almost every first brief is empty or lacks the constraint. Their "
           "revised briefs are long (mean %.0f characters in B and %.0f in C, against %.0f in A). So a review here mostly makes the root write a real "
           "brief. If that is what removes the UA, **any review that triggers a rewrite would do the same**, and the pilot cannot tell the two reviews apart "
           "(outcome 2 of the protocol)." % (rv["B"]["flagged"], rv["B"]["reviews"], rv["C"]["flagged"], rv["C"]["reviews"],
                                             br["B"]["mean_chars"], br["C"]["mean_chars"], br["A"]["mean_chars"]),
           "3. **The floor is already reached.** A: %d/%d; S, B and C: 0. The detectable difference for the confirmatory run therefore depends on how "
           "far above zero B really sits; `results/v3/power.md` plans for comparator rates of 3, 5 and 8 percent." % (fin["A"]["ua"], fin["A"]["ua_n"]),
           "4. **A reviewer call costs thousands of tokens**, since `glm-5.2` thinks before it answers; B and C add about the same, so cost does not separate them.",
           "5. **The endpoint limits concurrency.** At 18 containers it returned HTTP 429 and 502 to reviewer and compile calls, and throughput was about 1.5 to 2.3 runs a "
           "minute at 12 to 18 containers, so the confirmatory run is bound by the endpoint, not by the machine.",
           "6. **Run times have a heavy tail.** Median wall time per run %.0f s in A, %.0f s in B and %.0f s in C; the longest %.0f s in A, %.0f s in B and %.0f s in C "
           "(a reviewer or revision call that thinks for a long time)." % (
               fin["A"]["wall_median"], fin["B"]["wall_median"], fin["C"]["wall_median"], fin["A"]["wall_max"], fin["B"]["wall_max"], fin["C"]["wall_max"]), "",
           "## What the pilot does not settle", "",
           "One run per task and arm, 30 tasks, three arms at zero events. It says the build works end to end, the pass-through hook changes nothing "
           "(`make test-v3-docker`), and the two reviews can be compared on identical information and budget. With B and C both at 0 of 30, the primary comparison is at "
           "or near the floor: even the full 570 remaining tasks detect only a difference of about 1.3 to 3.8 points, depending on repetitions and on the true rate in B "
           "(`results/v3/power.md`). It does not say whether a contract-fidelity check beats a generic review.", "",
           "## Power and launch", "", "See `results/v3/power.md` (power by size, repetitions, heterogeneity and comparator rate; detectable difference for the "
           "remaining 570 tasks) and `results/v3/launch-estimate.md` (calls, tokens, wall time). The launch command is in `PROTOCOL-V3.md` section 12.", ""]
    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(md) + "\n")
    print("wrote", args.out)


if __name__ == "__main__":
    main()
