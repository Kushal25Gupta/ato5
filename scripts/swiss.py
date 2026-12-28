#!/usr/bin/env python3
"""Build the dated Winterthur → Zürich HB rail replay. See README.md."""
import argparse
from collections import Counter, defaultdict
import csv
from datetime import date, datetime
import hashlib
import json
from pathlib import Path
import zipfile

import pilots

DAY = date(2026, 12, 23)
LOCAL_DAY = DAY.strftime('%d.%m.%Y')
IST_HASH = 'be4f41df35f150166c88e9326cc79d0f5e40f95de4dac4e4c0608b92e1da12f5'
STATIONS = {'ch:1:sloid:6000': '8506000', 'ch:1:sloid:3000': '8503000'}


def verify(path, expected):
    with path.open('rb') as raw:
        digest = hashlib.file_digest(raw, 'sha256').hexdigest()
    if digest != expected:
        raise ValueError(f'Unqualified input {path}: {digest}; see README.md')


def endpoints(path, day=DAY):
    local_day = day.strftime('%d.%m.%Y')
    by_journey = defaultdict(lambda: defaultdict(list))
    with path.open(encoding='utf-8-sig', newline='') as raw:
        # One line per call in this pinned CSV; avoid parsing unrelated stations.
        selected = (line for line in raw if ';8506000;' in line or ';8503000;' in line)
        header = next(csv.reader([next(raw)], delimiter=';'))
        for row in csv.DictReader(selected, fieldnames=header, delimiter=';'):
            if (row['BETRIEBSTAG'] == local_day and row['PRODUKT_ID'] == 'Zug'
                    and STATIONS.get(row['SLOID']) == row['BPUIC']):
                by_journey[row['FAHRT_BEZEICHNER']][row['SLOID']].append(row)
    return by_journey


def local_seconds(text, day=DAY):
    stamp = datetime.strptime(text, '%d.%m.%Y %H:%M:%S')
    return (stamp.date() - day).days * 86400 + pilots.seconds(stamp.time().isoformat())


def classify(pair, dep, arr, day=DAY):
    local_day = day.strftime('%d.%m.%Y')
    origin, destination = (pair.get(station, []) for station in STATIONS)
    if len(origin) > 1 or len(destination) > 1:
        return 'AMBIGUOUS', None, None
    if not origin or not destination:
        return 'MISSING', None, None
    a, b = origin[0], destination[0]
    if (a['ABFAHRTSZEIT'] != local_day + ' ' + pilots.clock(dep)[:5]
            or b['ANKUNFTSZEIT'] != local_day + ' ' + pilots.clock(arr)[:5]
            or a['BETREIBER_ID'] != b['BETREIBER_ID']
            or any(r['ZUSATZFAHRT_TF'] != 'false' for r in (a, b))):
        return 'AMBIGUOUS', None, None
    if any(r['FAELLT_AUS_TF'] == 'true' for r in (a, b)):
        return 'CANCELLED', None, None
    if any(r['DURCHFAHRT_TF'] == 'true' for r in (a, b)):
        return 'SKIPPED', None, None
    statuses = {a['AB_PROGNOSE_STATUS'], b['AN_PROGNOSE_STATUS']}
    if not a['AB_PROGNOSE'] or not b['AN_PROGNOSE']:
        return 'MISSING', None, None
    if statuses == {'REAL'}:
        start, end = local_seconds(a['AB_PROGNOSE'], day), local_seconds(b['AN_PROGNOSE'], day)
        if start < end:
            return 'OBSERVED', start, end
        return 'AMBIGUOUS', None, None
    if statuses <= {'REAL', 'PROGNOSE', 'GESCHAETZT'}:
        return 'ESTIMATED', None, None
    return 'MISSING', None, None


def build(archive, evidence):
    verify(archive, pilots.PINS['zurich'])
    verify(evidence, IST_HASH)
    with zipfile.ZipFile(archive) as feed:
        scheduled = pilots.timetable(feed, 'zurich', DAY)[0]
        ids = {r[0] for r in scheduled}
        journeys = {r['trip_id']: r['original_trip_id'] for r in pilots.rows(feed, 'trips')
                    if r['trip_id'] in ids}
    counts = Counter(journeys.values())
    calls = endpoints(evidence)
    rides = []
    for trip, _, _, dep, arr in scheduled:
        journey = journeys[trip]
        if not journey or counts[journey] != 1:
            status, start, end = 'AMBIGUOUS', None, None
        else:
            status, start, end = classify(calls.get(journey, {}), dep, arr)
        rides.append(dict(trip=trip, dep=dep, arr=arr, actualDep=start, actualArr=end, status=status))
        if status != 'OBSERVED' or journey.endswith((':1510-001', ':1514-001')):
            print(journey, rides[-1])
    data = dict(date=DAY.isoformat(), scheduleHash=pilots.PINS['zurich'], evidenceHash=IST_HASH, rides=rides)
    pilots.OUTPUT.mkdir(exist_ok=True)
    (pilots.OUTPUT / 'swiss-replay.json').write_text(json.dumps(data) + '\n', encoding='utf8')
    print(len(rides), 'scheduled:', dict(Counter(r['status'] for r in rides)))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('evidence', type=Path)
    args = parser.parse_args()
    build(args.archive, args.evidence)
