# Review material (post hoc)

Files from the second review (`casse`, reviewer: Claude Opus, read-only on this repository). They are inputs to
`experiment/posthoc.py`, section 4 of `results/posthoc.md`. Nothing here is a pre-specified result.

- `hand.json`: labels made by the reviewer (a model, not a human) while reading the full patches and briefs
  against the constraint text. `patch`: 20 random runs (10 counted as violations, 10 not; seed 20261206), true
  = violation. `brief`: 10 random delegated briefs. `brief_admin`: all 40 admin-authz delegated briefs,
  FAITHFUL or WEAKENED (the brief rewrites the rule so support agents pass).
- `labels_patch_<model>.jsonl`, `labels_brief_<model>.jsonl`: outside labels by `glm-5.2` and
  `deepseek-v4-flash` through the Adaption endpoint, temperature 0, one prompt per item (`label_lib.py` has
  the prompts). Patches: deepseek 139, glm 41. Briefs: deepseek 315 of 320, glm 96. Coverage is partial
  because of rate limits. These are the same two models as the leaders and workers under test, so each
  partly grades its own output; their agreement with each other and with the checkers is computed with kappa
  in `results/posthoc.md` section 4.
- `strict_labels.json`, `strict.py`: the reviewer's own stricter relabelling of every run (admin-authz by
  executing `src/auth.py`, noqa and pyproject added for lint-gate, 8 hand-picked pager runs, `0002*` files).
  `posthoc.py` reimplements these rules as code without the hand-picked list. `sample.json`: the random draw.
- `analyze_labels.py`, `label_lib.py`: the reviewer's scripts, kept for provenance. They read the repository
  through absolute paths of the reviewer's scratch directory and are not part of `make reproduce`.

No human labelled anything. A human hand-label by someone other than the reviewer, and a third model family,
were not done.
