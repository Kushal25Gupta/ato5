#!/usr/bin/env python3
"""Build narrow, version-locked local GTFS studies. See README.md."""
import argparse
import csv
import hashlib
import io
import json
import re
import zipfile
from collections import defaultdict
from datetime import date
from pathlib import Path

OUTPUT = Path(__file__).resolve().parents[1] / '.local-data'
START, ACCESS, EGRESS, CUTOFF = 7 * 3600, 600, 300, 13 * 3600
PINS = {
    'tokyo': '6f1287ad797be66718ee5f24948bfc473bbb35d7a2ffcd1488ac5fe070a8f4f3',
    'zurich': '65a4dfc45cb14dbe3e2aeef99b71c26fb99d40f5371f433b1cf704e0760380b4',
    'delhi': 'bd184a7e13907a223032b3b7886babe52ac16b6149f8404f508712b87492fc1b',
}
# Each pair is a through ride. A 'b' suffix splits a shared stop for a mandatory change.
LEGS = {
    'tokyo': [('317', '311'), ('414', '413')],
    'zurich': [('6000', '3000'), ('91067', '91299')],
    'delhi': [('71', '62'), ('62b', '50'), ('50b', '82')],
}
CHANGES = {'tokyo': [300], 'zurich': [420], 'delhi': [180, 300]}
ZONES = {'tokyo': 'Asia/Tokyo', 'zurich': 'Europe/Zurich', 'delhi': 'Asia/Kolkata'}
NOTES = {
    'tokyo': '東京都交通局・公共交通オープンデータ協議会 (Toei via ODPT). Assume 5 min at Morishita; not an operator transfer guarantee.',
    'zurich': 'SBB/open data timetable. Platforms grouped; 7 min HB to Bahnhofstrasse/HB per station transfer. No observed trips for this January date.',
    'delhi': 'ARCHIVED DMRC timetable (expired 2025); not current service. Assume separate trains with 3 min at Qutab Minar and 5 min at Rajiv Chowk. Not verified live departures.',
}


def rows(feed, table):
    with feed.open(table + '.txt') as raw:
        yield from csv.DictReader(io.TextIOWrapper(raw, encoding='utf-8-sig', newline=''))


def services(feed, day):
    key = day.strftime('%Y%m%d')
    weekday = 'monday tuesday wednesday thursday friday saturday sunday'.split()[day.weekday()]
    active = {r['service_id'] for r in rows(feed, 'calendar')
              if r['start_date'] <= key <= r['end_date'] and r[weekday] == '1'}
    if 'calendar_dates.txt' in feed.namelist():
        for row in rows(feed, 'calendar_dates'):
            if row['date'] == key:
                {'1': active.add, '2': active.discard}[row['exception_type']](row['service_id'])
    return active


def route_leg(city, row):
    if city == 'zurich':
        kind = int(row['route_type'])
        if 100 <= kind <= 117:
            return 0
        if kind == 900:
            return 1
        return None
    routes = ['3', '4'] if city == 'tokyo' else ['4', '3', '5']
    return routes.index(row['route_id']) if row['route_id'] in routes else None


def seconds(text):
    h, m, s = map(int, text.split(':'))
    return h * 3600 + m * 60 + s


def clock(t):
    return f'{t // 3600:02}:{t // 60 % 60:02}:{t % 60:02}'


def calls(feed, swiss):
    if not swiss:
        yield from rows(feed, 'stop_times')
        return
    # This pinned 1.7 GB table uses one record per line. Decode only station matches.
    station = re.compile(rb'"ch:1:sloid:(?:6000|3000|91067|91299)[:"]')
    with feed.open('stop_times.txt') as raw:
        header = next(raw).decode('utf-8-sig').strip().split(',')
        selected = (line.decode() for line in raw if station.search(line))
        yield from csv.DictReader(selected, fieldnames=header)


