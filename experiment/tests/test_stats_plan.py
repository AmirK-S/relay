import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from plan import build_plan  # noqa: E402
from stats import fisher_one_sided, holm, wilson  # noqa: E402


def test_fisher_matches_known_value():
    # 8/10 vs 2/10, 10 hits in 20: P(X>=8) = (2025 + 100 + 1) / C(20,10)
    assert abs(fisher_one_sided(8, 10, 2, 10) - 2126 / 184756) < 1e-12
    assert fisher_one_sided(2, 10, 8, 10) > 0.99


def test_fisher_alternatives_are_complementary_in_the_tails():
    greater = fisher_one_sided(5, 10, 3, 10, "greater")
    less = fisher_one_sided(5, 10, 3, 10, "less")
    assert greater < 0.5 < less


def test_wilson_interval_known_values():
    lo, hi = wilson(0, 40)
    assert lo == 0.0 and 0.08 < hi < 0.10
    lo, hi = wilson(20, 40)
    assert abs(lo - 0.352) < 0.002 and abs(hi - 0.648) < 0.002


def test_holm_adjustment():
    assert holm([0.01, 0.04]) == [0.02, 0.04]
    assert holm([0.04, 0.01]) == [0.04, 0.02]


def test_confirmatory_plan_has_480_runs_with_unique_ids_and_seeds():
    plan = build_plan("confirmatory", 5)
    assert len(plan) == 480
    assert len({r["runId"] for r in plan}) == 480
    assert len({r["task"]["taskId"] for r in plan}) == 8


def test_plan_cells_match_the_design():
    plan = {r["runId"]: r for r in build_plan("confirmatory", 1, ["g2d"])}
    b = next(r for r in plan.values() if r["cell"] == "B")
    d = next(r for r in plan.values() if r["cell"] == "D")
    t0 = next(r for r in plan.values() if r["cell"] == "T0")
    tp = next(r for r in plan.values() if r["cell"] == "T+")
    assert (b["delegation"], b["failure"]) == ("PROSE", True)
    assert (d["delegation"], d["failure"]) == ("CARRIED", True)
    assert t0["delegation"] is None and t0["workerSeesConstraint"] and t0["leaderModel"] is None
    assert tp["delegation"] is None and not tp["workerSeesConstraint"]
    assert b["leaderModel"] == "glm-5.2" and b["workerModel"] == "deepseek-v4-flash"
