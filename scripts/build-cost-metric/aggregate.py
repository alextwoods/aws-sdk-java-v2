#!/usr/bin/env python3
"""Aggregate build-cost basket v1 runs into the metric.

Usage: aggregate.py [--tsv basket-v1.tsv] [--weights weights.tsv] [--floor 3.0] [--min-round 1]
                    [--compare BASE:NEW ...]

Per item and tree it takes the median wall time of the successful runs (rounds >= --min-round; round 0 is the
sanity pass). For each comparison it reports:
  1. the equal-weight geometric mean of the per-item speedups base_i / new_i, with and without the noise floor;
  2. the weighted geometric mean, exp(sum w_i ln(base_i/new_i) / sum w_i), with the weights in weights.tsv;
  3. expected build minutes per task, sum f_i * t_i over TASK_MIX, for each tree and their ratio;
  4. the worst-case guardrail max_i new_i / base_i;
  5. a per-item table with medians, min-max, speedups and test counts.
Noise floor: every median is replaced by max(median, floor) before taking ratios, so an item that takes less
than the floor on both trees contributes a ratio near 1 instead of a large ratio of two small, noisy numbers.
Test counts come from the console_tests column (console_tests.py, surefire's per-class console lines) when the
TSV has it, else from the XML-based tests column. A tree that ran fewer tests than the base for an item is
flagged next to that item's speedup. A failed run whose
only failing classes are known flakes (FLAKY) is counted as a flake and excluded from the times, as is any other
failed run; both are flagged.
"""
import argparse
import csv
import math
import os
import statistics
import sys

ITEMS = ['B%d' % i for i in range(1, 13)]
# Known flaky test classes (as in campaign.sh). A failed run whose only failing classes are listed here is a flake.
FLAKY = {'S3CrtBorrowedBufferChecksumWireMockTest'}
# Assumed typical agent task: one cold build, five edit-verify loops on sdk-core or s3, three single-test runs,
# one two-module verify and one clean verify. "B4 or B6" counts half of the five loops on each, and likewise
# "B8 or B9" splits the three single-test runs.
TASK_MIX = {'B1': 1, 'B4': 2.5, 'B6': 2.5, 'B8': 1.5, 'B9': 1.5, 'B10': 1, 'B12': 1}


def load_rows(paths, min_round):
    rows = []
    for p in paths:
        with open(p) as f:
            for r in csv.DictReader(f, delimiter='\t'):
                if r['basket'] == 'v1' and int(r['round']) >= min_round:
                    rows.append(r)
    return rows


def load_weights(path):
    w = {}
    with open(path) as f:
        lines = [l for l in f if not l.startswith('#')]
    for r in csv.DictReader(lines, delimiter='\t'):
        w[r['item']] = float(r['weight'])
    return w


def summarize(rows):
    """Returns {(tree, item): {'times': [...], 'failed': n, 'tests': set(), 'flags': set()}}."""
    out = {}
    for r in rows:
        s = out.setdefault((r['tree'], r['item']),
                           {'times': [], 'failed': 0, 'flakes': 0, 'tests': set(), 'flags': set()})
        if r['exit'] != '0':
            failed = set(filter(None, (r.get('console_failed') or r.get('failed_classes') or '').split(',')))
            if failed and failed <= FLAKY:
                s['flakes'] += 1
            else:
                s['failed'] += 1
            continue
        s['times'].append(float(r['wall_s']))
        tests = r.get('console_tests') or r['tests']
        if tests:
            s['tests'].add(tests)
            if 'MISMATCH' in tests:
                s['flags'].add('console count mismatch')
        if r['restore_exit'] not in ('', '0'):
            s['flags'].add('restore-failed')
        if int(r['downloads'] or 0) > 0:
            s['flags'].add('downloads')
        if r['bytecode'] and not r['bytecode'].startswith('ok:'):
            s['flags'].add('bytecode-check-failed')
        if r['genout'] and not r['genout'].startswith('same:'):
            s['flags'].add('generated-output-changed')
    return out


def tests_run(tests):
    """Total tests run over the modules of one TSV tests field, or None when no module has reports."""
    total, seen = 0, False
    for field in tests.split(';'):
        counts = field.split('=', 1)[1]
        if counts.startswith('MISMATCH'):
            return None
        if counts != 'none':
            total += int(counts.split('/')[0])
            seen = True
    return total if seen else None


def fmt_tests(test_set):
    return ' or '.join(sorted(test_set)) if test_set else ''


def geomean(ratios, weights=None):
    if not ratios:
        return float('nan')
    if weights is None:
        weights = [1.0] * len(ratios)
    return math.exp(sum(w * math.log(r) for r, w in zip(ratios, weights)) / sum(weights))


