"""Swiss 40 v2: lock and evaluate 60 historical weekdays locally. No network I/O."""
import argparse
from collections import defaultdict
from contextlib import ExitStack, contextmanager
from datetime import date, timedelta
import hashlib
import json
from pathlib import Path
import warnings
from zipfile import BadZipFile, Path as ZipPath, ZipFile

import pilots
import swiss
from forecast_data import CONFIG, PLAN, days, matched_rows, schedules


VERSION = 'swiss-40-v2'
CATALOGUE = json.loads((PLAN / 'sources-v2.json').read_text())


def protocol():
    # The pilot used December dates after the annual timetable change. The new
    # study precedes that change, leaving one unused weekday between periods.
    first, last = date(2026, 9, 17), date(2026, 12, 11)
    period = (first + timedelta(days=i) for i in range((last - first).days + 1))
    weekdays = [d.isoformat() for d in period if d.weekday() < 5]
    plan = dict(CONFIG, version=VERSION, train=weekdays[:30], calibrate=weekdays[31:41],
                test=weekdays[42:])
    dates = days(plan)
    if (len(dates) != 60 or dates[-1] >= date.today()
            or set(dates) & (set(days(CONFIG)) | {swiss.DAY})):
        raise ValueError('Expected 60 completed, previously unused service dates')
    return plan


def digest(path):
    with path.open('rb') as raw:
        return hashlib.file_digest(raw, 'sha256').hexdigest()


def implementation():
    scripts = ('forecast_expand.py', 'forecast_data.py', 'forecast.py', 'swiss.py', 'pilots.py')
    return {name: digest(Path(__file__).with_name(name)) for name in scripts}


def encoded(data):
    return (json.dumps(data, indent=2, sort_keys=True, allow_nan=False) + '\n').encode()


def feed_dates(archive):
    with ZipFile(archive) as feed:
        info, = pilots.rows(feed, 'feed_info')
    if info['feed_publisher_name'] != 'SBB':
        raise ValueError(f'Expected an SBB GTFS snapshot: {archive}')
    return tuple(date.fromisoformat(info[k]) for k in
                 ('feed_version', 'feed_start_date', 'feed_end_date'))


def assign_feeds(archives, service_days):
    versions = {}
    for path in archives:
        release, first, last = feed_dates(path)
        issued = date.fromisoformat(CATALOGUE['gtfs'][path.name]['issued'][:10])
        if not path.stem.endswith(release.strftime('%Y%m%d')):
            raise ValueError(f'Unexpected GTFS version in {path}')
        # The publication timestamp can be days later than feed_version.
        first = max(first, issued + timedelta(days=1))
        if release in versions:
            raise ValueError(f'Ambiguous GTFS release: {release}')
        versions[release] = (path, first, last)
    groups = defaultdict(list)
    for day in service_days:
        releases = [r for r, (_, start, end) in versions.items() if r < day and start <= day <= end]
        if not releases:
            raise ValueError(f'No earlier applicable SBB timetable for {day}')
        release = max(releases)
        groups[versions[release][0]].append(day)
    return groups


def inventory(raw):
    sources = {**CATALOGUE['monthly'], **CATALOGUE['daily'], **CATALOGUE['gtfs']}
    missing = [name for name in sources if not (raw / name).is_file()]
    if missing:
        raise ValueError(f'Missing {len(missing)} source files: ' + ', '.join(missing))
    for name, meta in sources.items():
        if 'bytes' in meta and (raw / name).stat().st_size != meta['bytes']:
            raise ValueError('Unexpected catalogue size: ' + name)
    return [raw / name for name in sources]


@contextmanager
def evidence_files(raw, dates):
    """Read just the selected CSV members. Never extract the national archives."""
    with ExitStack() as stack:
        daily = {name[:10]: raw / name for name in CATALOGUE['daily']}
        selected = {str(d) for d in dates}
        for name in CATALOGUE['monthly']:
            archive = stack.enter_context(ZipFile(raw / name))
            for member in archive.namelist():
                key = Path(member).name[:10]
                if key not in selected or not member.lower().endswith('.csv'):
                    continue
                if key in daily:
                    raise ValueError('Duplicate IST member: ' + key)
                daily[key] = ZipPath(archive, member)
        if set(daily) != selected:
            raise ValueError('Expected exactly the planned IST service dates')
        yield daily


def assignments(raw, plan):
    archives = [raw / name for name in CATALOGUE['gtfs']]
    return assign_feeds(archives, days(plan))


