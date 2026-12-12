#!/usr/bin/env python3
"""Print per-workload endpoint medians and validation results."""
import glob,json,statistics,sys
from collections import defaultdict
from pathlib import Path
root=Path(sys.argv[1] if len(sys.argv)>1 else 'benchmarks/results/write-full-local')
groups=defaultdict(list)
for path in sorted((root/'raw').glob('*.json')):
    if path.name.endswith('.invariant.json'): continue
    mode,rep=path.stem.rsplit('-',1)
    if not rep.isdigit(): continue
    metrics=json.loads(path.read_text())['metrics']
    invariant=json.loads((path.parent/f'{mode}-{rep}.invariant.json').read_text())
    groups[mode].append((metrics,invariant))
all_valid = bool(groups)
for mode, runs in sorted(groups.items()):
    bad=sum(r[0].get('checks',{}).get('fails',0) for r in runs)
    all_valid = all_valid and bad == 0 and all(r[0].get('checks',{}).get('passes',0) > 0 and r[1]['stock_ok'] and r[1]['invalid_admin_prices'] in (None, 0) for r in runs)
    print(f'\n{mode}: runs={len(runs)}, checks_failed={bad}, stock_ok={all(r[1]["stock_ok"] for r in runs)}')
    for ep in ('add','update','remove','order','cancel','confirm','processing','complete','admin'):
        samples=[m[f'http_req_duration{{ep:{ep}}}']['p(95)'] for m,_ in runs if f'http_req_duration{{ep:{ep}}}' in m and m.get(f'http_reqs{{ep:{ep}}}',{}).get('count',0)>0 and m[f'http_req_duration{{ep:{ep}}}'].get('p(95)') is not None]
        if samples: print(f'  {ep}: median_p95_ms={statistics.median(samples):.2f}')

if not all_valid:
    sys.exit(1)
