#!/usr/bin/env python3
#
# Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
#
# Licensed under the Apache License, Version 2.0 (the "License").
# You may not use this file except in compliance with the License.
# A copy of the License is located at
#
#  http://aws.amazon.com/apache2.0
#
# or in the "license" file accompanying this file. This file is distributed
# on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
# express or implied. See the License for the specific language governing
# permissions and limitations under the License.
#
"""Tables of docs/design/schema-serde/e2e-metal-report.md from the final e2e session's merged runs.

For each client and metric (application CPU µs/op, allocated B/op): every arm's mean, then for each comparison
(feature vs baseline, feature vs racecar, feature vs the previous feature build) the paired ratio, the null floor of
the case and the verdict, with a geometric-mean row across scenarios. Paired ratios are the mean of the
per-repetition ratios, as in paired_ab_summary.py; the floor is the null experiment's max(|ratio - 1|, spread).
A difference beyond the floor that not every repetition shows reads "(k of n reps)", and † marks a CPU mean that
includes runs with steady_state=false (paired_ab_summary.not_steady).

Usage:
  e2e_metal_tables.py MAIN_JSON NULL_JSON --feature LABEL --compare LABEL[,LABEL...] [--metrics-run JSON]
                      [--cold DIR]
      MAIN_JSON/NULL_JSON: paired_ab_summary.py merge output of the main runs and of the null runs. --compare: the
      arms the feature is compared with (each column is feature / that arm). --metrics-run adds the marshalling vs
      signing split; --cold DIR (cold/<label>-<client>.csv) adds cold start. Prints Markdown.
  e2e_metal_tables.py --self-test
"""
import math
import os
import statistics
import sys
from collections import OrderedDict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import paired_ab_summary as pas  # noqa: E402

TABLE_METRICS = [("app_cpu_us_per_op", "application CPU µs/op", 1), ("alloc_bytes_per_op", "allocated B/op", 0)]


def geomean(values):
    values = [v for v in values if v]
    return math.exp(statistics.fmean(math.log(v) for v in values)) if values else None


def verdict(comparison, floor):
    """"within floor", or the difference; a difference that not every repetition shows gets "(k of n reps)"."""
    if comparison is None:
        return "-"
    if floor is None:
        return "no floor"
    if abs(comparison["delta_pct"]) <= floor:
        return "within floor"
    pairs, lower = comparison["pairs"], comparison["lower"]
    agree = lower if comparison["delta_pct"] < 0 else pairs - lower
    return f"{comparison['delta_pct']:+.1f}%" + ("" if agree == pairs else f" ({agree} of {pairs} reps)")


def tables(doc, null_doc, feature, compare):
    labels = pas.arm_labels(doc)
    floors = pas.floors(null_doc)
    unsteady = pas.not_steady(doc)
    lines = []
    clients = list(OrderedDict.fromkeys(c for c, _ in pas.cases(doc)))
    for client in clients:
        for metric, title, digits in TABLE_METRICS:
            lines += [f"#### `{client}`: {title}", ""]
            header = "| scenario | " + " | ".join(f"`{a}`" for a in labels) + " | floor |"
            divider = "|---|" + "---:|" * (len(labels) + 1)
            for other in compare:
                header += f" `{feature}` / `{other}` | verdict |"
                divider += "---:|---|"
            lines += [header, divider]
            ratios = {other: [] for other in compare}
            for c, scenario in pas.cases(doc):
                if c != client:
                    continue
                case = (client, scenario)
                values = {a: pas.values_by_rep(doc, a, case, metric) for a in labels}
                marked = unsteady.get(case, {}) if metric == "app_cpu_us_per_op" else {}
                cells = []
                for a in labels:
                    s = pas.arm_stats(list(values[a].values()))
                    cells.append("-" if s is None else f"{s['mean']:,.{digits}f}" + (" †" if a in marked else ""))
                floor = floors.get((case, metric))
                cells.append("-" if floor is None else f"{floor:.1f}%")
                for other in compare:
                    comparison = pas.paired(values[other], values[feature])
                    if comparison:
                        ratios[other].append(comparison["ratio"])
                    cells += ["-" if comparison is None else f"{comparison['ratio']:.3f}", verdict(comparison, floor)]
                lines.append(f"| {scenario} | " + " | ".join(cells) + " |")
            geo = ["**geomean**"] + [""] * (len(labels) + 1)
            for other in compare:
                g = geomean(ratios[other])
                geo += ["-" if g is None else f"**{g:.3f}**", ""]
            lines += ["| " + " | ".join(geo) + " |", ""]
    return "\n".join(lines)


def metrics_split(doc):
    lines = ["| client | arm | body bytes | marshalling µs | signing µs | application CPU µs/op |",
             "|---|---|---:|---:|---:|---:|"]
    for case in pas.cases(doc):
        for a in pas.arm_labels(doc):
            stats = {m: pas.arm_stats(list(pas.values_by_rep(doc, a, case, m).values()))
                     for m in ("request_body_bytes", "marshalling_us", "signing_us", "app_cpu_us_per_op")}
            cells = [("-" if stats[m] is None else f"{stats[m]['mean']:,.{0 if m == 'request_body_bytes' else 1}f}")
                     for m in ("request_body_bytes", "marshalling_us", "signing_us", "app_cpu_us_per_op")]
            lines.append(f"| {case[0]} | `{a}` | " + " | ".join(cells) + " |")
    return "\n".join(lines)


