"""Tiny artificial files exercise the workflow; not measurements or model evidence."""
from contextlib import redirect_stdout
from datetime import date
import io
import json
from math import exp
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from forecast import CONFIG, LOGIT, run_study
from forecast_data import days
from forecast_expand import CATALOGUE, assign_feeds, digest, freeze, prepare, protocol, run


# Every ten minutes, 07:20–09:20. A 20-minute ride leaves five minutes to wait.
def clock(minutes):
    return f'{minutes // 60:02}:{minutes % 60:02}'


DEPARTURES = range(440, 561, 10)


def timetable(path, release):
    with ZipFile(path, 'w') as feed:
        feed.writestr('feed_info.txt', 'feed_publisher_name,feed_version,feed_start_date,feed_end_date\n'
                      f'SBB,{release},20260917,20261211\n')
        feed.writestr('calendar.txt', 'service_id,start_date,end_date,monday,tuesday,wednesday,thursday,friday\n'
                      'only,20260917,20261211,1,1,1,1,1\n')
        feed.writestr('routes.txt', 'route_id,route_type\ntrain,100\n')
        feed.writestr('trips.txt', 'trip_id,original_trip_id,service_id,route_id\n' + ''.join(
            f'{t},service{t},only,train\n' for t in DEPARTURES))
        feed.writestr('stop_times.txt', 'trip_id,stop_id,stop_sequence,departure_time,arrival_time,pickup_type,drop_off_type\n' + ''.join(
            f'{t},"ch:1:sloid:6000",1,{clock(t)}:00,,0,0\n'
            f'{t},"ch:1:sloid:3000",2,,{clock(t+20)}:00,0,0\n' for t in DEPARTURES))


def evidence(day, delay=0):
    local = day.strftime('%d.%m.%Y')
    rows = ['BETRIEBSTAG;PRODUKT_ID;FAHRT_BEZEICHNER;BETREIBER_ID;ZUSATZFAHRT_TF;FAELLT_AUS_TF;'
            'DURCHFAHRT_TF;SLOID;BPUIC;ABFAHRTSZEIT;ANKUNFTSZEIT;AB_PROGNOSE;AN_PROGNOSE;'
            'AB_PROGNOSE_STATUS;AN_PROGNOSE_STATUS']
    for t in DEPARTURES:
        common = f'{local};Zug;service{t};fixture;false;false;false;'
        rows.append(common + f'ch:1:sloid:6000;8506000;{local} {clock(t)};;{local} {clock(t)}:00;;REAL;')
        rows.append(common + f'ch:1:sloid:3000;8503000;;{local} {clock(t+20)};;{local} {clock(t+20+delay)}:00;;REAL')
    return '\n'.join(rows) + '\n'


class CatalogueTest(unittest.TestCase):
    def test_planned_dates_have_published_sources(self):
        daily = {name[:10] for name in CATALOGUE['daily']}
        monthly = {name[-11:-4] for name in CATALOGUE['monthly']}
        self.assertEqual((len(daily), len(monthly), len(CATALOGUE['gtfs'])), (9, 3, 5))
        for day in days(protocol()):
            self.assertTrue(str(day) in daily or str(day)[:7] in monthly)
            self.assertTrue(any(item['issued'][:10] < str(day) for item in CATALOGUE['gtfs'].values()))


class ExpansionTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.raw = Path(temp.name)
        self.lock = self.raw / 'lock.json'
        self.output = self.raw / 'result'
        self.dates = days(protocol())
        self.old, self.new = self.raw / 'gtfs_20260915.zip', self.raw / 'gtfs_20261028.zip'
        timetable(self.old, '20260915')
        timetable(self.new, '20261028')
        # Issue dates can lag the GTFS feed version, even across a holdout boundary.
        feeds = {self.old.name: {'issued':'2026-09-16'}, self.new.name: {'issued':'2026-10-30'}}
        daily = {}
        self.monthly = self.raw / 'fixture.zip'
        with ZipFile(self.monthly, 'w') as archive:
            for day in self.dates:
                if day.month == 12:
                    name = f'{day}.csv'
                    (self.raw / name).write_text(evidence(day))
                    daily[name] = {}
                else:
                    archive.writestr(f'data/{day}_IstDaten.csv', evidence(day))
        fixture = dict(source='fixture', gtfs=feeds, daily=daily, monthly={self.monthly.name: {}})
        self.enterContext(patch.dict(CATALOGUE, fixture, clear=True))

    def test_split_lock(self):
        plan = protocol()
        self.assertEqual([len(plan[k]) for k in ('train', 'calibrate', 'test')], [30, 10, 20])
        self.assertEqual((plan['train'][0], plan['test'][0], plan['test'][-1]),
                         ('2026-09-17', '2026-11-16', '2026-12-11'))
        self.assertFalse(set(days(CONFIG)) & set(self.dates))
        with self.assertRaisesRegex(ValueError, 'Changed scenario or gate'):
            run_study({}, dict(plan, maxECE=1))

    def test_schedule_must_be_earlier_and_cover_service_day(self):
        groups = assign_feeds([self.new, self.old], self.dates)
        self.assertEqual(groups[self.old][-1], date(2026, 10, 30))
        self.assertEqual(groups[self.new][0], date(2026, 11, 2))
        for day in [date(2026, 10, 29), date(2026, 10, 30), date(2026, 12, 14)]:
            with self.assertRaisesRegex(ValueError, 'No earlier applicable'):
                assign_feeds([self.new], [day])

    def test_no_substitution_or_duplicate_days(self):
        csv = self.raw / f'{self.dates[-1]}.csv'
        csv.unlink()
        with self.assertRaisesRegex(ValueError, 'Missing 1 source'):
            freeze(self.raw, self.lock)
        csv.write_text(evidence(self.dates[-2]))
        with self.assertRaisesRegex(ValueError, 'Duplicated source'):
            freeze(self.raw, self.lock)

    def test_ambiguous_archive_member(self):
        with ZipFile(self.monthly, 'a') as archive:
            archive.writestr('copy/2026-09-17_IstDaten.csv', 'duplicate')
        with self.assertRaisesRegex(ValueError, 'Duplicate IST member'):
            freeze(self.raw, self.lock)

    def test_no_timetable_substitution_on_wrong_service_day(self):
        # Unique file bytes, but the service day inside the file does not match.
        wrong = self.raw / f'{self.dates[-1]}.csv'
        wrong.write_text(evidence(self.dates[-2], delay=2))
        pin = freeze(self.raw, self.lock)
        with self.assertRaisesRegex(ValueError, 'No observed endpoint pairs'):
            run(self.raw, self.lock, pin, self.output)
        self.assertFalse(self.output.exists())

    def test_reject_changed_lock_or_sources(self):
        pin = freeze(self.raw, self.lock)
        with self.assertRaises(FileExistsError):
            freeze(self.raw, self.lock)
        with self.assertRaisesRegex(ValueError, 'Changed source lock'):
            prepare(self.raw, self.lock, 'not-the-digest')
        (self.raw / f'{self.dates[-1]}.csv').write_text('changed')
        with self.assertRaisesRegex(ValueError, 'Unqualified input'):
            prepare(self.raw, self.lock, pin)
        (self.raw / f'{self.dates[-1]}.csv').write_text(evidence(self.dates[-1]))
        with self.old.open('ab') as archive:
            archive.write(b'changed')
        with self.assertRaisesRegex(ValueError, 'Unqualified input'):
            prepare(self.raw, self.lock, pin)

    def fit(self):
        pin = freeze(self.raw, self.lock)
        with redirect_stdout(io.StringIO()):
            run(self.raw, self.lock, pin, self.output)
        report = self.output / 'evaluation.json'
        return json.loads(report.read_text()), digest(report)

    def test_no_export_on_one_bad_day_even_when_pooled_brier_wins(self):
        day = self.dates[-1]
        (self.raw / f'{day}.csv').write_text(evidence(day, delay=60))
        report, _ = self.fit()
        self.assertTrue(report['gates']['Lower pooled Brier score'])
        self.assertFalse(report['gates']['Lower Brier score on every test day'])
        self.assertFalse(report['candidateExported'])
        self.assertFalse((self.output / 'candidate.json').exists())

    def test_pass_exports_only_evaluated_pipeline_and_rejects_stale_directory(self):
        report, report_hash = self.fit()
        self.assertTrue(all(report['gates'].values()))
        candidate = json.loads((self.output / 'candidate.json').read_text())
        self.assertEqual(candidate['evaluationSha256'], report_hash)
        self.assertTrue(candidate['offline'])
        # Independently reconstruct probabilities from exported fields, without sklearn.
        w = candidate['weights']
        squared = []
        for i in range(115):
            wait = (5-i) % 10
            features = [5-wait, wait, int(wait <= 5), 5+i]
            score = w['intercept'] + sum((x-m)/s*c for x,m,s,c in zip(
                features, w['mean'], w['scale'], w['coefficients'], strict=True))
            p = 1 / (1 + exp(-(w['sigmoidSlope'] * score + w['sigmoidIntercept'])))
            squared.append((p - int(wait <= 5))**2)
        self.assertAlmostEqual(sum(squared)/115, report['results'][LOGIT]['brier'], places=12)
        with self.assertRaises(FileExistsError):
            run(self.raw, self.lock, digest(self.lock), self.output)


if __name__ == '__main__':
    unittest.main()
