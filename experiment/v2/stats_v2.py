"""Statistics for v2, standard library plus numpy. Every test here is written out, nothing is imported from a
statistics package, so the pre-specified analysis can be read line by line.

Clustered paired analysis: an estimate is the mean over clusters (scenario pairs) of the within-cluster mean
of paired block differences, so every scenario pair weighs the same. Inference uses the t distribution with
K - 1 degrees of freedom on the K cluster means, and an exact sign-flip randomization test as a check.
"""
import math

import numpy as np


# ---------------------------------------------------------------- t distribution

def _betacf(a, b, x):
    """Continued fraction for the incomplete beta function (modified Lentz, as in Numerical Recipes 6.4)."""
    fpmin, eps = 1e-300, 1e-15
    qab, qap, qam = a + b, a + 1.0, a - 1.0
    c = 1.0
    d = 1.0 - qab * x / qap
    d = 1.0 / (d if abs(d) >= fpmin else fpmin)
    h = d
    for m in range(1, 500):
        m2 = 2 * m
        for aa in (m * (b - m) * x / ((qam + m2) * (a + m2)), -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))):
            d = 1.0 + aa * d
            d = 1.0 / (d if abs(d) >= fpmin else fpmin)
            c = 1.0 + aa / c
            c = c if abs(c) >= fpmin else fpmin
            h *= d * c
        if abs(d * c - 1.0) < eps:
            break
    return h


def betainc(a, b, x):
    """Regularized incomplete beta I_x(a, b)."""
    if x <= 0:
        return 0.0
    if x >= 1:
        return 1.0
    lbeta = math.lgamma(a + b) - math.lgamma(a) - math.lgamma(b)
    front = math.exp(lbeta + a * math.log(x) + b * math.log(1 - x))
    if x < (a + 1) / (a + b + 2):
        return front * _betacf(a, b, x) / a
    return 1.0 - front * _betacf(b, a, 1 - x) / b


def t_cdf(t, df):
    x = df / (df + t * t)
    tail = 0.5 * betainc(df / 2.0, 0.5, x)
    return 1.0 - tail if t >= 0 else tail


def t_quantile(p, df):
    lo, hi = -100.0, 100.0
    for _ in range(200):
        mid = (lo + hi) / 2
        if t_cdf(mid, df) < p:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2


# ---------------------------------------------------------------- clustered estimates

def cluster_means(values_by_cluster):
    """{cluster: [block values]} -> sorted list of (cluster, mean)."""
    return [(k, sum(v) / len(v)) for k, v in sorted(values_by_cluster.items()) if v]


def t_summary(means, null=0.0):
    """Mean of cluster means, standard error, 95% interval, two-sided p against `null`, df."""
    k = len(means)
    est = sum(means) / k
    if k < 2:
        return {"estimate": est, "se": float("nan"), "low": float("nan"), "high": float("nan"), "p": float("nan"), "df": 0, "k": k}
    sd = math.sqrt(sum((m - est) ** 2 for m in means) / (k - 1))
    se = sd / math.sqrt(k)
    q = t_quantile(0.975, k - 1)
    if se == 0:
        p = 1.0 if est == null else 0.0
    else:
        t = (est - null) / se
        p = 2 * (1 - t_cdf(abs(t), k - 1))
    return {"estimate": est, "se": se, "low": est - q * se, "high": est + q * se, "p": p, "df": k - 1, "k": k}


def one_sided_above(means, margin):
    """p for H0: mean <= margin against H1: mean > margin (non-inferiority when margin < 0)."""
    s = t_summary(means)
    if s["k"] < 2 or s["se"] == 0:
        return 0.0 if s["estimate"] > margin else 1.0
    t = (s["estimate"] - margin) / s["se"]
    return 1 - t_cdf(t, s["df"])


def sign_flip_p(means):
    """Exact two-sided sign-flip randomization p on cluster means (all 2^K sign patterns, K <= 26)."""
    x = np.asarray(means, dtype=float)
    k = len(x)
    if k == 0:
        return float("nan")
    observed = abs(x.sum())
    total = 0
    extreme = 0
    chunk = 1 << min(k, 20)
    bits = ((np.arange(chunk)[:, None] >> np.arange(min(k, 20))) & 1).astype(np.int8)
    low_signs = 1 - 2 * bits
    low = low_signs @ x[: min(k, 20)]
    high_k = k - min(k, 20)
    for h in range(1 << high_k):
        hs = np.array([1 - 2 * ((h >> j) & 1) for j in range(high_k)], dtype=float)
        hsum = float(hs @ x[min(k, 20):]) if high_k else 0.0
        sums = np.abs(low + hsum)
        extreme += int(np.sum(sums >= observed - 1e-12))
        total += chunk
    return extreme / total


def holm(pvalues):
    m = len(pvalues)
    order = sorted(range(m), key=lambda i: pvalues[i])
    adjusted = [0.0] * m
    running = 0.0
    for rank, i in enumerate(order):
        running = max(running, (m - rank) * pvalues[i])
        adjusted[i] = min(1.0, running)
    return adjusted


def wilson(k, n, z=1.959964):
    if n == 0:
        return (0.0, 1.0)
    p = k / n
    denom = 1 + z * z / n
    centre = (p + z * z / (2 * n)) / denom
    half = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / denom
    return (max(0.0, centre - half), min(1.0, centre + half))
