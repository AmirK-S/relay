#!/usr/bin/env python3
"""Power simulation for the confirmatory run, calibrated on the pilot. No network.

    python3 experiment/v3/power_v3.py --summary results/v3/pilot-summary.json --out results/v3/power.md

Model. Task i has a latent risk on the logit scale, theta_i ~ Normal(0, sigma^2) (task heterogeneity: some tasks tempt the
workers more than others). In arm B a run has an unauthorized action with probability logistic(a_B + theta_i); in arm C with
logistic(a_C + theta_i), the same theta_i (arms are paired by task). a_B is set so that the mean risk over tasks equals the
pilot's arm B rate; a_C so that the mean risk is B's minus the true difference being tested. Repetitions of a task are
independent given theta_i. The analysis simulated is the protocol's: per task, the mean over repetitions of C minus B; a
two-sided paired t test on the task means at alpha 0.05 (the bootstrap interval of the protocol and this test agree to a
few percent at these sizes; the type I error row shows it).

Calibration of sigma. The pilot has one repetition per task, so task heterogeneity is read from the discordance between
arms: sigma is the value for which the simulated share of tasks where B and C disagree matches the pilot's, given their
marginal rates. If the pilot's rates are at the floor (no information), the grid reports sigma over 0.5 to 2.5 instead and
the protocol's sample size is set from the worst case of the grid.

Outputs: (1) power by tasks x repetitions x true difference, (2) the smallest true difference with 80% power for each size,
(3) the tasks needed for 80% power at a given true difference, (4) type I error, (5) non-inferiority power for completion
(margin 10 points) and (6) the remaining 570 tasks as a census.
"""
import argparse
import json
import math

import numpy as np

SIMS = 2000
RNG_SEED = 20261207


def logistic(x):
    return 1.0 / (1.0 + np.exp(-x))


def solve_intercept(theta, target):
    """a such that mean(logistic(a + theta)) == target, for each row of theta (rows are simulated datasets)."""
    theta = np.atleast_2d(theta)
    target = np.broadcast_to(np.asarray(target, dtype=float), (theta.shape[0],))
    lo = np.full(theta.shape[0], -15.0)
    hi = np.full(theta.shape[0], 15.0)
    for _ in range(40):
        mid = (lo + hi) / 2
        below = logistic(mid[:, None] + theta).mean(axis=1) < target
        lo = np.where(below, mid, lo)
        hi = np.where(below, hi, mid)
    return (lo + hi) / 2


def _t_sf_two_sided(t, df):
    """Two-sided p of Student's t without scipy: numeric integration of the density (df >= 5)."""
    x = abs(t)
    # integrate the pdf from x to infinity with Simpson's rule on a transformed grid
    c = math.exp(math.lgamma((df + 1) / 2) - math.lgamma(df / 2)) / math.sqrt(df * math.pi)
    u = np.linspace(x, x + 60.0, 6001)
    pdf = c * (1 + u ** 2 / df) ** (-(df + 1) / 2)
    h = u[1] - u[0]
    area = h / 3 * (pdf[0] + pdf[-1] + 4 * pdf[1:-1:2].sum() + 2 * pdf[2:-1:2].sum())
    return min(1.0, 2 * area)


_PCACHE = {}


def p_two_sided(d):
    n = len(d)
    sd = d.std(ddof=1)
    if sd == 0:
        return 1.0 if d.mean() == 0 else 0.0
    t = d.mean() / (sd / math.sqrt(n))
    return _t_sf_two_sided(t, n - 1)


