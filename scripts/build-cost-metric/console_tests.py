#!/usr/bin/env python3
"""Test counts from surefire console output, the count guard of basket v1.

The surefire XML reports undercount on both trees: surefire 3.1.2 (MASTER) runs the TestNG provider after the
JUnit Platform provider, and with -Dtest that empty run overwrites the class's TEST-*.xml with tests="0";
surefire 3.5.6 (POC) writes an empty run of a @Nested test's outer class over the outer class's TEST-*.xml.
The console prints one "Tests run: ... -- in <class>" line per class run, which this script sums per module.

Usage:
  console_tests.py log <log>...                 print the counts field and the failed classes of the logs
  console_tests.py tsv <in.tsv> <logs-root> <out.tsv>
      adds console_tests and console_failed columns to every row, reading
      <logs-root>/metric-<tree>/basket-v1/<log_prefix>-<n>.log (the timed logs of that row)
Counts field: <artifactId>=run/failures/errors/skipped;...  Failed classes: simple names, comma-separated.
Each module's per-class sum is checked against surefire's own "Tests run:" summary lines; a mismatch is
reported as <artifactId>=MISMATCH(...).
"""
import csv
import glob
import os
import re
import sys

SECTION = re.compile(r'--- surefire:[^:]+:test \([^)]*\) @ (\S+) ---')
CLASS_LINE = re.compile(r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+), Time elapsed: .* -- in (.+)$')
SUMMARY = re.compile(r'^\[(?:INFO|WARNING|ERROR)\] Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)$')


def parse(paths):
    per_module, summary, failed, order = {}, {}, set(), []
    for path in paths:
        module = None
        with open(path, errors='replace') as f:
            for line in f:
                line = line.rstrip('\n')
                m = SECTION.search(line)
                if m:
                    module = m.group(1)
                    if module not in per_module:
                        per_module[module] = [0, 0, 0, 0]
                        summary[module] = [0, 0, 0, 0]
                        order.append(module)
                    continue
                if module is None:
                    continue
                m = CLASS_LINE.search(line)
                if m:
                    nums = [int(x) for x in m.groups()[:4]]
                    per_module[module] = [a + b for a, b in zip(per_module[module], nums)]
                    if nums[1] or nums[2]:
                        failed.add(m.group(5).split('$')[0].rsplit('.', 1)[-1])
                    continue
                m = SUMMARY.match(line)
                if m:
                    summary[module] = [a + int(b) for a, b in zip(summary[module], m.groups())]
    fields = []
    for mod in order:
        c, s = per_module[mod], summary[mod]
        text = '/'.join(str(x) for x in c)
        fields.append('%s=%s' % (mod, text if c == s else 'MISMATCH(classes %s, summary %s)'
                                 % (text, '/'.join(str(x) for x in s))))
    return ';'.join(fields), ','.join(sorted(failed))


def main():
    if len(sys.argv) >= 3 and sys.argv[1] == 'log':
        counts, failed = parse(sys.argv[2:])
        print(counts)
        print(failed)
    elif len(sys.argv) == 5 and sys.argv[1] == 'tsv':
        with open(sys.argv[2]) as f:
            rows = list(csv.DictReader(f, delimiter='\t'))
        fieldnames = list(rows[0].keys()) if rows else []
        for extra in ('console_tests', 'console_failed'):
            if extra not in fieldnames:
                fieldnames.append(extra)
        for r in rows:
            base = os.path.join(sys.argv[3], 'metric-' + r['tree'], 'basket-v1', r['log_prefix'])
            logs = sorted(glob.glob(base + '-[0-9].log'))
            # Only items with test modules (a non-empty tests column) are counted; B1-B3 skip tests.
            r['console_tests'], r['console_failed'] = parse(logs) if logs and r['tests'] else ('', '')
        with open(sys.argv[4], 'w', newline='') as f:
            w = csv.DictWriter(f, fieldnames=fieldnames, delimiter='\t', lineterminator='\n')
            w.writeheader()
            w.writerows(rows)
        print('wrote %s (%d rows)' % (sys.argv[4], len(rows)))
    else:
        sys.exit(__doc__)


if __name__ == '__main__':
    main()
