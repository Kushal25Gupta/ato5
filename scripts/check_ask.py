"""Check the 50 public questions against an already-running loopback ato5 server."""
import argparse
from collections import Counter
import csv
from http.client import HTTPConnection
import json
from pathlib import Path

CASES = Path(__file__).resolve().parents[1] / 'backend/service/src/test/resources/ask-questions.tsv'
ROUTE = dict(city='nyc', origin='LI:171', destination='NYC:TimesSquare')


def request(port, payload=None):
    connection = HTTPConnection('127.0.0.1', port, timeout=40)
    try:
        if payload is None:
            connection.request('GET', '/v1/ask')
        else:
            connection.request('POST', '/v1/ask', json.dumps(payload), {'Content-Type': 'application/json'})
        response = connection.getresponse()
        return response.status, json.loads(response.read())
    finally:
        connection.close()


def check(case, status, data):
    if case['tool'] == 'clarify':
        return status == 422
    if status != 200 or data['tool'] != case['tool'] or not data['answer'].strip():
        return False
    if any(data['route'][key] != case[key] for key in ROUTE):
        return False
    index = None if case['index'] == '-' else int(case['index'])
    if index != data['index']:
        return False
    if case['tool'] == 'delay_train':
        return data['delay']['delaySeconds'] == int(case['minutes']) * 60
    if case['tool'] == 'latest_departure' and index is not None:
        return data['arrival'][11:19] <= case['time'] + ':00'
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=8080)
    parser.add_argument('--allow-cloud', action='store_true', help='Allow up to 100 potentially billable Gemini requests')
    args = parser.parse_args()
    status, data = request(args.port)
    if status != 200 or data.get('provider') not in ('local', 'api-key', 'vertex-adc'):
        parser.error('No recognized ato5 provider at this port.')
    provider = data['provider']
    if provider != 'local' and not args.allow_cloud:
        parser.error('Cloud provider selected. No questions sent. Review cost and use --allow-cloud to confirm.')
    with CASES.open(encoding='utf-8') as source:
        cases = list(csv.DictReader(source, delimiter='\t'))
    if len(cases) != 50:
        parser.error('Expected exactly 50 cases')
    counts = Counter()
    failures = []
    for index, case in enumerate(cases, 1):
        status, answer = request(args.port, dict(question=case['question'], route=ROUTE))
        if status >= 500 or status == 429:
            raise SystemExit(f'Stopped at case {index}: HTTP {status}. Check configuration, NYC feeds and quota.')
        if not check(case, status, answer):
            failures.append(index)
        counts[answer.get('source', f'HTTP {status}')] += 1
    print(f'{provider}: {len(cases)-len(failures)}/{len(cases)} expected outcomes; {dict(counts)}')
    if failures:
        raise SystemExit(f'Unexpected outcomes: {failures}')


if __name__ == '__main__':
    main()
