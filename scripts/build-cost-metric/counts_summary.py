#!/usr/bin/env python3
"""Print one TSV field summarising a surefire_counts.py JSON file.

Usage: counts_summary.py <counts.json> <module,...> [--failed]
Output: module=run/failures/errors/skipped;... and module=none for a module with no surefire reports.
With --failed: a comma-separated, sorted list of the top-level test classes with a failure or error.
"""
import json
import sys

counts = json.load(open(sys.argv[1]))
mods = sys.argv[2].split(',')
if '--failed' in sys.argv[3:]:
    failed = set()
    for m in mods:
        for cls, c in counts.get(m, {}).get('toplevel', {}).items():
            if c['failures'] + c['errors']:
                failed.add(cls.rsplit('.', 1)[-1])
    print(','.join(sorted(failed)))
    sys.exit(0)
fields = []
for m in mods:
    t = counts.get(m, {}).get('totals')
    fields.append('%s=%s' % (m, 'none' if t is None else
                             '%d/%d/%d/%d' % (t['run'], t['failures'], t['errors'], t['skipped'])))
print(';'.join(fields))
