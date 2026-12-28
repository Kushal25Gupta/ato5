"""Prepare a date-isolated, pinned S7 evidence bundle; no training or network I/O."""
import argparse
from collections import Counter, defaultdict
from datetime import date
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

import pilots
import swiss

ROOT = Path(__file__).resolve().parents[1]
PLAN = ROOT / 'forecast'
CACHE = ROOT / '.local-data' / 'forecast.json'
CONFIG = json.loads((PLAN / 'protocol.json').read_text())
PARTS = ('train', 'calibrate', 'test')


def days(config):
    if any(not config[k] for k in PARTS):
        raise ValueError('Empty split')
    ordered = [date.fromisoformat(d) for k in PARTS for d in config[k]]
    if ordered != sorted(set(ordered)) or any(d.weekday() > 4 for d in ordered):
        raise ValueError('Require disjoint chronological weekdays')
    return ordered


def calendar(feed, dates):
    by_date = {day.strftime('%Y%m%d'): day for day in dates}
    active = {d: set() for d in dates}
    weekdays = 'monday tuesday wednesday thursday friday saturday sunday'.split()
    for row in pilots.rows(feed, 'calendar'):
        for key, day in by_date.items():
            if row['start_date'] <= key <= row['end_date'] and row[weekdays[day.weekday()]] == '1':
                active[day].add(row['service_id'])
    if 'calendar_dates.txt' not in feed.namelist():
        return active
    for row in pilots.rows(feed, 'calendar_dates'):
        day = by_date.get(row['date'])
        if day:
            pool = active[day]
            {'1': pool.add, '2': pool.discard}[row['exception_type']](row['service_id'])
    return active


def schedules(feed, dates):
    """Read the national stop-time table once, not once per split or day."""
    valid = calendar(feed, dates)
    routes = {r['route_id'] for r in pilots.rows(feed, 'routes') if pilots.route_leg('zurich',r) == 0}
    templates = ({r['trip_id'] for r in pilots.rows(feed, 'frequencies')}
                 if 'frequencies.txt' in feed.namelist() else set())
    pairs = defaultdict(dict)
    for call in pilots.calls(feed, True):
        station = call['stop_id'].split(':')[3]
        if call.get('timepoint') == '0':
            continue
        seq = int(call['stop_sequence'])
        if station == '6000' and call['pickup_type'] in ('', '0'):
            pairs[call['trip_id']]['dep'] = seq, pilots.seconds(call['departure_time'])
        if station == '3000' and call['drop_off_type'] in ('', '0'):
            pairs[call['trip_id']]['arr'] = seq, pilots.seconds(call['arrival_time'])
    result = {day: [] for day in dates}
    for row in pilots.rows(feed, 'trips'):
        trip = row['trip_id']
        pair = pairs.get(trip)
        if not pair or len(pair) != 2 or trip in templates or row['route_id'] not in routes:
            continue
        i, dep = pair['dep']
        j, arr = pair['arr']
        if i < j and pilots.START <= dep < arr <= pilots.CUTOFF:
            for day in dates:
                if row['service_id'] in valid[day]:
                    result[day].append((dep,arr,row['original_trip_id']))
    return result


def matched_rows(day, trips, raw):
    """Join only the scheduled corridor on the pinned service date."""
    if not trips:
        raise ValueError('Empty timetable ' + day.isoformat())
    calls = swiss.endpoints(raw, day)
    seen = Counter(t[2] for t in trips)
    rows = []
    for dep, arr, identity in sorted(trips):
        status, start, end = ('AMBIGUOUS', None, None)
        if identity and seen[identity] == 1:
            status, start, end = swiss.classify(calls.get(identity, {}), dep, arr, day)
        rows.append([dep, arr, status, start, end])
    return rows


def build(archive, folder):
    pins = json.loads((PLAN / 'hashes.json').read_text())
    swiss.verify(archive, pins['schedule'])
    with ZipFile(archive) as feed:
        planned = schedules(feed, days(CONFIG))
    output = {}
    for day, trips in planned.items():
        key = day.isoformat()
        raw = folder / (key + '.csv')
        swiss.verify(raw, pins[key])
        rows = matched_rows(day, trips, raw)
        print(key,dict(Counter(r[2] for r in rows)))
        output[key] = rows
    data = json.dumps(output,sort_keys=True, separators=(',',':')).encode()
    print('bundle',hashlib.sha256(data).hexdigest())
    CACHE.parent.mkdir(exist_ok=True)
    CACHE.write_bytes(data)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive',type=Path)
    parser.add_argument('folder',type=Path)
    args = parser.parse_args()
    build(args.archive,args.folder)