def cold_table(directory, labels):
    lines = ["| client | arm | build() ms | first call ms | samples |", "|---|---|---:|---:|---:|"]
    for client in ("v2-sync", "v2-async"):
        for a in labels:
            path = os.path.join(directory, f"{a}-{client}.csv")
            if not os.path.exists(path):
                continue
            rows = pas.read_cold_start(path)
            b, f = pas.cold_start_stats(rows, "build_ms"), pas.cold_start_stats(rows, "first_call_ms")
            lines.append(f"| {client} | `{a}` | {pas._mean_err(b, 1)} | {pas._mean_err(f, 1)} | {b['n'] if b else 0} |")
    return "\n".join(lines)


def self_test():
    import unittest

    def run(n, rep, arm, value):
        return {"run": n, "rep": rep, "arm": arm, "client": "v2-sync", "scenario": "small-get", "status": "ok",
                "started": "t", "result": {"app_cpu_us_per_op": value, "alloc_bytes_per_op": value * 10}}

    def doc(arms, runs, null=False):
        return {"schema_version": 1, "params": {"run_id": "x", "null_experiment": str(null).lower()},
                "arms": [{"label": a, "ref": "r", "commit": "c" * 40, "sdk_version": "v", "jar": "j"} for a in arms],
                "runs": runs}

    main_doc = doc(["base", "race", "feat"], [run(1, 1, "base", 100.0), run(2, 1, "race", 80.0),
                                             run(3, 1, "feat", 60.0), run(4, 2, "feat", 60.0),
                                             run(5, 2, "race", 80.0), run(6, 2, "base", 100.0)])
    null_doc = doc(["feat-a", "feat-b"], [run(1, 1, "feat-a", 60.0), run(2, 1, "feat-b", 61.2),
                                         run(3, 2, "feat-b", 60.0), run(4, 2, "feat-a", 60.0)], null=True)

    class Test(unittest.TestCase):
        def test_tables_reportRatiosFloorsAndGeomean(self):
            text = tables(main_doc, null_doc, "feat", ["base", "race"])
            self.assertIn("| small-get | 100.0 | 80.0 | 60.0 | 1.4% | 0.600 | -40.0% | 0.750 | -25.0% |", text)
            self.assertIn("**0.600**", text)
            self.assertIn("#### `v2-sync`: allocated B/op", text)

        def test_verdict_withinFloorAndMissingFloor(self):
            self.assertEqual(verdict({"delta_pct": 1.0}, 2.0), "within floor")
            self.assertEqual(verdict({"delta_pct": -3.0, "pairs": 3, "lower": 3}, 2.0), "-3.0%")
            self.assertEqual(verdict({"delta_pct": -3.0}, None), "no floor")

        def test_verdict_whenNotEveryRepAgrees_saysHowMany(self):
            self.assertEqual(verdict({"delta_pct": -4.9, "pairs": 3, "lower": 2}, 2.5), "-4.9% (2 of 3 reps)")
            self.assertEqual(verdict({"delta_pct": 4.0, "pairs": 5, "lower": 1}, 2.5), "+4.0% (4 of 5 reps)")

        def test_tables_whenRunNotSteady_marksTheCpuMean(self):
            unsteady_doc = {**main_doc, "runs": [dict(r, result=dict(r["result"], steady_state="false"))
                                                 if r["arm"] == "race" else r for r in main_doc["runs"]]}
            text = tables(unsteady_doc, null_doc, "feat", ["base", "race"])
            self.assertIn("| small-get | 100.0 | 80.0 † | 60.0 |", text)
            self.assertIn("| small-get | 1,000 | 800 | 600 |", text)

    result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Test))
    return 0 if result.wasSuccessful() else 1


def main(argv):
    if argv[:1] == ["--self-test"]:
        return self_test()
    if len(argv) < 2:
        raise SystemExit(__doc__)
    main_path, null_path, rest = argv[0], argv[1], argv[2:]
    opts = {"--feature": None, "--compare": None, "--metrics-run": None, "--cold": None}
    for i in range(0, len(rest), 2):
        if rest[i] not in opts or i + 1 >= len(rest):
            raise SystemExit(__doc__)
        opts[rest[i]] = rest[i + 1]
    if not opts["--feature"] or not opts["--compare"]:
        raise SystemExit("--feature and --compare are required")
    doc = pas.load(main_path)
    print(tables(doc, pas.load(null_path), opts["--feature"], opts["--compare"].split(",")))
    if opts["--metrics-run"]:
        print("#### Marshalling vs signing, batch-put-large (`--metrics` run)\n")
        print(metrics_split(pas.load(opts["--metrics-run"])) + "\n")
    if opts["--cold"]:
        print("#### Cold start\n")
        print(cold_table(opts["--cold"], pas.arm_labels(doc)) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
