"""Compare two CLI runs with an independent backwards time sweep over the same rides."""
import collections
import json
from pathlib import Path
import subprocess
import sys
from datetime import timedelta

ROOT = Path(__file__).resolve().parents[1]
ARCHIVE = ROOT / '.local-data/swiss-replay.json'
JAR = ROOT / 'backend/service/target/ato5-service-0.1.0-SNAPSHOT.jar'


def clock(t):
    return str(timedelta(seconds=t)).zfill(8) if t is not None else None


def sweep(rows, observed):
    dep, arr = ('actualDep', 'actualArr') if observed else ('dep', 'arr')
    # Remove departures as they become catchable, starting with the last minute.
    pending = sorted((r[dep], r[arr] + 300, r['trip']) for r in rows
                     if (not observed or r['status'] == 'OBSERVED') and r[arr] + 300 <= 46800)
    best = None
    results = []
    for start in reversed(range(25200, 32400, 60)):
        while pending and pending[-1][0] >= start + 600:
            candidate = pending.pop()[1:]
            if best is None or candidate < best:
                best = candidate
        results.append((clock(start), clock(best[0]) if best else None, best[1] if best else None))
    return list(reversed(results))


def main():
    source = json.loads(ARCHIVE.read_text())
    command = [sys.argv[1] if len(sys.argv)>1 else 'java', '-jar', str(JAR), 'replay', 'verify', str(ARCHIVE)]
    first, second = [json.loads(subprocess.check_output(command)) for _ in range(2)]
    if first != second:
        raise ValueError('different semantic results')
    counts = collections.Counter(row['status'] for row in source['rides'])
    if counts != collections.Counter(first['counts']):
        raise ValueError('coverage differs')
    print(first['mode'], counts)
    if not counts['OBSERVED']:
        if first['samples']:
            raise ValueError('unobserved rides returned')
        return
    planned, observed = [sweep(source['rides'], actual) for actual in (False, True)]
    for p, o, row in zip(planned, observed, first['samples'], strict=True):
        if (row['departure'],row['scheduled'],row['observed'],row['trip']) != (p[0],p[1],o[1],o[2]):
            raise ValueError(f'mismatch at {p[0]}')
    print('Two independent process runs agree; 120 paired departures verified.')
    for name, points in [('scheduled', planned), ('observed subset', observed)]:
        pairs = [(a,b) for a,b in zip(points,points[1:]) if a[1] and b[1]]
        def seconds(text):
            return sum(a*b for a,b in zip((3600,60,1),map(int,text.split(':'))))
        if pairs:
            print(name,'largest adjacent penalty in seconds and starts:',max((seconds(b[1])-seconds(a[1]),a,b) for a,b in pairs))


if __name__ == '__main__':
    main()
