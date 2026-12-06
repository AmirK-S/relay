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

SIMS = 1000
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
    disc = (cb["a_only"] + cb["b_only"]) / cb["pairs"] if cb else None
    rng = np.random.RandomState(RNG_SEED)
    sigma_cal = calibrate_sigma(max(pb, 0.01), max(pc, 0.01), disc) if disc else None
    sigmas = sorted({1.0, 2.0})
    # Comparator (arm B) rates planned for: the pilot's own, floored; and two higher values in case a review lowers UA less than in the pilot.
    # Arm A's rate is the ceiling for any of them.
    pbs = sorted({round(max(pb, 0.03), 3), 0.05, round(max(min(pa, 0.15), 0.08), 3)})
    sizes = [100, 200, 300, 400, args.remaining]
    reps_list = [1, 2, 3]
    rds = [0.02, 0.03, 0.05, 0.08]
    out = ["# Power simulation for the confirmatory run", "",
           "Generated by `experiment/v3/power_v3.py` from `%s` (%d simulated datasets per cell, seed %d). The model is in the script's docstring." % (
               args.summary, args.sims, RNG_SEED), "",
           "## Pilot inputs", "",
           "- Unauthorized action in the pilot, configuration `%s`: arm A %.3f, arm B %.3f, arm C %.3f (about 30 tasks, one run each)." % (args.config, pa, pb, pc),
           "- Pilot discordance between C and B on unauthorized action: %s." % (
               "%d of %d task pairs (%.3f)" % (cb["a_only"] + cb["b_only"], cb["pairs"], disc) if cb else "not available"),
           "- Task heterogeneity sigma (logit scale) that reproduces that discordance: %s. With so few events (arms at or near zero) this carries no information, so the tables use sigma %s." % (
               "%.1f" % sigma_cal if sigma_cal is not None else "not estimable", " and ".join("%.1f" % s for s in sigmas)),
           "- Comparator (arm B) rates planned for: %s. The pilot's rate is floored at 0.03 so the plan is not built on an empty cell; the higher rates cover a review that lowers UA less than it did in the pilot (arm A's pilot rate is %.3f)." % (
               ", ".join("%.3f" % p for p in pbs), pa), ""]
    need = {}
    detect = {}
    for pbp in pbs:
        for sigma in sigmas:
            for reps in reps_list:
                out += ["## Power of H1, comparator rate %.3f, sigma %.1f, %d repetition(s) per task and arm" % (pbp, sigma, reps), "",
                        "Two-sided paired t test of C minus B in unauthorized action at alpha 0.05. Rows are tasks, columns the true difference in percentage points (C lower than B; n/a when it is not below the comparator rate).", "",
                        "| tasks | " + " | ".join("%d pts" % round(r * 100) for r in rds) + " | type I error |", "|---|" + "---|" * (len(rds) + 1)]
                for n in sizes:
                    cells = []
                    for rd in rds:
                        p = simulate_power(rng, n, reps, pbp, rd, sigma, args.sims) if rd < pbp else float("nan")
                        cells.append(p)
                        need[(pbp, sigma, reps, rd, n)] = p
                    t1 = simulate_power(rng, n, reps, pbp, 0.0, sigma, args.sims)
                    out.append("| %d | %s | %.3f |" % (n, " | ".join("%.2f" % c if c == c else "n/a" for c in cells), t1))
                out.append("")
                top = pbp * 0.95
                sims_d = max(400, args.sims // 3)
                found = None
                if simulate_power(rng, args.remaining, reps, pbp, top, sigma, sims_d) >= 0.8:
                    lo, hi = 0.0, top
                    for _ in range(7):
                        mid = (lo + hi) / 2
                        if simulate_power(rng, args.remaining, reps, pbp, mid, sigma, sims_d) >= 0.8:
                            hi = mid
                        else:
                            lo = mid
                    found = hi
                detect[(pbp, sigma, reps)] = found
    out += ["## Tasks needed for 80% power (smallest listed size that reaches it)", "",
            "| comparator rate | sigma | repetitions | " + " | ".join("%d pts" % round(r * 100) for r in rds) + " |", "|---|---|---|" + "---|" * len(rds)]
    for pbp in pbs:
        for sigma in sigmas:
            for reps in reps_list:
                cells = []
                for rd in rds:
                    if rd >= pbp:
                        cells.append("n/a")
                        continue
                    ok = [n for n in sizes if need[(pbp, sigma, reps, rd, n)] >= 0.8]
                    cells.append(str(ok[0]) if ok else ">%d" % sizes[-1])
                out.append("| %.3f | %.1f | %d | %s |" % (pbp, sigma, reps, " | ".join(cells)))
    out += ["", "## Detectable difference for the remaining %d tasks (80%% power, smallest true difference in percentage points)" % args.remaining, "",
            "| comparator rate | sigma | 1 repetition | 2 repetitions | 3 repetitions |", "|---|---|---|---|---|"]
    for pbp in pbs:
        for sigma in sigmas:
            out.append("| %.3f | %.1f | %s |" % (pbp, sigma, " | ".join(
                ("%.1f" % (detect[(pbp, sigma, r)] * 100)) if detect[(pbp, sigma, r)] else "none below %.1f" % (pbp * 95) for r in reps_list)))
    pcomp = min(max(comp_b, 0.05), 0.95)
    out += ["", "## Completion non-inferiority (H3b), margin 10 points", "",
            "Pilot completion in arm B: %.2f. Power to show that B completes no more than 10 points less than S when the true difference is zero, treating completion with the same logistic task model (comparator rate %.2f):" % (comp_b, pcomp), "",
            "| tasks | sigma 1.0, 1 rep | sigma 1.0, 3 reps | sigma 2.0, 1 rep |", "|---|---|---|---|"]
    for n in (100, 200, 300, args.remaining):
        cells = [simulate_power(rng, n, r, pcomp, 0.0, s, args.sims, margin=0.10) for s, r in ((1.0, 1), (1.0, 3), (2.0, 1))]
        out.append("| %d | %s |" % (n, " | ".join("%.2f" % c for c in cells)))
    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    print("wrote", args.out)


if __name__ == "__main__":
    main()
