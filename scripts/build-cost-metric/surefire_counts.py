#!/usr/bin/env python3
"""Collect per-module, per-class surefire test counts from TEST-*.xml reports.

Usage: surefire_counts.py <root> [--modules relpath,...] --out <json>
"""
import argparse
import json
import os
import sys
import xml.etree.ElementTree as ET
from collections import Counter


def empty():
    return {'run': 0, 'failures': 0, 'errors': 0, 'skipped': 0}


def scan_module(module_dir, root):
    reports = os.path.join(module_dir, 'target', 'surefire-reports')
    totals = empty()
    classes = {}
    toplevel = {}
    seen = Counter()
    for name in sorted(os.listdir(reports)):
        if not (name.startswith('TEST-') and name.endswith('.xml')):
            continue
        path = os.path.join(reports, name)
        try:
            tree = ET.parse(path)
        except ET.ParseError as e:
            print('WARN: cannot parse %s: %s' % (path, e), file=sys.stderr)
            continue
        suites = [tree.getroot()] if tree.getroot().tag == 'testsuite' else tree.getroot().findall('testsuite')
        for suite in suites:
            for tc in suite.iter('testcase'):
                cls = tc.get('classname') or suite.get('name')
                c = classes.setdefault(cls, dict(empty(), report_files=[]))
                if name not in c['report_files']:
                    c['report_files'].append(name)
                # Layout-independent key: the top-level class. Taken from the report file name (TEST-<fqcn>.xml),
                # except for the old TestNG provider's TEST-TestSuite.xml, where the testcase classname is used.
                top = (cls if name == 'TEST-TestSuite.xml' else name[len('TEST-'):-len('.xml')]).split('$')[0]
                t = toplevel.setdefault(top, empty())
                kind = None
                for child in tc:
                    if child.tag in ('failure', 'error', 'skipped'):
                        kind = child.tag
                        break
                for d in (c, t, totals):
                    d['run'] += 1
                    if kind == 'failure':
                        d['failures'] += 1
                    elif kind == 'error':
                        d['errors'] += 1
                    elif kind == 'skipped':
                        d['skipped'] += 1
                seen[(name, cls, tc.get('name'))] += 1
    # Same (classname, test name) more than once within one report file.
    dups = sorted([list(k[1:]) + [v] for k, v in seen.items() if v > 1])
    return {'totals': totals, 'classes': classes, 'toplevel': toplevel, 'duplicates': dups,
            'report_files': sorted(n for n in os.listdir(reports) if n.endswith('.xml'))}


def find_modules(root):
    out = []
    for dirpath, dirnames, _ in os.walk(root):
        if os.path.basename(dirpath) == 'target':
            if os.path.isdir(os.path.join(dirpath, 'surefire-reports')):
                out.append(os.path.relpath(os.path.dirname(dirpath), root))
            dirnames[:] = []
            continue
        dirnames[:] = [d for d in dirnames if d not in ('.worktrees', 'node_modules', '.git', 'src', '.agents')]
    return sorted(set(out))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('root')
    ap.add_argument('--modules', default=None)
    ap.add_argument('--out', required=True)
    a = ap.parse_args()
    root = os.path.abspath(a.root)
    mods = a.modules.split(',') if a.modules else find_modules(root)
    result = {}
    for m in mods:
        d = os.path.join(root, m)
        if not os.path.isdir(os.path.join(d, 'target', 'surefire-reports')):
            print('WARN: no surefire-reports in %s' % m, file=sys.stderr)
            continue
        result[m] = scan_module(d, root)
    with open(a.out, 'w') as f:
        json.dump(result, f, indent=1, sort_keys=True)
    for m, r in sorted(result.items()):
        t = r['totals']
        print('%-60s run=%5d fail=%3d err=%3d skip=%4d classes=%4d dups=%d' % (
            m, t['run'], t['failures'], t['errors'], t['skipped'], len(r['classes']), len(r['duplicates'])))


if __name__ == '__main__':
    main()