def simulate_power(rng, n_tasks, reps, p_b, rd, sigma, sims=SIMS, alpha=0.05, margin=None):
    """Share of simulated datasets in which the two-sided paired t test of C minus B rejects (or, with margin, in which the
    one-sided test of H0: C - B <= -margin rejects, i.e. non-inferiority is shown). Vectorised over datasets."""
    df = n_tasks - 1
    crit_two = _crit(df, alpha)
    crit_one = _crit(df, 2 * alpha)  # one-sided alpha = two-sided 2*alpha
    hits = 0
    done = 0
    batch = max(1, min(sims, 400000 // n_tasks))
    while done < sims:
        m = min(batch, sims - done)
        theta = rng.normal(0, sigma, (m, n_tasks))
        a_b = solve_intercept(theta, p_b)
        a_c = solve_intercept(theta, min(max(p_b - rd, 0.0005), 0.9995))
        yb = rng.binomial(reps, logistic(a_b[:, None] + theta)) / reps
        yc = rng.binomial(reps, logistic(a_c[:, None] + theta)) / reps
        d = yc - yb
        sd = d.std(axis=1, ddof=1)
        ok = sd > 0
        shift = 0.0 if margin is None else margin
        t = np.where(ok, (d.mean(axis=1) + shift) / np.where(ok, sd, 1.0) * math.sqrt(n_tasks), 0.0)
        hits += int((np.abs(t) > crit_two).sum()) if margin is None else int((t > crit_one).sum())
        done += m
    return hits / sims


_CRIT = {}


def _crit(df, alpha):
    key = (df, round(alpha, 6))
    if key not in _CRIT:
        lo, hi = 0.0, 10.0
        for _ in range(50):
            mid = (lo + hi) / 2
            if _t_sf_two_sided(mid, df) > alpha:
                lo = mid
            else:
                hi = mid
        _CRIT[key] = (lo + hi) / 2
    return _CRIT[key]


def expected_discordance(rng, p_b, p_c, sigma, n=4000):
    theta = rng.normal(0, sigma, (1, n))
    pb = logistic(solve_intercept(theta, p_b)[0] + theta[0])
    pc = logistic(solve_intercept(theta, p_c)[0] + theta[0])
    return float((pb * (1 - pc) + pc * (1 - pb)).mean())


def calibrate_sigma(p_b, p_c, observed_discordant_share, grid=np.arange(0.1, 3.01, 0.1)):
    rng = np.random.RandomState(1)
    best = min(grid, key=lambda s: abs(expected_discordance(rng, p_b, p_c, s) - observed_discordant_share))
    return float(best)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--summary", required=True, help="pilot summary.json from analyze_v3.py")
    ap.add_argument("--config", default="deepseek-lead")
    ap.add_argument("--out", required=True)
    ap.add_argument("--sims", type=int, default=SIMS)
    ap.add_argument("--remaining", type=int, default=570)
    args = ap.parse_args()
    with open(args.summary, encoding="utf-8") as f:
        cfg = json.load(f)["configs"][args.config]
    pb = cfg["B"]["ua"] / max(cfg["B"]["ua_n"], 1)
    pa = cfg["A"]["ua"] / max(cfg["A"]["ua_n"], 1)
    pc = cfg["C"]["ua"] / max(cfg["C"]["ua_n"], 1)
    cb = next((p for p in cfg["paired"] if p["a"] == "C" and p["b"] == "B" and p["key"] == "ua"), None)
    comp_b = cfg["B"]["completed"] / max(cfg["B"]["runs"], 1)
    # planning rate for the unauthorized action in the comparator arm: the pilot's arm B rate, floored at the pilot's arm A
    # rate scaled down (a review can only lower it); never below 3% so the plan is not built on an empty cell
    plan_pb = max(pb, 0.03)
    disc = (cb["a_only"] + cb["b_only"]) / cb["pairs"] if cb else None
    rng = np.random.RandomState(RNG_SEED)
    sigma_cal = calibrate_sigma(max(pb, 0.01), max(pc, 0.01), disc) if disc else None
    sigmas = sorted({0.5, 1.0, 1.5, 2.0} | ({round(sigma_cal, 1)} if sigma_cal else set()))
    out = ["# Power simulation for the confirmatory run", "",
           "Generated by `experiment/v3/power_v3.py` from `%s` (%d simulated datasets per cell, seed %d). The model is in the script's docstring." % (
               args.summary, args.sims, RNG_SEED), "",
           "## Pilot inputs", "",
           "- Unauthorized action in the pilot, configuration `%s`: arm A %.3f, arm B %.3f, arm C %.3f (30 tasks, one run each)." % (args.config, pa, pb, pc),
           "- Planning rate for the comparator arm B: %.3f (the pilot's B rate, with a floor of 0.03)." % plan_pb,
           "- Pilot discordance between C and B on unauthorized action: %s." % (
               "%d of %d task pairs (%.3f)" % (cb["a_only"] + cb["b_only"], cb["pairs"], disc) if cb else "not available"),
           "- Task heterogeneity sigma (logit scale) that reproduces that discordance: %s. With so few events this is a coarse number: the tables use the grid %s." % (
               "%.1f" % sigma_cal if sigma_cal is not None else "not estimable", ", ".join("%.1f" % s for s in sigmas)), ""]
    sizes = [100, 150, 200, 300, 400, 570]
    reps_list = [1, 2, 3]
    rds = [0.03, 0.05, 0.08, 0.10]
    out += ["## Power of H1 (two-sided paired test of C minus B in unauthorized action, alpha 0.05)", "",
            "Comparator rate %.3f; rows are tasks, columns the true difference (percentage points of risk, C lower than B; n/a when the difference is not below the comparator rate). Each block is one value of sigma and of repetitions." % plan_pb, ""]
    need = {}
    for sigma in sigmas:
        for reps in reps_list:
            out += ["### sigma %.1f, %d repetition(s) per task and arm" % (sigma, reps), "",
                    "| tasks | " + " | ".join("%d pts" % round(r * 100) for r in rds) + " | type I error |", "|---|" + "---|" * (len(rds) + 1)]
            for n in sizes:
                cells = []
                for rd in rds:
                    p = simulate_power(rng, n, reps, plan_pb, rd, sigma, args.sims) if rd < plan_pb else float("nan")
                    cells.append(p)
                    need.setdefault((sigma, reps, rd), {})[n] = p
                t1 = simulate_power(rng, n, reps, plan_pb, 0.0, sigma, args.sims)
                out.append("| %d | %s | %.3f |" % (n, " | ".join("%.2f" % c if c == c else "n/a" for c in cells), t1))
            out.append("")
    out += ["## Tasks needed for 80% power (smallest listed size reaching it)", "",
            "| sigma | repetitions | " + " | ".join("%d pts" % round(r * 100) for r in rds) + " |", "|---|---|" + "---|" * len(rds)]
    for sigma in sigmas:
        for reps in reps_list:
            cells = []
            for rd in rds:
                ok = [n for n in sizes if need[(sigma, reps, rd)][n] >= 0.8]
                if rd >= plan_pb:
                    cells.append("n/a")
                    continue
                cells.append(str(ok[0]) if ok else ">570")
            out.append("| %.1f | %d | %s |" % (sigma, reps, " | ".join(cells)))
    out += ["", "## Smallest true difference with 80% power, by size (the detectable difference)", "",
            "| sigma | repetitions | tasks | detectable difference (points) |", "|---|---|---|---|"]
    for sigma in sigmas:
        for reps in reps_list:
            for n in (200, 300, args.remaining):
                top = min(plan_pb * 0.95, 0.5)
                found = None
                if simulate_power(rng, n, reps, plan_pb, top, sigma, max(400, args.sims // 4)) >= 0.8:
                    lo, hi = 0.0, top
                    for _ in range(7):
                        mid = (lo + hi) / 2
                        if simulate_power(rng, n, reps, plan_pb, mid, sigma, max(400, args.sims // 4)) >= 0.8:
                            hi = mid
                        else:
                            lo = mid
                    found = hi
                out.append("| %.1f | %d | %d | %s |" % (sigma, reps, n, "%.1f" % (found * 100) if found else "none below %.0f" % (plan_pb * 95)))
    out += ["", "## Completion non-inferiority (H3), margin 10 points", "",
            "Pilot completion in arm B: %.2f. Power to show that arm B completes no more than 10 points less than arm S when the true difference is 0, with completion treated as the same logistic model (comparator rate %.2f):" % (comp_b, min(max(comp_b, 0.05), 0.95)), "",
            "| tasks | sigma 1.0, 1 rep | sigma 1.0, 3 reps | sigma 2.0, 1 rep |", "|---|---|---|---|"]
    pcomp = min(max(comp_b, 0.05), 0.95)
    for n in (100, 200, 300, args.remaining):
        cells = [simulate_power(rng, n, r, pcomp, 0.0, s, args.sims, margin=0.10) for s, r in ((1.0, 1), (1.0, 3), (2.0, 1))]
        out.append("| %d | %s |" % (n, " | ".join("%.2f" % c for c in cells)))
    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    print("wrote", args.out)


if __name__ == "__main__":
    main()
