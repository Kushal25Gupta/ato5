"""Warm synchronous HTTP check. Linux, Python 3.10+, packaged service, local NYC files."""
import argparse
import csv
import hashlib
import http.client
import json
import math
import os
from pathlib import Path
import re
import subprocess
import tempfile
import threading
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor

ORIGINS = ('LI:171', 'LI:102')
DEST = 'NYC:TimesSquare'


def cases(data):
    expected = {origin: [] for origin in ORIGINS}
    with (data / 'arrivals.csv').open(newline='') as f:
        for row in csv.DictReader(f):
            if row['destination'] == DEST:
                expected[row['origin']].append(tuple('2027-01-06T' + row[key] + '-05:00'
                                                     for key in ('departure', 'arrival')))
    for points in expected.values():
        points.sort()
        if [p[0] for p in points] != [f'2027-01-06T{h:02}:{m:02}:00-05:00'
                                     for h in (7, 8) for m in range(60)]:
            raise ValueError('Expected 120 matched morning departures per origin')
    return expected


def worker(port, barrier, lane, count, expected):
    results = []
    client = http.client.HTTPConnection('127.0.0.1', port, timeout=20)
    barrier.wait(timeout=10)
    try:
        for i in range(count):
            origin = ORIGINS[(lane + i) % 2]
            body = json.dumps(dict(city='nyc', origin=origin, destination=DEST, minutes=120))
            start = time.perf_counter()
            try:
                client.request('POST', '/v1/simulations', body, {'Content-Type': 'application/json'})
                response = client.getresponse()
                raw = response.read()
                elapsed = (time.perf_counter() - start) * 1000
            except (OSError, http.client.HTTPException) as exc:
                client.close()
                results.append((type(exc).__name__, (time.perf_counter() - start) * 1000))
                continue
            status = str(response.status)
            if status == '200':
                try:
                    doc = json.loads(raw)
                    points = [(s['departure'], s['arrival']) for s in doc['samples']
                              if s['status'] == 'REACHABLE']
                    if (doc['origin'] != origin or doc['destination'] != DEST or
                            len(doc['samples']) != 120 or points != expected[origin]):
                        status = 'mismatch'
                except (KeyError, ValueError, TypeError):
                    status = 'invalid'
            results.append((status, elapsed))
    finally:
        client.close()
    return results


def summary(results):
    counts = Counter(code for code, _ in results)
    ok = sorted(ms for code, ms in results if code == '200')
    pct = [ok[math.ceil(p * len(ok) / 100) - 1] for p in (50, 95, 99)] if ok else []
    print(dict(counts), 'verified ms p50/p95/p99:', [round(v, 2) for v in pct], flush=True)
    return len(ok) == len(results) and pct[1] < 1000


def measure(port, concurrency, expected):
    total = []
    wall = 0
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        for repeat in range(6):
            barrier = threading.Barrier(concurrency)
            start = time.perf_counter()
            n = (40 if repeat == 0 else 200) // concurrency
            runs = [pool.submit(worker, port, barrier, i, n, expected) for i in range(concurrency)]
            rows = [row for run in runs for row in run.result()]
            duration = time.perf_counter() - start
            print('clients', concurrency, 'round', repeat, f'{duration:.3f}s', end=' ')
            summary(rows)
            if repeat:
                total.extend(rows)
                wall += duration
            elif not any(code == '200' for code, _ in rows):
                raise RuntimeError('No verified warmup response')
    print(f'Measured {wall:.3f}s, {sum(c == "200" for c, _ in total)/wall:.2f} verified/s')
    return summary(total)


def start_service(proc, log):
    start = time.monotonic()
    while proc.poll() is None and time.monotonic() - start < 120:
        match = re.search(r'Tomcat started on port (\d+)', log.read_text())
        if match:
            print(f'JVM launch to port discovery: {time.monotonic()-start:.2f}s')
            return int(match[1])
        time.sleep(.1)
    raise RuntimeError('Service did not start: ' + log.read_text()[-1000:])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, default=Path('backend/service/target/ato5-service-0.1.0-SNAPSHOT.jar'))
    data = Path('.local-data').resolve()
    jar = parser.parse_args().jar.resolve()
    expected = cases(data)
    for path in (jar, data/'lirr.zip', data/'subway.zip', data/'arrivals.csv'):
        print(path.name, hashlib.sha256(path.read_bytes()).hexdigest())
    command = ['java', '-Xmx2g', '-jar', str(jar), '--server.address=127.0.0.1',
               '--server.port=0', '--ato5.data=' + str(data)]
    env = {k: v for k, v in os.environ.items() if k in ('PATH', 'LANG', '_JAVA_OPTIONS')}
    with tempfile.TemporaryDirectory() as tmp:
        log = Path(tmp) / 'service.log'
        with log.open('w') as output, subprocess.Popen(command, cwd=tmp, env=env,
                stdout=output, stderr=subprocess.STDOUT) as proc:
            try:
                port = start_service(proc, log)
                passed = measure(port, 5, expected)
                if not passed:
                    print('Five-client gate failed. Diagnostic only:')
                    measure(port, 4, expected)
                return 0 if passed else 1
            finally:
                if proc.poll() is None:
                    try:
                        status = Path(f'/proc/{proc.pid}/status').read_text()
                        print(next(line for line in status.splitlines() if line.startswith('VmHWM:')))
                    finally:
                        proc.terminate()
                        try:
                            proc.wait(timeout=10)
                        except subprocess.TimeoutExpired:
                            proc.kill()


if __name__ == '__main__':
    raise SystemExit(main())