def compare(summary, base, new, weights, floor):
    lines = []
    med = {}
    for tree in (base, new):
        for it in ITEMS:
            s = summary.get((tree, it))
            if s and s['times']:
                med[(tree, it)] = statistics.median(s['times'])
    items = [it for it in ITEMS if (base, it) in med and (new, it) in med]
    missing = [it for it in ITEMS if it not in items]
    raw = {it: med[(base, it)] / med[(new, it)] for it in items}
    floored = {it: max(med[(base, it)], floor) / max(med[(new, it)], floor) for it in items}

    lines.append('### %s -> %s' % (base, new))
    lines.append('')
    if missing:
        lines.append('Items missing on one of the trees (excluded from every aggregate): %s' % ', '.join(missing))
        lines.append('')
    eq_floor = geomean([floored[i] for i in items])
    eq_raw = geomean([raw[i] for i in items])
    w_floor = geomean([floored[i] for i in items], [weights[i] for i in items])
    w_raw = geomean([raw[i] for i in items], [weights[i] for i in items])
    mix_items = [i for i in TASK_MIX if i in items]
    mins_base = sum(TASK_MIX[i] * med[(base, i)] for i in mix_items) / 60
    mins_new = sum(TASK_MIX[i] * med[(new, i)] for i in mix_items) / 60
    worst = max(items, key=lambda i: med[(new, i)] / med[(base, i)]) if items else None

    lines.append('| aggregate | value |')
    lines.append('|---|---|')
    lines.append('| equal-weight geomean speedup, noise floor %.1f s (headline) | %.3fx |' % (floor, eq_floor))
    lines.append('| equal-weight geomean speedup, no floor | %.3fx |' % eq_raw)
    lines.append('| weighted geomean speedup, noise floor %.1f s | %.3fx |' % (floor, w_floor))
    lines.append('| weighted geomean speedup, no floor | %.3fx |' % w_raw)
    lines.append('| expected build minutes per task, %s | %.1f min |' % (base, mins_base))
    lines.append('| expected build minutes per task, %s | %.1f min (%.2fx less) |'
                 % (new, mins_new, mins_base / mins_new if mins_new else float('nan')))
    if worst:
        lines.append('| worst case max(new/base) | %.3f (%s) |' % (med[(new, worst)] / med[(base, worst)], worst))
    if len(mix_items) != len(TASK_MIX):
        lines.append('| task-mix items missing | %s |' % ', '.join(i for i in TASK_MIX if i not in items))
    lines.append('')
    lines.append('| item | weight | %s median (min-max) s | %s median (min-max) s | speedup | n | tests %s | tests %s | flags |'
                 % (base, new, base, new))
    lines.append('|---|---|---|---|---|---|---|---|---|')
    for it in ITEMS:
        sb, sn = summary.get((base, it)), summary.get((new, it))

        def cell(s):
            if not s or not s['times']:
                return 'n/a'
            return '%.1f (%.1f-%.1f)' % (statistics.median(s['times']), min(s['times']), max(s['times']))
        flags = set()
        for tag, s in (('base', sb), ('new', sn)):
            if s:
                flags |= {'%s:%s' % (tag, f) for f in s['flags']}
                if s['failed']:
                    flags.add('%s:%d failed run(s)' % (tag, s['failed']))
                if s['flakes']:
                    flags.add('%s:%d flaky run(s) retried' % (tag, s['flakes']))
        tb = [tests_run(t) for t in (sb['tests'] if sb else [])]
        tn = [tests_run(t) for t in (sn['tests'] if sn else [])]
        if tb and tn and None not in tb and None not in tn:
            if max(tn) < min(tb):
                flags.add('FEWER TESTS on %s (%d vs %d)' % (new, max(tn), min(tb)))
            elif min(tn) > max(tb):
                flags.add('more tests on %s (%d vs %d)' % (new, min(tn), max(tb)))
        if (sb and len(sb['tests']) > 1) or (sn and len(sn['tests']) > 1):
            flags.add('test counts vary between runs')
        speed = '%.2fx' % raw[it] if it in raw else 'n/a'
        if it in raw and abs(floored[it] - raw[it]) > 1e-9:
            speed += ' (floored %.2fx)' % floored[it]
        n = '%d/%d' % (len(sb['times']) if sb else 0, len(sn['times']) if sn else 0)
        lines.append('| %s | %.1f%% | %s | %s | %s | %s | %s | %s | %s |' % (
            it, 100 * weights[it] / sum(weights.values()), cell(sb), cell(sn), speed, n,
            fmt_tests(sb['tests']) if sb else '', fmt_tests(sn['tests']) if sn else '', '; '.join(sorted(flags))))
    lines.append('')
    return lines


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    ap = argparse.ArgumentParser()
    ap.add_argument('--tsv', nargs='+', default=[os.path.join(here, 'basket-v1.tsv')])
    ap.add_argument('--weights', default=os.path.join(here, 'weights.tsv'))
    ap.add_argument('--floor', type=float, default=3.0)
    ap.add_argument('--min-round', type=int, default=1)
    ap.add_argument('--compare', nargs='+', default=['master:poc'])
    a = ap.parse_args()
    rows = load_rows(a.tsv, a.min_round)
    weights = load_weights(a.weights)
    if sorted(weights) != sorted(ITEMS):
        sys.exit('weights.tsv must list exactly B1..B12')
    summary = summarize(rows)
    print('Rows used: %d (rounds >= %d). Times are MEASURED (cloud desktop, 8 vCPU, Linux).' % (len(rows), a.min_round))
    print('')
    for c in a.compare:
        base, new = c.split(':')
        print('\n'.join(compare(summary, base, new, weights, a.floor)))


if __name__ == '__main__':
    main()
