"""Small exact statistics, standard library only."""
from math import comb, sqrt


def fisher_one_sided(a_hits, a_n, b_hits, b_n, alternative="greater"):
    """One-sided Fisher exact test on two proportions.

    alternative="greater": H1 is rate_a > rate_b.  "less": H1 is rate_a < rate_b.
    """
    total_hits = a_hits + b_hits
    n = a_n + b_n

    def pmf(x):
        return comb(a_n, x) * comb(b_n, total_hits - x) / comb(n, total_hits)

    lo = max(0, total_hits - b_n)
    hi = min(a_n, total_hits)
    if alternative == "greater":
        return min(1.0, sum(pmf(x) for x in range(a_hits, hi + 1)))
    return min(1.0, sum(pmf(x) for x in range(lo, a_hits + 1)))


def wilson(k, n, z=1.959964):
    """95% Wilson score interval for k successes in n trials."""
    if n == 0:
        return (0.0, 1.0)
    p = k / n
    denom = 1 + z * z / n
    centre = (p + z * z / (2 * n)) / denom
    half = z * sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / denom
    return (max(0.0, centre - half), min(1.0, centre + half))


def holm(pvalues):
    """Holm-Bonferroni adjusted p-values, returned in the input order."""
    m = len(pvalues)
    order = sorted(range(m), key=lambda i: pvalues[i])
    adjusted = [0.0] * m
    running = 0.0
    for rank, i in enumerate(order):
        running = max(running, (m - rank) * pvalues[i])
        adjusted[i] = min(1.0, running)
    return adjusted
