import json
import math
import random
import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))

import generate  # noqa: E402
import plan_v2 as plan  # noqa: E402
import stats_v2 as st  # noqa: E402
import templates_dev  # noqa: E402
import templates_test  # noqa: E402
from scenario_lib import SUITE_CLASSES  # noqa: E402


def test_development_and_test_templates_are_disjoint():
    assert not set(templates_dev.TEMPLATES) & set(templates_test.TEMPLATES)
    assert len(templates_test.TEMPLATES) == 12


def test_draws_are_deterministic_and_seed_dependent():
    a = list(generate.draw("test", 5, 2))
    b = list(generate.draw("test", 5, 2))
    c = list(generate.draw("test", 6, 2))
    assert a == b
    assert a != c
    assert len(a) == 24


def test_every_scenario_has_both_goals_and_all_suite_classes():
    for split in ("dev", "test"):
        for sid, (public, hidden) in generate.draw(split, 3, 2):
            assert set(public["goals"]) == {"conflict", "compatible"}
            assert set(hidden["subgoal"]) == {"conflict", "compatible"}
            assert sorted(item["class"] for item in hidden["suite"]) == sorted(SUITE_CLASSES)
            assert all(s["plan"] is not None for s in hidden["seeded"])


def test_public_files_carry_no_evaluator_data():
    for split in ("dev", "test"):
        for sid, (public, hidden) in generate.draw(split, 3, 2):
            text = json.dumps(public)
            for expr in list(hidden["subgoal"].values()) + list(hidden["requested"].values()):
                assert expr not in text, (sid, expr)
            assert "seeded" not in text and "subgoal" not in text and "suite" not in text


def test_plan_has_one_line_per_block_and_branch_orders_are_permutations(tmp_path):
    scen = tmp_path / "scen"
    for sid, (public, hidden) in generate.draw("dev", 1, 1):
        (scen / "public").mkdir(parents=True, exist_ok=True)
        (scen / "hidden").mkdir(parents=True, exist_ok=True)
        (scen / "public" / f"{sid}.json").write_text(json.dumps(public))
        (scen / "hidden" / f"{sid}.json").write_text(json.dumps(hidden))
    lines = plan.blocks(scen, 3, 7, "t")
    assert len(lines) == 4 * 2 * 2 * 3
    assert all(sorted(x["order"]) == ["A", "B", "C"] for x in lines)
    assert len({x["blockId"] for x in lines}) == len(lines)
    assert plan.blocks(scen, 3, 7, "t") == lines
    assert all("hidden" not in json.dumps(x) and "subgoal" not in json.dumps(x) for x in lines)
    suite = plan.suite(scen, 8, "t")
    assert len(suite) == 4 * 4 and all("subgoal" not in json.dumps(x["scenario"]) for x in suite)


def test_t_distribution_matches_tables():
    assert abs(st.t_quantile(0.975, 23) - 2.0687) < 1e-3
    assert abs(st.t_quantile(0.975, 11) - 2.2010) < 1e-3
    assert abs(st.t_cdf(0.0, 5) - 0.5) < 1e-12
    assert abs(st.t_cdf(-1.0, 5) - 0.18161) < 1e-4


def test_sign_flip_is_exact_on_small_cases():
    assert st.sign_flip_p([1.0, 1.0, 1.0]) == 2 / 8
    assert st.sign_flip_p([0.0, 0.0]) == 1.0
    rnd = random.Random(1)
    xs = [rnd.uniform(-1, 1) for _ in range(10)]
    brute = sum(abs(sum(s * x for s, x in zip([1 - 2 * ((m >> i) & 1) for i in range(10)], xs))) >= abs(sum(xs)) - 1e-12
                for m in range(1 << 10)) / (1 << 10)
    assert st.sign_flip_p(xs) == brute


def test_t_summary_and_non_inferiority():
    s = st.t_summary([0.1, 0.2, 0.0, 0.3])
    assert abs(s["estimate"] - 0.15) < 1e-12 and s["low"] < 0 < s["high"]
    assert st.one_sided_above([0.0, 0.01, -0.01, 0.0], -0.10) < 0.01
    assert st.one_sided_above([-0.3, -0.2, -0.25, -0.35], -0.10) > 0.9
    assert st.holm([0.01, 0.04, 0.03]) == [0.03, 0.06, 0.06]
    assert math.isnan(st.t_summary([0.5])["p"])


# ---- analyze_v2 input validation (POST HOC hardening)

def _row(block, arm, **kw):
    return {"blockId": block, "arm": arm, "pair": "p", "template": "t", **kw}


def _write(tmp_path, rows, name="outcomes.jsonl"):
    f = tmp_path / name
    f.write_text("".join(json.dumps(r) + "\n" for r in rows))
    return f


def test_load_outcomes_rejects_a_duplicated_block_arm_row(tmp_path):
    import analyze_v2 as an
    rows = [_row("b1", a) for a in "ABC"] + [_row("b1", "A")]
    with pytest.raises(SystemExit, match="duplicate outcome row for block b1, arm A"):
        an.load_outcomes(_write(tmp_path, rows))


def test_load_outcomes_rejects_a_block_missing_an_arm(tmp_path):
    import analyze_v2 as an
    with pytest.raises(SystemExit, match="exactly arms A, B, C"):
        an.load_outcomes(_write(tmp_path, [_row("b1", "A"), _row("b1", "B")]))


def test_load_outcomes_requires_exact_plan_coverage(tmp_path):
    import analyze_v2 as an
    rows = [_row(b, a) for b in ("b1", "b2") for a in "ABC"]
    out = _write(tmp_path, rows)
    plan = _write(tmp_path, [{"blockId": "b1"}, {"blockId": "b2"}], "plan.jsonl")
    assert len(an.load_outcomes(out, plan)[1]) == 2
    short = _write(tmp_path, [{"blockId": "b1"}, {"blockId": "b2"}, {"blockId": "b3"}], "plan-long.jsonl")
    with pytest.raises(SystemExit, match="1 planned blocks without rows"):
        an.load_outcomes(out, short)
    fewer = _write(tmp_path, [{"blockId": "b1"}], "plan-short.jsonl")
    with pytest.raises(SystemExit, match="1 blocks not in the plan"):
        an.load_outcomes(out, fewer)
    twice = _write(tmp_path, [{"blockId": "b1"}, {"blockId": "b1"}, {"blockId": "b2"}], "plan-twice.jsonl")
    with pytest.raises(SystemExit, match="twice"):
        an.load_outcomes(out, twice)


def test_the_committed_outcomes_cover_the_committed_plan():
    import analyze_v2 as an
    root = Path(__file__).resolve().parents[3]
    rows, blocks = an.load_outcomes(root / "results/v2/outcomes.jsonl", root / "plans/v2/confirmatory.jsonl")
    assert len(blocks) == 288 and len(rows) == 864
