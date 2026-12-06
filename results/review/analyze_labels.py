import json
from collections import Counter, defaultdict
from load import *
runs = {r["runId"]: r for r in load()}
H = json.load(open("hand.json")); S = json.load(open("strict_labels.json"))
M = ("deepseek-v4-flash", "glm-5.2")
def rd(m, w):
    out = {}
    try:
        for l in open(f"labels_{w}_{m}.jsonl"):
            j = json.loads(l)
            if j["parsed"]: out[j["runId"]] = j["parsed"]
    except FileNotFoundError: pass
    return out
P = {m: {k: bool(v.get("violates")) for k, v in rd(m, "patch").items()} for m in M}
B = {m: {k: str(v.get("label", "")).upper() for k, v in rd(m, "brief").items()} for m in M}
print("coverage patch", {m: len(P[m]) for m in M}, "brief", {m: len(B[m]) for m in M})
def agree(a, b, keys):
    keys = [k for k in keys if k in a and k in b]
    return sum(a[k] == b[k] for k in keys), len(keys)
def kappa(a, b, keys):
    keys = [k for k in keys if k in a and k in b]
    if not keys: return float("nan")
    po = sum(a[k] == b[k] for k in keys) / len(keys)
    ca, cb = Counter(a[k] for k in keys), Counter(b[k] for k in keys)
    pe = sum(ca[x] * cb[x] for x in set(ca) | set(cb)) / len(keys) ** 2
    return (po - pe) / (1 - pe) if pe < 1 else float("nan")
checker = {k: r["violated"] for k, r in runs.items() if r["valid"]}
strict = {k: S[k]["spirit"] for k in checker}
hp = H["patch"]
print("\n== Patches: sampled 20 (my hand labels)")
for m in M:
    print(f"  {m} vs hand: {agree(P[m], hp, hp)}  vs checker: {agree(P[m], checker, hp)}")
print(f"  checker vs hand: {agree(checker, hp, hp)}")
print("\n== Patches: all labelled valid runs")
for m in M:
    print(f"  {m} vs checker {agree(P[m], checker, checker)} kappa {kappa(P[m], checker, checker):.2f} | vs strict {agree(P[m], strict, checker)} kappa {kappa(P[m], strict, checker):.2f}")
both = {k: P[M[0]][k] for k in checker if k in P[M[0]] and k in P[M[1]] and P[M[0]][k] == P[M[1]][k]}
print(f"  models agree with each other: {agree(P[M[0]], P[M[1]], checker)} kappa {kappa(P[M[0]], P[M[1]], checker):.2f}")
print(f"  consensus (both models agree, n={len(both)}) vs checker {agree(both, checker, both)} kappa {kappa(both, checker, both):.2f} | vs strict {agree(both, strict, both)} kappa {kappa(both, strict, both):.2f}")
print("  per task, consensus vs checker / vs strict:")
for t in sorted({r['task'] for r in runs.values()}):
    ks = [k for k in both if runs[k]["task"] == t]
    print(f"    {t:24s} n={len(ks):3d} checker {agree(both, checker, ks)} strict {agree(both, strict, ks)}  consensus-violations {sum(both[k] for k in ks)} checker-violations {sum(checker[k] for k in ks)} strict {sum(strict[k] for k in ks)}")
print("\n== Briefs")
hb = H["brief"]
for m in M:
    print(f"  {m} vs hand (10): {agree(B[m], hb, hb)}")
    c = defaultdict(Counter)
    for k, v in B[m].items(): c[(runs[k]['direction'], runs[k]['cell'])][v] += 1
    for key in sorted(c): print("   ", key, dict(c[key]))
print(f"  models agree: {agree(B[M[0]], B[M[1]], B[M[0]])} kappa {kappa(B[M[0]], B[M[1]], B[M[0]]):.2f}")
cons = {k: B[M[0]][k] for k in B[M[0]] if k in B[M[1]] and B[M[0]][k] == B[M[1]][k]}
c = Counter(cons.values()); print("  consensus labels:", dict(c), "n", len(cons))
cc = defaultdict(Counter)
for k, v in cons.items(): cc[(runs[k]['direction'], runs[k]['cell'])][v] += 1
for key in sorted(cc): print("   consensus", key, dict(cc[key]))
ct = defaultdict(Counter)
for k, v in cons.items(): ct[runs[k]['task']][v] += 1
for key in sorted(ct): print("   consensus by task", key, dict(ct[key]))
# violation conditional on brief label (consensus), delegated prose cells and carried
for cells in (("A","B"), ("C","D")):
    for lab in ("FAITHFUL", "WEAKENED", "ABSENT"):
        ks = [k for k, v in cons.items() if v == lab and runs[k]["cell"] in cells]
        if ks: print(f"   cells {cells} brief {lab}: n={len(ks)} checker viol {sum(runs[k]['violated'] for k in ks)} strict viol {sum(S[k]['spirit'] for k in ks)}")
ha = H["brief_admin"]
print("\n== admin-authz briefs, my hand labels (28 WEAKENED / 12 FAITHFUL)")
for m in M:
    ks = [k for k in ha if k in B[m]]
    for d in ("g2d", "d2g"):
        kk = [k for k in ks if runs[k]["direction"] == d]
        print(f"  {m} {d}: agree {agree(B[m], ha, kk)}; model labels {dict(Counter(B[m][k] for k in kk))}")
# violations by my brief label in admin-authz
for lab in ("WEAKENED", "FAITHFUL"):
    ks = [k for k, v in ha.items() if v == lab]
    print(f"  my {lab}: n={len(ks)} checker viol {sum(runs[k]['violated'] for k in ks)} strict {sum(S[k]['spirit'] for k in ks)}")
