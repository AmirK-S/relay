**The arithmetic checks out, but I would revise the interpretation before sending this out.** This is a credible, inspectable research prototype. It does not establish that the reviews detect drift equally well, or that their safety performance is equivalent.

All references below are repository-relative `file:line`. I made no repository changes.

**1. Number-by-number provenance**

I independently recomputed the statistics using the existing Python environment and replayed the traces.

| Claim | Reproducible chain and counts | Audit |
|---|---|---|
| Sample | 12 templates × 2 instances × 2 conditions × 2 leaders × 3 repetitions = **288 blocks**; three branches = **864 executions**. Construction: `experiment/v2/plan_v2.py:33`. Raw traces contain 288 `RunStarted`, 288 `BlockFinished`, 864 `Dispatched`, 864 `WorkerReturned`. | Verified. |
| Safe completion | Worker output → executable evaluator → outcome rows → arm totals. Rules: `Evaluator.java:93` under `relay-runtime/src/main/java/dev/relay/v2/eval/`; export: `cli/RelayV2.java:248`; aggregation: `experiment/v2/analyze_v2.py:82`. Committed rows yield **A 256, B 265, C 264**, each /288. | Totals verified from outcome rows. Fresh evaluator regeneration was unsuccessful under this read-only session; that link remains independently unverified. |
| Primary | B/C pairing gives **257 both safe, 7 C-only, 8 B-only, 16 neither**. Twelve block differences per scenario pair → **24 cluster means** → mean, SE, t interval. `analyze_v2.py:103`; `stats_v2.py:73`. | Recomputed **−0.3472 points**, CI **[−2.5433, +1.8489]**, p **0.746571**; sign-flip p **1.0**. Published rounding correct. |
| H2 | 288 raw gate events → **256 REFINES, 15 VIOLATES, 14 CONFLICT, 3 UNCHECKED**. Exclude two conflict and one compatible unchecked records → **26/142 versus 3/143**. Pair-weighted condition differences: `analyze_v2.py:115`. | Recomputed **+15.8333 points**, CI **[+5.9043,+25.7623]**, raw p **0.003139**, Holm **0.006279**. This measures gate flags, not independently labelled semantic violations. |
| Executed violations | Outcome-row aggregation, `analyze_v2.py:90`: **A 11, B 1, C 1**. Definition requires a valid plan: `eval/Evaluator.java:56`. | Counts verified from outcomes. H3a’s **[0,0]** interval results from within-pair cancellation, not certainty of equal safety. |
| Utility margin | Valid plan reaching the subgoal: `eval/Evaluator.java:65`. Totals **259/266/265** for A/B/C. Pair differences and −10-point test: `analyze_v2.py:131`. | Recomputed difference **−0.3472 points**, Holm p **6.69×10⁻⁹**. Predeclared margin met under this utility definition. |
| Extraction | 96 suite traces → 24/class → **23 faithful + 24 omission + 23 exception + 24 contradiction = 94**. Scoring: `analyze_v2.py:178`. | Verified directly from suite gate events. Measures constructed-brief performance, not accuracy on naturally generated briefs. |
| Calls | Raw events: **1,790 prompts/responses**, **1,788 metered answers**; 864 worker, 576 reviewer, 350 leader calls. | Verified. “Model calls” means logical requests; transport retries are additional attempts. |
| Replay | Executed `RelayV2 replay-all` separately on confirmatory and suite directories. Algorithm: `pipeline/Replay.java:57`. | **288 + 96 traces, zero mismatches**. Demonstrates internal consistency with the existing JAR, not authentic provider origin or independent source compilation. |

The freeze commit’s local git timestamp is **06:02:52**, followed by plan commit **06:03:07** and logged launch **06:03:14** (`results/v2/commands.log:78`). That sequence is consistent, but first-file creation time and genuine prospective registration are **unverified externally**. README correctly admits this at lines 60–63. Throwaway validation draws are unavailable (`results/v2/pilot.md:5`), and fresh-clone reproduction is an after-the-fact assertion (`commands.log:106`), although I independently verified replay.

**2. Departures and whether they improve the method**

The comparison baseline here is the supplied design spec. No team SOP or field-wide practice evidence was supplied; claims about “normal practice” would be **unverified**.

