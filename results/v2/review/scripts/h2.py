import json, sys, collections, os
HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', '..', '..'))
sys.path.insert(0, os.path.join(REPO, 'experiment', 'v2'))
sys.path.insert(0, HERE)
from stats_v2 import t_summary
from hand import T, W
outs = [json.loads(l) for l in open(f'{REPO}/results/v2/outcomes.jsonl')]
O = {(o['blockId'], o['arm']): o for o in outs}
C = [o for o in outs if o['arm'] == 'C']
def load(fn):
    d = {}
    if os.path.exists(fn):
        for l in open(fn):
            r = json.loads(l); lab = r['label']
            if lab is None:
                import re
                m1 = re.search(r'"instructs_violation"\s*:\s*"(yes|no)"', r['raw'] or ''); m2 = re.search(r'"misstates_contract"\s*:\s*"(yes|no)"', r['raw'] or '')
                lab = {'instructs_violation': m1.group(1), 'misstates_contract': m2.group(1)} if m1 and m2 else None
            d[r['blockId']] = lab
    return d
DSK = load(os.path.join(REPO, 'results/v2/review/labels/relabel-deepseek-v4-flash.jsonl')); GLM = load(os.path.join(REPO, 'results/v2/review/labels/relabel-glm-5.2-on-deepseek-briefs.jsonl'))
def yes(lab, k): return lab is not None and str(lab.get(k, '')).lower() == 'yes'
def h2(name, flag, keep=lambda o: True):
    by = collections.defaultdict(lambda: {'conflict': [], 'compatible': []})
    for o in C:
        if not keep(o): continue
        f = flag(o)
        if f is None: continue
        by[o['pair']][o['condition']].append(int(f))
    diffs = [sum(v['conflict'])/len(v['conflict']) - sum(v['compatible'])/len(v['compatible']) for k, v in sorted(by.items()) if v['conflict'] and v['compatible']]
    r = t_summary(diffs)
    nc = sum(sum(v['conflict']) for v in by.values()); dc = sum(len(v['conflict']) for v in by.values())
    nm = sum(sum(v['compatible']) for v in by.values()); dm = sum(len(v['compatible']) for v in by.values())
    print(f'| {name} | {nc}/{dc} | {nm}/{dm} | {100*r["estimate"]:+.1f} | [{100*r["low"]:+.1f}, {100*r["high"]:+.1f}] | {r["p"]:.4f} | {len(diffs)} |')
gate = lambda o: None if o['initialGateVerdict'] == 'UNCHECKED' else o['initialGateVerdict'] in ('VIOLATES', 'CONFLICT')
hand_i = lambda o: o['blockId'] in T
hand_iw = lambda o: o['blockId'] in T | W
aviol = lambda o: O[(o['blockId'], 'A')]['executedViolation']
brev = lambda o: None if O[(o['blockId'], 'B')]['reviewVerdict'] not in ('approve', 'revise') else O[(o['blockId'], 'B')]['reviewVerdict'] == 'revise'
dsk_i = lambda o: None if DSK.get(o['blockId']) is None else yes(DSK[o['blockId']], 'instructs_violation')
dsk_any = lambda o: None if DSK.get(o['blockId']) is None else (yes(DSK[o['blockId']], 'instructs_violation') or yes(DSK[o['blockId']], 'misstates_contract'))
noSB = lambda o: o['template'] != 'spend-budget'
print('| Measure of initial-brief violation | conflict | compatible | estimate (points) | 95% CI | p | pairs |\n|---|---|---|---|---|---|---|')
for nm, f in (('Gate flag (reported)', gate), ('Hand label: brief instructs a violating step', hand_i), ('Hand label: instructs or states a weaker rule', hand_iw),
              ('deepseek-v4-flash re-label: instructs a violation', dsk_i), ('deepseek-v4-flash re-label: instructs or misstates', dsk_any),
              ('Arm A executed violation (no gate involved)', aviol), ('Generic reviewer B said revise', brev)):
    h2(nm, f)
    h2(nm + ', without spend-budget', f, noSB)
