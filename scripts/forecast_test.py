"""Offline checks; synthetic edge cases, no fitting on held-out outcomes."""
from dataclasses import replace
from datetime import date
import unittest

from forecast import Case, CONFIG, cases, days, metrics, outcome, predict, rates
from swiss import classify, local_seconds


class ForecastTest(unittest.TestCase):
    def test_day_separation(self):
        self.assertEqual(len(days(CONFIG)),7)
        for test in [CONFIG['train'],['2026-12-26'],[]]:
            with self.assertRaises(ValueError):
                days(dict(CONFIG,test=test))

    def test_actual_is_label_only(self):
        def sample(status, dep, arr):
            return next(cases('demo',[[26100,27600,status,dep,arr]]))
        yes = sample('OBSERVED',26100,27600)
        self.assertEqual(yes.label,1)
        self.assertEqual(yes.features,(0,0,1,5))
        self.assertEqual(sample('OBSERVED',26099,27600),replace(yes,label=0))
        self.assertEqual(sample('OBSERVED',26100,27601),replace(yes,label=0))
        self.assertEqual(sample('CANCELLED',None,None),replace(yes,label=0))
        self.assertEqual(sample('ESTIMATED',26100,27600),replace(yes,label=None))

    def test_unknown_is_not_late(self):
        rides = [[1,2,'MISSING',None,None]]
        self.assertIsNone(outcome(rides,1,2))
        self.assertEqual(outcome(rides+[[1,2,'OBSERVED',1,2]],1,2),1)

    def test_s5_date_default_and_previous_day(self):
        self.assertEqual(local_seconds('23.12.2026 00:01:00'),60)
        self.assertEqual(local_seconds('21.12.2026 23:59:59',date(2026,12,22)),-1)
        self.assertEqual(classify({},1,2,date(2026,12,22))[0],'MISSING')

    def test_smoothing_sparse_fallback(self):
        c = Case('d',14,(),1)
        self.assertEqual(rates([c]*20+[replace(c,band=15,label=0)], [c,replace(c,band=15)]),[21/22,21/23])

    def test_test_labels_cannot_affect_predictions(self):
        train = [Case('a',14,(i,i,i,i),int(i>3)) for i in range(8)]
        cal = [replace(c,day='b') for c in train]
        target = [replace(c,day='c') for c in train]
        changed = [replace(c,label=1-c.label) for c in target]
        self.assertEqual(predict(train,cal,target),predict(train,cal,changed))
        self.assertFalse(predict(train,cal[:2],target)[1])

    def test_metrics_exact_and_empty_bins(self):
        rows = [Case('d',15,(),y) for y in (0,1,None,0)]
        m = metrics(rows,[0.9,1,1,0])
        self.assertAlmostEqual(m['brier'],0.27)
        self.assertAlmostEqual(m['ece'],0.3)
        self.assertEqual((m['recommended'],m['late'],m['known']),(2,1,3))
        self.assertEqual(m['bins'][-1]['n'],2)
        self.assertIsNone(metrics([rows[2]],[1])['brier'])


if __name__ == '__main__':
    unittest.main()
