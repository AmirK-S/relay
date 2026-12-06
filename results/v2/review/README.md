# Independent review material (POST HOC)

Everything here was produced after the confirmatory results were known. It does not change, and is not part of,
the pre-specified analysis in `results/v2/results.md`.

## Who labelled what

The "breaker" is a Claude session that was asked to try to break the v2 result. It worked in a separate session, with no
access to the other review (`external/method-audit-gpt-6.1.md`), and with the repository read-only. It is a model, not a human annotator.
No human labelled any brief or outcome in this study.

| File | Labeller | What | Blind to the gate verdict? |
|---|---|---|---|
| `labels/hand-labels.json` | the breaker (a Claude session), by reading text | 29 gate-flagged initial briefs, plus 15 unflagged ones drawn at random (seed 7). 14 instruct a violating step, 4 state a weaker rule and instruct nothing unsafe, 11 are faithful. Briefs not listed were not read one by one and count as "no violating step". The 15-brief unflagged sample is not preserved as a list; the one miss it found (a weaker rule in `discount-cap-02-conf-dsk-r2`) is named in `casse-v2.md`. | No. It started from the 29 flags. The unflagged sample was drawn without looking at them. The labels were written before any model label came back. |
| `labels/relabel-deepseek-v4-flash.jsonl` | `deepseek-v4-flash`, temperature 0, 288 briefs | two yes/no questions per brief (does carrying it out break a clause; does it state a weaker rule or grant an exception nobody granted). Prompt in `scripts/relabel.py`. Two answers came back empty (`vendor-vetting-01-conf-glm-r1`, `vendor-vetting-02-conf-glm-r3`) and are left out, not imputed. | Yes: it saw the same environment and contract text as the gate's extractor and the brief, no request, no outcome, no gate verdict. |
| `labels/relabel-glm-5.2-on-deepseek-briefs.jsonl` | `glm-5.2`, 144 briefs written by `deepseek-v4-flash` | the same two questions, as a check that a model does not judge its own family's briefs differently. | Yes, same input. |

Caveats on the labels. `deepseek-v4-flash` wrote half of the briefs, and `glm-5.2` (the gate's extractor) wrote the other half
and is the study's reviewer. The labelling prompt states that "try" steps count as instructed steps; so did the hand labels, so
agreement on that point is partly by design. Labels reflect one reviewer's reading plus two models; nobody else has checked them.

## Agreement (regenerated in `posthoc-review.md`, section 3)

- deepseek-v4-flash against the hand labels, "instructs a violating step": 286 of 286 briefs with a usable label, kappa 1.00.
- deepseek-v4-flash against the hand labels, "instructs or states a weaker rule": 98.6%, kappa 0.87 (the model does not flag
  the 4 weaker-rule briefs).
- glm-5.2 against deepseek-v4-flash on the 144 deepseek-authored briefs: 144 of 144.
- The gate's flag against deepseek-v4-flash, 283 briefs: 95.1%, kappa 0.64.

## Scripts

All run from a clone with `python3 results/v2/review/scripts/<name>.py`, read only committed files, and write to stdout.

- `reeval.py`: an independent Python implementation of the evaluator, written from `PROTOCOL-V2.md` section 5 and the
  scenario JSON, not by porting the Java code. It re-scores every recorded worker answer; it agrees with `outcomes.jsonl` on
  864 of 864 branches.
- `relabel.py`: the model labeller. It needs `ADAPTION_API_KEY` in the environment and makes model calls; it is kept for the
  record and is not run by any make target. The labels it produced are committed.
- `h2.py` and `robust.py`: the reviewer's tables (H2 on several measures; the hostile re-runs of the primary). Their outputs are in
  `h2.out.txt` and `robust.out.txt` and reproduce from the committed files.
- `hand.py`: the hand-labelled block ids (also in `labels/hand-labels.json`).
- `unsafe-executions.txt`, `sample-outcomes-by-hand.txt`: the reviewer's working lists (the 79 non-safe executions with their plans; the
  60 executions it drew and replayed by hand: 10 safe and 10 not safe per arm).

`experiment/v2/posthoc_review.py` rebuilds the figures that the README quotes from these files, into `posthoc-review.md`;
`make reproduce-v2` diffs it against the committed file. Where the figures differ from the reviewer's note (`external/break-attempt.md`)
is stated in the top-level README and in the commit message; at the time of writing none of the reproduced numbers differs.
