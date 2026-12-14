#!/usr/bin/env python3
"""Summarize global MySQL row waits and transaction duration deltas per run."""
import json, statistics, sys
from pathlib import Path
from collections import defaultdict
root=Path(sys.argv[1]); grouped=defaultdict(list)
def values(path):
    return {k:int(v) for k,v in (row.split('\t') for row in path.read_text().splitlines()[1:])}
for after in sorted((root/'raw').glob('*.locks-after.tsv')):
    stem=after.name.removesuffix('.locks-after.tsv'); mode,rep=stem.rsplit('-',1)
    before=values(after.with_name(stem+'.locks-before.tsv')); now=values(after)
    waits=now['Innodb_row_lock_waits']-before['Innodb_row_lock_waits']
    wait_ms=now['Innodb_row_lock_time']-before['Innodb_row_lock_time']
    tx_before=after.with_name(stem+'.transactions-before.tsv').read_text().splitlines()[1].split('\t')
    tx_after=after.with_name(stem+'.transactions-after.tsv').read_text().splitlines()[1].split('\t')
    count=int(tx_after[1])-int(tx_before[1]); duration=int(tx_after[2])-int(tx_before[2])
    m=json.loads(after.with_name(stem+'.json').read_text())['metrics']
    grouped[mode].append({'waits':waits,'wait_ms':wait_ms,'mean_wait_ms':wait_ms/waits if waits else 0,
        'transactions':count,'mean_transaction_ms':duration/count/1e9 if count else 0,
        'order_p95_ms':m.get('http_req_duration{ep:order}',m.get('checkout_success_duration',{})).get('p(95)',0),
        'order_rate':m.get('http_reqs{ep:order}',m.get('checkout_created',{})).get('rate',0)})
for mode,rows in sorted(grouped.items()):
    print(mode, 'runs',len(rows), *(f'{k}={statistics.median(x[k] for x in rows):.2f}' for k in rows[0]))