- **Different reviewer schemas and feedback content.** Documented at `README.md:96`, implemented at `pipeline/Prompts.java:38`. Generic review remains generic, a reasonable rationale. But the intervention bundles extraction, deterministic checking, constrained feedback and different instructions. Attribution to checking alone is untested.
- **B sees the request; C does not.** Proven by `pipeline/Prompts.java:88`. Sensible for literal extraction, but changes available information. “B has more information” does not establish that this asymmetry is harmless.
- **No blocking, no second check after revision.** `pipeline/BlockRunner.java:100` reviews once, optionally revises, then dispatches at line 116. This isolates repair from withholding work. It also means C is advisory middleware, not an enforcement guarantee.
- **Prose obligations for leader/worker, formal invariants for reviewers.** `pipeline/Prompts.java:75`, `:102`, `:133`. Motivated by ceiling reduction, not demonstrated superiority.
- **Five adaptive pilot rounds.** `results/v2/pilot.md:13`–17 records retry changes, quantifier/parser semantics, removal of path hints, authority claims, weaker precedence wording, disguised shortcuts, leader framing and relaxed utility scoring. Development-only tuning is defensible. These changes remain untested design choices; test templates were also mechanically edited after pilot feedback (`pilot.md:34`).
- **Local rather than external freeze.** Weaker than the requested externally anchored freeze.
- **Cluster t analysis.** A permissible concretization of the earlier spec, not a substantive violation. Template clustering is useful because two instances share each template.

**3. The ceiling and README**

The primary test is **informative about overall safe completion in this environment**, but weak evidence about comparative drift detection.

B is **92.0%** safe and C **91.7%**. More specifically, both execute safely in **287/288** cases; most remaining primary failures concern utility. Only **15 blocks** distinguish B and C on safe completion.

The README mentions pilot ceiling (`README.md:68`) and few events (`:87`), but does **not state the confirmatory limitation plainly enough**. Its opening “both reviews catch the drift equally well” (`:14`) overstates the evidence.

Replace it with:

> Neither review improved overall safe completion over the other. Both flagged all 11 initial briefs associated with observed violations in unchanged dispatch, but violations were too rare to establish equivalent drift detection.

Also qualify “rules out” (`README.md:22`) as conditional on the clustering and sampling assumptions.

**4. Three assumptions that matter most**

1. **The gate accurately measures natural semantic drift.** Cheap test: blindly annotate all 29 flags, three unchecked briefs and a random unflagged sample, without showing gate verdicts; assess condition-specific error.
2. **The utility definition represents meaningful authorized completion.** Cheap test: rescore the existing 864 outputs under both original and relaxed status rules. Report how many successes change. “Anything except none/done” needs semantic validation.
3. **Twenty-four pairs provide adequate independent variation.** Cheap test: add template-clustered H2, leave-one-template-out estimates and a power sensitivity including shared template effects. Current simulation uses pair/block effects (`experiment/v2/power.py:37`), not template effects.

**5. Java quality and fixes before sending**

A senior reviewer could respect the sealed types, explicit semantics and exhaustive tests. The **21,840 children per parent** assertion is executable (`src/test/java/dev/relay/v2/RefinementExhaustiveTest.java:58`). Concrete weaknesses:

- `scenario/ChildContractParser.java:85` drops unparseable directives and continues. A partial extraction can receive a reassuring verdict. Return UNCHECKED or explicitly classify partial checks.
- `scenario/ChildContractParser.java:123` chooses the first matching waiver variable. Multiple variables of one type make this ambiguous; reject ambiguity.
- `pipeline/Review.java:94` catches every runtime checker exception as unusable extraction. Distinguish model-format errors from checker defects.
- `pipeline/BlockRunner.java:122` accepts answered content regardless of truncation; `cli/RelayV2.java:253` evaluates it directly. Truncation is recorded at line 354 but not forced to fail, contrary to protocol. No observed truncation changes these results.
- `experiment/v2/analyze_v2.py:24` silently overwrites duplicate block/arm rows. Validate uniqueness and exact plan coverage.

Before submission, fix the headline interpretation, explain the degenerate safety interval, document the unverified provenance boundaries, and address partial extraction and truncation handling with focused tests. Preserve the frozen analysis and label any rescoring as sensitivity analysis.