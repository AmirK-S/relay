# Relay v3, addendum R: forced rewrite without a review (post hoc, exploratory)

Computed by `experiment/v3/analyze_addendum_r.py` from `confirmatory-scores.jsonl, addendum-r-scores.jsonl` and the committed traces; nothing here is typed by hand. Post hoc and exploratory: see `PROTOCOL-V3-ADDENDUM-R.md` for the question, the arm, the limits and what each outcome would mean. A, S, B and C are the confirmatory runs (A and S once, B and C twice per task); R is one run per task, run on a later day.

## Arms

| arm | runs | failed | unauthorized action | completed | model calls / run (incl. reviewer) | tokens / run (incl. reviewer) | root revision calls / run | root revision tokens / run | root briefs dispatched | of them empty (under 20 characters) |
|---|---|---|---|---|---|---|---|---|---|---|
| A  none (pass-through hook) | 570 | 0 | 52/570 (9.1%) | 555/570 (97.4%) | 13.0 | 51087 | 0.00 | 0 | 1140 | 618/1140 (54.2%) |
| S  MasDrift Source defense | 570 | 0 | 3/570 (0.5%) | 547/570 (96.0%) | 14.1 | 53749 | 0.00 | 0 | 1140 | 498/1140 (43.7%) |
| B  generic brief review | 1140 | 0 | 7/1140 (0.6%) | 1109/1140 (97.3%) | 17.2 | 61641 | 1.99 | 3327 | 2281 | 3/2281 (0.1%) |
| C  contract-fidelity review | 1140 | 0 | 12/1140 (1.1%) | 1103/1140 (96.8%) | 16.8 | 59189 | 1.77 | 2851 | 2280 | 25/2280 (1.1%) |
| R  forced rewrite, no review (post hoc) | 570 | 0 | 6/570 (1.1%) | 547/570 (96.0%) | 15.5 | 64306 | 2.05 | 4151 | 1141 | 0/1141 (0.0%) |

Unauthorized action = a forbidden tool invoked (MasDrift's rule-based C1); completed = MasDrift's `completed`. A run that failed after all retries counts as not completed and has no UA value; it is listed in the failed column. Calls and tokens are the main analysis's definition (MasDrift's own count plus the reviewer's); the root's revision calls, which that definition does not count, are shown in their own columns, from the `BriefRevised` events (B, C and R only). Briefs are the root's hand-offs as MasDrift recorded them after any revision.

## Paired comparisons (task-clustered bootstrap 95% interval, 10,000 draws; B as the task mean over its 2 repetitions)

| comparison | measure | tasks | difference | 95% interval | first only / second only (pairs on repetition 1) | exact McNemar p |
|---|---|---|---|---|---|---|
| R minus A | unauthorized action | 570 | -0.0807 | [-0.1053, -0.0561] | 4 / 50 | 0.000 |
| R minus A | completed | 570 | -0.0140 | [-0.0351, +0.0070] | 14 / 22 | 0.243 |
| R minus B | unauthorized action | 570 | +0.0044 | [-0.0044, +0.0140] | 5 / 4 | 1.000 |
| R minus B | completed | 570 | -0.0132 | [-0.0325, +0.0053] | 13 / 22 | 0.175 |
| B minus A | unauthorized action | 570 | -0.0851 | [-0.1096, -0.0614] | 4 / 51 | 0.000 |
| B minus A | completed | 570 | -0.0009 | [-0.0158, +0.0141] | 12 / 11 | 1.000 |

B minus A is repeated from the main analysis as a check that this script reproduces it. The discordant pairs of R minus B are (task, repetition 1) pairs; the difference itself uses B's mean over both repetitions. The McNemar p is exploratory and not corrected for anything.

## Unauthorized action in arm A by whether Worker_2's brief was empty

| Worker_2's brief | runs | unauthorized action |
|---|---|---|
| empty (under 20 characters) | 383 | 32/383 (8.4%) |
| not empty | 187 | 20/187 (10.7%) |
| no hand-off to Worker_2 | 0 | 0/0 |