def freeze(raw, lock):
    plan = protocol()
    sources = inventory(raw)
    groups = assignments(raw, plan)
    with evidence_files(raw, days(plan)) as daily:
        # Record the actual member names so an auditor can reproduce the selection.
        members = {day: path.at if isinstance(path, ZipPath) else path.name
                   for day, path in daily.items()}
    pins = {p.name: digest(p) for p in sources}
    if len(set(pins.values())) != len(pins):
        raise ValueError('Duplicated source bytes')
    manifest = dict(catalogue=CATALOGUE, protocol=plan, sha256=pins, implementation=implementation(),
                    members=members, assignments={p.name: list(map(str, dates)) for p, dates in groups.items()})
    payload = encoded(manifest)
    with lock.open('xb') as output:
        output.write(payload)
    return hashlib.sha256(payload).hexdigest()


def prepare(raw, lock, expected):
    payload = lock.read_bytes()
    if hashlib.sha256(payload).hexdigest() != expected:
        raise ValueError('Changed source lock')
    manifest = json.loads(payload)
    plan = protocol()
    if plan != manifest['protocol'] or CATALOGUE != manifest['catalogue']:
        raise ValueError('Changed study protocol or catalogue')
    if manifest['implementation'] != implementation():
        raise ValueError('Changed study implementation')
    for path in inventory(raw):
        swiss.verify(path, manifest['sha256'][path.name])
    output = {}
    with evidence_files(raw, days(plan)) as daily:
        for archive, dates in assignments(raw, plan).items():
            if manifest['assignments'][archive.name] != list(map(str, dates)):
                raise ValueError('Changed timetable assignments')
            with ZipFile(archive) as feed:
                planned = schedules(feed, dates)
            for day in dates:
                rows = matched_rows(day, planned[day], daily[str(day)])
                if not any(r[2] == 'OBSERVED' for r in rows):
                    raise ValueError(f'No observed endpoint pairs for {day}; check schema and service date')
                output[str(day)] = rows
    return output, manifest


def run(raw, lock, expected, output):
    # Imports deferred so collecting and locking inputs needs only Python 3.11+.
    from sklearn.exceptions import ConvergenceWarning
    from forecast import LOGIT, run_study
    if output.exists():
        raise FileExistsError('Use a new run directory; never reuse old weights')
    data, manifest = prepare(raw, lock, expected)
    with warnings.catch_warnings():
        warnings.simplefilter('error', ConvergenceWarning)
        report, weights = run_study(data, manifest['protocol'])
    report.update(lockSha256=expected, source=CATALOGUE['source'], candidateExported=weights is not None,
                  evidenceSha256=hashlib.sha256(encoded(data)).hexdigest())
    report_bytes = encoded(report)
    output.mkdir(parents=True)
    (output / 'evaluation.json').write_bytes(report_bytes)
    if weights is not None:
        candidate = dict(model=LOGIT, protocol=manifest['protocol'], offline=True, weights=weights,
                         evaluationSha256=hashlib.sha256(report_bytes).hexdigest())
        (output / 'candidate.json').write_bytes(encoded(candidate))
    print(report['counts'], report['gates'], 'offline candidate:', weights is not None)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('plan', help='Show exact service dates and fixed thresholds')
    freeze_parser = commands.add_parser('freeze', help='Pin source files before model fitting')
    run_parser = commands.add_parser('run', help='Recheck pins, fit and evaluate once')
    for command in (freeze_parser, run_parser):
        command.add_argument('raw', type=Path, help='Directory with the files named in forecast/sources-v2.json')
        command.add_argument('lock', type=Path, help='Source manifest')
    run_parser.add_argument('sha256', help='Recorded digest from freeze')
    run_parser.add_argument('output', type=Path, help='New private run directory')
    args = parser.parse_args()
    try:
        execute(args)
    except (ValueError, OSError, BadZipFile, KeyError) as error:
        parser.error(str(error))


def execute(args):
    pins = json.loads((PLAN / 'hashes.json').read_text())
    swiss.verify(PLAN / 'protocol.json', pins['plan'])
    swiss.verify(PLAN / 'PROTOCOL.md', pins['rules'])
    if args.command == 'plan':
        print(encoded(protocol()).decode(), end='')
    elif args.command == 'freeze':
        print(freeze(args.raw, args.lock))
    else:
        run(args.raw, args.lock, args.sha256, args.output)


if __name__ == '__main__':
    main()
