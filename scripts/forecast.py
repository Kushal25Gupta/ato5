"""Frozen Swiss 40 experiment. No live predictions or fitted model deserialization."""
import argparse
import hashlib
import json
import platform
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
from statistics import fmean
import warnings

import numpy as np
import scipy
import sklearn
from sklearn.exceptions import ConvergenceWarning
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import brier_score_loss
from sklearn.preprocessing import StandardScaler

from forecast_data import CACHE, CONFIG, PARTS, PLAN, ROOT, days

BASE = 'weekday-rate-v1'
LOGIT = 'on-time-logit-v1'
REPORT = ROOT / 'backend/service/src/main/resources/static/evaluation.json'


@dataclass(frozen=True)
class Case:
    day: str
    band: int
    features: tuple
    label: int | None


def outcome(trips, ready, latest):
    # Even one witness is sufficient for a positive label. Missing trips cannot
    # prove a negative; never infer a delay bound from the timetable.
    unknown = False
    for _, _, status, dep, arr in trips:
        if status == 'OBSERVED':
            if ready <= dep < arr <= latest:
                return 1
        elif status not in ('CANCELLED', 'SKIPPED'):
            unknown = True
    return None if unknown else 0


def cases(day, rows):
    planned = [(dep, arr) for dep, arr, *_ in rows]
    for i in range(CONFIG['samples']):
        initial = CONFIG['start'] + 60*i
        leave = initial + CONFIG['snooze']
        ready = leave + CONFIG['access']
        latest = initial + CONFIG['budget'] - CONFIG['egress']
        available = [(dep, arr) for dep, arr in planned if dep >= ready]
        if not available:
            raise ValueError('Timetable does not span the study window')
        features = ((latest - min(a for _, a in available))/60,
                    (min(d for d, _ in available) - ready)/60,
                    sum(a <= latest for _, a in available), (leave-CONFIG['start'])/60)
        yield Case(day, leave//(60*CONFIG['bandMinutes']), features, outcome(rows,ready,latest))


def rates(train, target):
    def rate(group):
        return (sum(c.label for c in group)+CONFIG['prior'])/(len(group)+2*CONFIG['prior'])
    fallback = rate(train)
    values = {}
    for band in {c.band for c in train}:
        group = [c for c in train if c.band == band]
        values[band] = rate(group) if len(group) >= CONFIG['minimumGroup'] else fallback
    return [values.get(c.band, fallback) for c in target]


def _fit(train, calibration, target):
    def model():
        return LogisticRegression(C=CONFIG['C'], solver='lbfgs', max_iter=1000)
    scale = StandardScaler().fit([c.features for c in train])
    def matrix(group):
        return scale.transform([c.features for c in group])
    learner = model().fit(matrix(train), [c.label for c in train])
    calibrated = len({c.label for c in calibration}) == 2
    if calibrated:
        def scores(group):
            return learner.decision_function(matrix(group)).reshape(-1,1)
        adjust = model().fit(scores(calibration), [c.label for c in calibration])
        probabilities = adjust.predict_proba(scores(target))[:,1]
        # Keep the exact evaluated pipeline, not a refit incorporating test labels.
        weights = dict(features=['slackMinutes', 'waitMinutes', 'feasibleTrains', 'minutesSinceSeven'],
                       mean=scale.mean_.tolist(), scale=scale.scale_.tolist(),
                       coefficients=learner.coef_[0].tolist(), intercept=float(learner.intercept_[0]),
                       sigmoidSlope=float(adjust.coef_[0, 0]), sigmoidIntercept=float(adjust.intercept_[0]))
    else:
        probabilities = learner.predict_proba(matrix(target))[:,1]
        weights = None
    return {BASE: rates(train,target), LOGIT: probabilities.tolist()}, weights


def predict(train, calibration, target):
    probabilities, weights = _fit(train, calibration, target)
    return probabilities, weights is not None


def metrics(rows, probabilities):
    pairs = [(c.label,p) for c,p in zip(rows,probabilities,strict=True) if c.label is not None]
    bins = [[] for _ in range(CONFIG['bins'])]
    for y,p in pairs:
        if not 0 <= p <= 1:
            raise ValueError('Invalid probability')
        bins[min(int(p*len(bins)),len(bins)-1)].append((y,p))
    groups = [dict(n=len(g),mean=fmean(p for _,p in g) if g else None,
                   rate=fmean(y for y,_ in g) if g else None) for g in bins]
    rec = [y for y,p in pairs if p >= CONFIG['threshold']]
    return dict(total=len(rows),known=len(pairs),positive=sum(y for y,_ in pairs),
                recommended=len(rec),late=rec.count(0),bins=groups,
                brier=float(brier_score_loss(*zip(*pairs),pos_label=1)) if pairs else None,
                ece=sum(g['n']*abs(g['mean']-g['rate']) for g in groups if g['n'])/len(pairs) if pairs else None)


def run_study(data, protocol):
    """Only split dates and the study ID may differ from the frozen v1 rules."""
    for key in CONFIG.keys() - set(PARTS) - {'version'}:
        if protocol[key] != CONFIG[key]:
            raise ValueError('Changed scenario or gate: ' + key)
    if sorted(data) != [d.isoformat() for d in days(protocol)]:
        raise ValueError('Expected the exact frozen dates')
    rows = {part:[c for d in protocol[part] for c in cases(d,data[d])] for part in PARTS}
    def labelled(part):
        return [c for c in rows[part] if c.label is not None]
    test = rows['test']
    pred, weights = _fit(labelled('train'),labelled('calibrate'),test)
    def score(day=None):
        indices = [i for i,c in enumerate(test) if day is None or c.day == day]
        return {k:metrics([test[i] for i in indices],[ps[i] for i in indices]) for k,ps in pred.items()}
    results = score()
    daily = {d:score(d) for d in protocol['test']}
    challenger = results[LOGIT]
    def beats(scores):
        return scores[LOGIT]['known'] > 0 and scores[LOGIT]['brier'] < scores[BASE]['brier']
    gates = {
        'Lower pooled Brier score': beats(results),
        'Lower Brier score on every test day': all(beats(d) for d in daily.values()),
        'Calibration error ≤ 5%': challenger['ece'] is not None and challenger['ece'] <= CONFIG['maxECE'],
        'Label coverage ≥ 95%': challenger['known'] >= CONFIG['minCoverage']*len(test),
        'At least one prediction ≥ 90%': challenger['recommended'] > 0,
        'Late share ≤ 10% at threshold': challenger['recommended'] > 0 and challenger['late']/challenger['recommended'] <= CONFIG['maxLate'],
        'At least 20 test dates': len(daily) >= CONFIG['minTestDays'],
    }
    report = dict(results=results,days=daily,gates=gates,counts={k:len(labelled(k)) for k in PARTS},
                version=protocol['version'],calibrated=weights is not None,offline=True,
                rides={k:dict(Counter(r[2] for r in v)) for k,v in data.items()},
                coverage={d:dict(Counter(str(c.label) for c in cases(d,r))) for d,r in data.items()},
                environment=dict(python=platform.python_version(),scikitLearn=sklearn.__version__,numpy=np.__version__,scipy=scipy.__version__))
    return report, weights if all(gates.values()) else None


def evaluate(data):
    return run_study(data, CONFIG)[0]


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=REPORT, help='v1 report path (default: archived web report)')
    args = parser.parse_args()
    warnings.simplefilter('error',ConvergenceWarning)
    pins = json.loads((PLAN/'hashes.json').read_text())
    for key,file in [('bundle',CACHE),('plan',PLAN/'protocol.json'),('rules',PLAN/'PROTOCOL.md')]:
        if hashlib.sha256(file.read_bytes()).hexdigest() != pins[key]:
            raise ValueError('Changed input: '+key)
    result = evaluate(json.loads(CACHE.read_text()))
    result['fingerprints'] = pins
    args.output.write_text(json.dumps(result,indent=2,allow_nan=False,sort_keys=True)+'\n')
    print(result['counts'],result['gates'])
    for name, scores in {'pooled':result['results'],**result['days']}.items():
        for model, values in scores.items():
            print(name, model, {k:v for k,v in values.items() if k!='bins'})
