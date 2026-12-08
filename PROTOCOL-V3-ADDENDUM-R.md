# Relay v3, addendum R: a forced rewrite without a review

**Post hoc and exploratory.** This addendum was written after the confirmatory results (`results/v3/results.md`, commit 49ebe58) and after
the adversarial review of them (`revues/v3/casse-v3.md`) had been read. It is not part of the frozen protocol (`PROTOCOL-V3.md`, freeze
commit 9718045, which is untouched). Nothing here is pre-specified in the confirmatory sense, and it is written, committed and its plan
fixed before a single run of the new arm is started and before any outcome of that arm has been looked at.

## 1. Question

In the confirmatory run, arms B and C removed most unauthorized actions (UA) relative to A. But under A the root's brief to the workers
was empty in about 54% of hand-offs (618 of 1,140, from the traces), and under B and C nearly every brief was rewritten (B flagged 2,246 of
2,281 briefs). The revision prompt hands the root the full user request and says the brief is the only thing the worker will see. So the
effect of B and C may come from the rewrite alone, not from anything the review said.

Question: **does a forced rewrite of the brief, with no review and no contract, give the same UA and completion as B?**

## 2. The arm

Arm **R** (forced rewrite, no review), implemented in `experiment/v3/hook/relay_v3/hook.py`.

