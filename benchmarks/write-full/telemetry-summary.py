#!/usr/bin/env python3
"""Compare checkout timers captured before/after each workload."""
import re,statistics,sys
from collections import defaultdict
from pathlib import Path
root=Path(sys.argv[1]); groups=defaultdict(list)
def metric(text,name):
    match=re.search(r'^'+re.escape(name)+r'(?:\{[^\n]*\})?\s+([0-9.eE+-]+)$',text,re.M)
    return float(match.group(1)) if match else 0.0
for path in sorted((root/'raw').glob('*.prometheus-after')):
    stem=path.name.removesuffix('.prometheus-after'); mode,_=stem.rsplit('-',1)
    before=path.with_name(stem+'.prometheus-before').read_text(); after=path.read_text()
    means={}
    for label,prefix in [('statement','byteme_checkout_stock_statement_seconds'),('hold','byteme_checkout_first_lock_held_seconds')]:
        count=metric(after,prefix+'_count')-metric(before,prefix+'_count')
        seconds=metric(after,prefix+'_sum')-metric(before,prefix+'_sum')
        means[label]=seconds/count*1000 if count>0 else None
    groups[mode].append(means)
for mode,rows in sorted(groups.items()):
    values=lambda field:[r[field] for r in rows if r[field] is not None]
    print(mode, 'runs',len(rows), *(f'{name}_mean_ms={statistics.median(values(name)):.2f}' for name in ('statement','hold') if values(name)))
