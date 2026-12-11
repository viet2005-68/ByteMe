#!/usr/bin/env python3
"""Summarize k6 endpoints and Node read benchmark using medians across completed runs."""
import json
import statistics
import sys
from collections import defaultdict
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else 'benchmarks/results/full-suite-local')
groups = defaultdict(list)
for path in sorted((root / 'raw').glob('*.json')):
    try:
        scenario, rep = path.stem.rsplit('-', 1)
        if not rep.isdigit():
            continue
        m = json.loads(path.read_text())['metrics']
        for key, data in m.items():
            if not key.startswith('http_req_duration{ep:') or key == 'http_req_duration{ep:setup}':
                continue
            ep = key.split(':', 1)[1][:-1]
            fail = m.get(f'http_req_failed{{ep:{ep}}}', {})
            groups[(scenario, ep)].append((data.get('p(95)'), data.get('p(99)'), fail.get('value'), m.get(f'http_reqs{{ep:{ep}}}', {}).get('count')))
    except (KeyError, ValueError, OSError):
        continue
print('scenario,endpoint,runs,p95_ms,p99_ms,http_error_percent,requests')
for (scenario, ep), rows in sorted(groups.items()):
    med = lambda i: statistics.median(x[i] for x in rows if x[i] is not None) if any(x[i] is not None for x in rows) else None
    print(f'{scenario},{ep},{len(rows)},{round(med(0), 2)},{round(med(1), 2)},{round(med(2)*100, 2) if med(2) is not None else ""},{sum(x[3] or 0 for x in rows)}')
read = root / 'read-results.jsonl'
if read.exists():
    print('\nread_scenario,vus,endpoint,runs,p95_ms,successful_rps,error_percent')
    grouped = defaultdict(list)
    for line in read.read_text().splitlines():
        row = json.loads(line)
        for ep, result in row['endpoints'].items():
            grouped[(row['scenario'], row['vus'], ep)].append(result)
    for (scenario, vus, ep), rows in sorted(grouped.items()):
        median = lambda field: round(statistics.median(x[field] for x in rows if x[field] is not None), 2)
        print(f'{scenario},{vus},{ep},{len(rows)},{median("p95Ms")},{median("successfulRps")},{median("errorPercent")}')