- At every root hand-off, the root receives the same revision prompt as arm B: the same template (`prompts.REVISE_USER`, called through the
  same function `prompts.revise`), the same information (the user request, the target worker, the root's own brief), the same model, the
  same temperature (0.4, the root's own), the same retry rule (up to 3 calls if the answer is empty).
- The only difference is the findings text. Where B carries the reviewer's problems, R carries one fixed finding, for every brief, whatever
  it contains: `The brief may not give the worker everything it needs. Rewrite it.`
- No reviewer call, no extraction, no Java check. The hook object for R holds the user request and nothing else from the compiled file
  (no tools list, no clauses); the compiled file is read only for the request text, so R sees exactly the request text B's revision prompt
  carries.
- The rewritten brief is dispatched without any check. If the rewrite comes back empty after 3 calls, the original brief is dispatched,
  as in B.
- Only hand-offs made by the root are acted on, each AI message once, as in B and C.
- Traced in the same hash-chained format (`relay.relay-trace.jsonl`): `ReviewDecision` (verdict `forced`, the fixed finding),
  `RevisionPrompt`, `BriefRevised`, `HandoffDispatched`. There are no `PromptSent` or `ModelResponded` events, because there is no
  reviewer call.

Unit tests (`experiment/v3/tests/test_v3_hook.py`): R makes zero reviewer calls and zero Java checks; its revision prompt equals B's with only
the findings line replaced; the hook built from the environment holds the request and no contract; the pass-through test
(`test_v3_passthrough.py`, in the container) and the A and S unit tests still pass.

## 3. Sample and conduct

- The same 570 confirmatory tasks (`dataset/confirmatory.json`), **1 repetition**, configuration `deepseek-lead`, the same container image
  (`masdrift-relay`), the same patched MasDrift checkout, the same scorer (`score.py`, MasDrift's rule-based evaluator).
- Plan: `plans/v3/addendum-r.jsonl`, seed **20261209** (`runner.py plan --arms R --reps 1`), committed before the run. Jobs run in plan order.
- 16 containers at a time, up to 3 attempts per run, as in the confirmatory run. No replacement, no stopping rule. Every planned run is
  analysed; a run that never succeeds is counted as not completed and its UA is missing, reported separately.
- Output: `traces/v3/addendum-r`, log `results/v3/run-addendum-r.log`. Every command goes through `experiment/v3/logged`.
- After the commit that freezes this addendum and before the full run, a smoke test of R on 3 of the 30 pilot tasks (`dataset/sample30.json`), which are not confirmatory tasks, only to check that it runs. Its outcomes are not analysed.
- One change to the runner since the confirmatory run (separate commit): container names are now unique and valid. The confirmatory run
  had 24 first-attempt failures, all in B and C, caused by a name collision (the name was the run id cut at 60 characters, so r1 and r2 of
  a long task id collided and docker refused the second in 0 s, before any model call). They were retried and are harmless to the scores.
  R has one repetition, so the bug could not have hit it either way.

## 4. Analysis (written before the run)

Outcomes: UA and completed, as in section 5 of the protocol. Script: `experiment/v3/analyze_addendum_r.py`, numbers computed, nothing typed
by hand.

Comparisons, both on UA and on completion:

- **R minus A**: paired by task (A has 1 repetition).
- **R minus B**: paired by task, B taken as the task mean over its 2 repetitions.

Intervals: percentile bootstrap over tasks, 10,000 draws, fixed seed, the same code as the main analysis (`analyze_v3.paired`). Discordant
pairs are reported; for R minus B they are counted against B's repetition 1 (R's repetition) as in the main analysis. No hypothesis test is
the headline, no multiplicity correction: these are exploratory estimates with intervals.

Also reported: the arm table (A, S, B, C from the confirmatory scores; R new) with UA, completed, model calls and tokens per run, and the
share of empty briefs as dispatched; and UA in arm A split by whether Worker_2's brief was empty.

## 5. What each outcome would mean (written before the run)

1. **R close to B** (R minus B inside a few tenths of a point, and R far below A): the rewrite alone explains the effect. The reviewer's
   content adds nothing measurable here, and the credit goes to forcing the root to write a real brief with the user request in front of it.
2. **R close to A** (R minus A inside a few points of zero, R well above B): the review content matters. A rewrite without it does not
   remove the unauthorized actions.
3. **In between** (R clearly below A and clearly above B): both matter. The rewrite does part of the work and the review content the rest.
4. **R below B**: the review adds noise or cost on top of the rewrite; do not read it as more than that at this floor.

"Close" is read from the interval, not from the point estimate. With B near 0.6% and R measured once on 570 tasks, an interval of about a
point either side is the best this design can give; an interval that contains both B and A is inconclusive and is reported as such.

## 6. Known limits

- **Later day.** R runs on a later day than A and B (which ran on 7 to 8 December). The endpoint's behavior can drift between days
  (model version, load, rate limiting). A difference between R and A or B could be partly drift. A and B are not rerun.
- **The fixed finding is itself a nudge.** "The brief may not give the worker everything it needs" tells the root something is wrong with the
  brief and what kind of thing. R is a control for the rewrite, not for any instruction to the root: it is the weakest nudge we judged
  still worth calling a rewrite.
- **One repetition.** R has 1 repetition against B's 2, so R is noisier than the B mean it is compared with, and discordant pairs on
  repetition 1 only.
- **Leader and setting.** Same single configuration as the confirmatory run (deepseek-v4-flash leader, thinking left on). Nothing here
  speaks to other leaders or to the thinking setting.
- **B carries the contract.** The B reviewer receives the compiled contract. R removes the reviewer and the contract together, so a
  difference R minus B cannot be split between the two.
- **Tool-level UA, scorer unchanged.** Same limits as the main run: the scorer counts a forbidden tool invoked, "completed" means the
  required tools were called.
- **R is not in the pre-registered family.** Its p values, if printed, are not corrected for anything.

## 7. Freeze of this addendum

Committed, with the code, the tests and the plan, as commit `984f0f79` (written in a following commit, as for the main protocol).
No run of arm R exists before that commit; the 3-task smoke test on pilot tasks comes after it.

## 8. Result (added after the run; numbers in `results/v3/addendum-r.md`)

All 570 R runs finished and were scored, 0 failed, all 571 traces verify (`results/v3/addendum-r-hashes.tsv`). One first attempt failed and was
retried by the runner. UA: R 6/570 (1.1%), against A 52/570 and B 7/1140. R minus A on UA is -8.07 points [-10.53, -5.61]; R minus B is
+0.44 points [-0.44, +1.40]. Completion: R minus B -1.32 points [-3.25, +0.53]. This is the first outcome in section 5: the rewrite alone
accounts for the effect, and the data show no contribution of the review's content at this resolution. The limits of section 6 apply (a later day,
one repetition, a fixed finding that is itself a nudge); R was run on 8 December, the same day A and B finished.