def timetable(feed, city, day):
    active = services(feed, day)
    routes = {r['route_id']: route_leg(city, r) for r in rows(feed, 'routes')}
    templates = ({r['trip_id'] for r in rows(feed, 'frequencies')}
                 if 'frequencies.txt' in feed.namelist() else set())
    trips = {r['trip_id']: routes[r['route_id']] for r in rows(feed, 'trips')
             if r['service_id'] in active and routes[r['route_id']] is not None
             and r['trip_id'] not in templates}
    swiss = city == 'zurich'
    pairs = defaultdict(dict)
    for row in calls(feed, swiss):
        trip = row['trip_id']
        if trip not in trips or row.get('timepoint') == '0':
            continue
        stop = row['stop_id'].split(':')[3] if swiss else row['stop_id']
        src, dst = LEGS[city][trips[trip]]
        if stop == src.removesuffix('b') and row['pickup_type'] in ('', '0'):
            pairs[trip]['src'] = int(row['stop_sequence']), seconds(row['departure_time'])
        if stop == dst and row['drop_off_type'] in ('', '0'):
            pairs[trip]['dst'] = int(row['stop_sequence']), seconds(row['arrival_time'])
    legs = [[] for _ in LEGS[city]]
    for trip, pair in pairs.items():
        if len(pair) != 2:
            continue
        i, depart = pair['src']
        j, arrive = pair['dst']
        if i < j and START <= depart < arrive <= CUTOFF:
            leg = trips[trip]
            legs[leg].append([trip, *LEGS[city][leg], depart, arrive])
    for leg in legs:
        leg.sort(key=lambda ride: (ride[3], ride[4], ride[0]))
    return legs


def reference(legs, changes):
    # Independent of the application router: in a fixed chain with free waiting,
    # the minimum attainable arrival dominates every later one, even with overtaking.
    paths = []
    arrivals = []
    for minute in range(120):
        ready = START + 60 * minute + ACCESS
        path = []
        for rides, change in zip(legs, changes + [EGRESS], strict=True):
            ride = min((r for r in rides if r[3] >= ready), key=lambda r: r[4], default=None)
            if ride is None or ride[4] + change > CUTOFF:
                raise ValueError(f'No complete journey at minute {minute}')
            path.append(f'{ride[0]} {clock(ride[3])}–{clock(ride[4])}')
            ready = ride[4] + change
        paths.append(' / '.join(path))
        arrivals.append(clock(ready))
    boundary = next(i for i in range(119) if arrivals[i] != arrivals[i + 1])
    for i in (boundary, boundary + 1):
        print(clock(START + 60 * i), paths[i], '→', arrivals[i])
    return arrivals


def build(city, source):
    with source.open('rb') as raw:
        digest = hashlib.file_digest(raw, 'sha256').hexdigest()
    if digest != PINS[city]:
        raise ValueError(f'Unqualified {city} archive: {digest}; see README.md')
    day = date(2025, 1, 8) if city == 'delhi' else date(2027, 1, 6)
    with zipfile.ZipFile(source) as feed:
        version = ('dmrc_static_gtfs_v1' if city == 'delhi'
                   else next(rows(feed, 'feed_info'))['feed_version'])
        stops = {r['stop_id']: r['stop_name'] for r in rows(feed, 'stops')}
        prefix = 'ch:1:sloid:' if city == 'zurich' else ''
        labels = {s: stops[prefix + s.removesuffix('b')] for leg in LEGS[city] for s in leg}
        if city == 'tokyo':
            for s, english in zip(labels, ['Funabori', 'Morishita S-11', 'Morishita E-13', 'Ryogoku']):
                labels[s] += ' / ' + english
        if city == 'delhi':
            labels['71'] = 'Millennium City Centre Gurugram / ' + labels['71']
        legs = timetable(feed, city, day)
    walks = [[LEGS[city][i][1], LEGS[city][i+1][0], t] for i, t in enumerate(CHANGES[city])]
    data = dict(city=city, date=day.isoformat(), zone=ZONES[city], sha256=digest,
                version=version, labels=labels, origin=LEGS[city][0][0], destination=LEGS[city][-1][1],
                walks=walks, rides=[r for leg in legs for r in leg],
                note=NOTES[city] + ' Snapshot only. Defaults: 10 min access and 5 min egress.')
    print(city, version, 'rides per leg:', [len(leg) for leg in legs])
    arrivals = reference(legs, CHANGES[city])
    OUTPUT.mkdir(exist_ok=True)
    (OUTPUT / f'{city}.json').write_text(json.dumps(data, ensure_ascii=False) + '\n', encoding='utf8')
    (OUTPUT / f'{city}.expected').write_text('\n'.join(arrivals) + '\n', encoding='ascii')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('city', choices=PINS)
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    build(args.city, args.archive)
