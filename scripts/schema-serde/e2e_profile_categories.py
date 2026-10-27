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
"""Per-category cost of each arm in the final e2e profiles (scripts/schema-serde/e2e-final-session.sh, phase
"profiles"), as an equivalence check: a category in which one arm does work the others skip stands out.

The categories are racecar's (pipeline_benchmark2/analysis/scripts/profile_agg.py on feature/poc/racecar, checked
deepest frame first), with three changes: a "startup" bucket for stacks that only run once per JVM (class
initialization, client build, the pipeline probe, waiting for the server), checked first; the schema path's JSON
codec (codecs/json) in "json"; and the report groups marshall, unmarshall and json as "serde", crypto and signing as
"signing", and socket-syscall and http-client as "http".

A profile covers the whole client JVM, warmup included (--warmup-mode fixed), so the per-operation numbers divide
by warmup + measured operations. cpu: async-profiler's default cpu interval (10 ms) times the samples, in µs/op over
all threads. alloc (jfrconv --alloc --total): bytes/op. Python 3 standard library only.

Usage:
  e2e_profile_categories.py PROFILES_DIR [--arms L1,L2,...] [--interval-ms 10]
      PROFILES_DIR holds <label>/<client>-<scenario>-<event>.collapsed and results.csv. Prints Markdown tables.
  e2e_profile_categories.py --self-test
"""
import csv
import os
import re
import sys
from collections import OrderedDict

SUFFIX = re.compile(r"_\[[a-z0-9]\]$")
JIT_RX = re.compile(r"CompileBroker::compiler_thread_loop")
GCVM_RX = re.compile(r"WorkerThread::run|ConcurrentGCThread::run|VMThread::run|GCTaskThread")
STARTUP_RX = re.compile(r"<clinit>|benchmark/e2e/PipelineCheck|BenchmarkRunner\.waitForServer|LauncherHelper|"
                        r"ClientBuilder\.build|DynamoDb(Async)?Client\.create|SystemDictionary::|ClassLoader\.loadClass")
CATEGORIES = [
    ("socket-syscall", re.compile(r"^(__GI_)?(__libc_)?(__)?"
                                  r"(write|read|pwrite|pread|writev|readv|"
                                  r"poll|ppoll|epoll_wait|epoll_pwait|kevent|"
                                  r"send|sendto|sendmsg|recv|recvfrom|recvmsg|"
                                  r"connect|close|fcntl|accept|accept4|shutdown)$"
                                  r"|^\[vdso\]$|^syscall$")),
    ("crypto", re.compile(r"sha256|SHA2|MessageDigest|HmacCore|Hmac|implCompress|Mac\.")),
    ("json", re.compile(r"jackson|smithy/java/json|JsonParser|JsonGenerator|JsonFactory|"
                        r"JsonToken|JsonNode|awssdk/codecs/json")),
    ("signing", re.compile(r"[Ss]igner|SigningStage|[Ss]igv4|SigV4|http/auth/aws|auth/aws/")),
    ("unmarshall", re.compile(r"[Uu]nmarshall|[Dd]eserializ|ResponseHandler|JsonResponseHandler")),
    ("marshall", re.compile(r"(?<![Uu]n)[Mm]arshall|internal/marshall|(?<![Dd]e)[Ss]erializ|serde")),
    ("thread-sync", re.compile(r"__psynch_cvwait|pthread_cond|Unsafe_Park|ObjectMonitor|"
                               r"Parker::|LockSupport|pthread_mutex|futex")),
    ("endpoint-rules", re.compile(r"endpoints/|EndpointResol|rulesengine|EndpointProvider|EndpointRule")),
    ("retry", re.compile(r"[Rr]etry|TokenBucket|RateLimiter")),
    ("http-client", re.compile(r"org/apache/http|org/apache/hc|awssdk/http/apache|"
                               r"com/amazonaws/http|apache/internal|"
                               r"smithy/java/http|H1Exchange|/crt/|AwsCrt|sun/nio|NioSocketImpl|"
                               r"SocketDispatcher|Socket(In|Out)putStream|libsystem_kernel")),
    ("pipeline-framework", re.compile(r"pipeline/stages|AmazonHttpClient|ClientHandler|"
                                      r"ClientPipeline|ClientCall|Interceptor|RequestExecution|"
                                      r"client/core|MetricUtils|MetricCollect")),
    ("benchmark-harness", re.compile(r"benchmark/e2e")),
]
GROUPS = OrderedDict([("serde", ("marshall", "unmarshall", "json")), ("signing", ("signing", "crypto")),
                      ("http", ("http-client", "socket-syscall")), ("pipeline-framework", ("pipeline-framework",)),
                      ("endpoint-rules", ("endpoint-rules",)), ("retry", ("retry",)),
                      ("thread-sync", ("thread-sync",)), ("other", ("other",)),
                      ("benchmark-harness", ("benchmark-harness",)), ("startup", ("startup",)),
                      ("jit-compiler", ("jit-compiler",)), ("gc-vm", ("gc-vm",))])
# The groups that are per-operation client work (the rest is the harness, one-time work or the JVM).
CLIENT_GROUPS = ("serde", "signing", "http", "pipeline-framework", "endpoint-rules", "retry", "thread-sync", "other")


def categorize(frames):
    head = ";".join(frames[:6])
    if JIT_RX.search(head):
        return "jit-compiler"
    if GCVM_RX.search(head):
        return "gc-vm"
    if any(STARTUP_RX.search(f) for f in frames):
        return "startup"
    for frame in reversed(frames):
        f = SUFFIX.sub("", frame)
        for name, rx in CATEGORIES:
            if rx.search(f):
                return name
    return "other"


def group_of(category):
    for group, members in GROUPS.items():
        if category in members:
            return group
    return "other"


def read_collapsed(path):
    """{group: weight} of one collapsed file."""
    out = OrderedDict((g, 0) for g in GROUPS)
    with open(path) as f:
        for line in f:
            line = line.rstrip("\n")
            idx = line.rfind(" ")
            if idx < 0:
                continue
            out[group_of(categorize(line[:idx].split(";")))] += int(line[idx + 1:])
    return out


def ops_by_case(results_csv):
    """{(phase label, client, scenario): warmup + measured operations} from the profile runs' results rows."""
    out = {}
    with open(results_csv, newline="") as f:
        for row in csv.DictReader(f):
            key = (row["phase"], row["client"], row["scenario"])
            out.setdefault(key, int(row["iterations"]) + int(row.get("warmup_ops") or 0))
    return out


def render(directory, arms=None, interval_ms=10.0):
    ops = ops_by_case(os.path.join(directory, "results.csv"))
    labels = arms or sorted(d for d in os.listdir(directory) if os.path.isdir(os.path.join(directory, d)))
    cases = OrderedDict()
    for label in labels:
        for name in sorted(os.listdir(os.path.join(directory, label))):
            m = re.match(r"(v2-sync|v2-async)-(.+)-(cpu|alloc)\.collapsed$", name)
            if m:
                cases.setdefault((m.group(1), m.group(2), m.group(3)), {})[label] = os.path.join(directory, label, name)
    lines = []
    for (client, scenario, event), paths in sorted(cases.items(), key=lambda kv: (kv[0][2], kv[0][0], kv[0][1])):
        unit = "CPU µs/op (all threads)" if event == "cpu" else "allocated B/op"
        lines += [f"### {client} {scenario}: {unit}", "",
                  "| group | " + " | ".join(f"`{a}`" for a in labels) + " |",
                  "|---|" + "---:|" * len(labels)]
        per_arm = {}
        for label in labels:
            if label not in paths:
                continue
            n = ops.get((label, client, scenario))
            weights = read_collapsed(paths[label])
            scale = (interval_ms * 1000.0 if event == "cpu" else 1.0) / n if n else None
            per_arm[label] = {g: (w * scale if scale else None) for g, w in weights.items()}
        rows = list(GROUPS) + ["client work (total)"]
        for group in rows:
            cells = []
            for label in labels:
                values = per_arm.get(label)
                if values is None:
                    cells.append("-")
                    continue
                v = (sum(values[g] for g in CLIENT_GROUPS if values[g] is not None)
                     if group == "client work (total)" else values[group])
                cells.append("-" if v is None else (f"{v:,.1f}" if event == "cpu" else f"{v:,.0f}"))
            lines.append(f"| {group} | " + " | ".join(cells) + " |")
        lines.append("")
    return "\n".join(lines)


def self_test():
    import tempfile
    import unittest

    class Test(unittest.TestCase):
        def test_categorize_appliesStartupJitAndDeepestFrame(self):
            self.assertEqual(categorize(["a", "CompileBroker::compiler_thread_loop", "x"]), "jit-compiler")
            self.assertEqual(categorize(["java/lang/Thread.run", "Foo.<clinit>", "byte[]"]), "startup")
            self.assertEqual(categorize(["Thread.run", "software/amazon/awssdk/benchmark/e2e/Workloads.run",
                                         "software/amazon/awssdk/core/internal/http/pipeline/stages/X.execute",
                                         "software/amazon/awssdk/codecs/json/internal/JsonWriter.write_[j]"]), "json")
            self.assertEqual(categorize(["Thread.run", "software/amazon/awssdk/benchmark/e2e/Workloads.run",
                                         "software/amazon/awssdk/protocols/json/internal/unmarshall/U.u"]),
                             "unmarshall")
            self.assertEqual(group_of("crypto"), "signing")
            self.assertEqual(group_of("socket-syscall"), "http")

        def test_render_dividesByOperationsPerArm(self):
            with tempfile.TemporaryDirectory() as d:
                os.makedirs(os.path.join(d, "a"))
                with open(os.path.join(d, "results.csv"), "w") as f:
                    f.write("client,scenario,iterations,phase,warmup_ops\nv2-sync,small-get,90,a,10\n")
                with open(os.path.join(d, "a", "v2-sync-small-get-alloc.collapsed"), "w") as f:
                    f.write("Thread.run;x/internal/marshall/M.m;byte[] 1000\nThread.run;Foo.<clinit>;byte[] 500\n")
                with open(os.path.join(d, "a", "v2-sync-small-get-cpu.collapsed"), "w") as f:
                    f.write("Thread.run;x/http/auth/aws/S.sign 3\n")
                text = render(d)
            self.assertIn("| serde | 10 |", text)
            self.assertIn("| startup | 5 |", text)
            self.assertIn("| client work (total) | 10 |", text)
            self.assertIn("| signing | 300.0 |", text)  # 3 samples x 10 ms / 100 ops

    result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Test))
    return 0 if result.wasSuccessful() else 1


def main(argv):
    if argv[:1] == ["--self-test"]:
        return self_test()
    if not argv:
        raise SystemExit(__doc__)
    directory, arms, interval = argv[0], None, 10.0
    i = 1
    while i < len(argv):
        if argv[i] == "--arms":
            arms = argv[i + 1].split(",")
        elif argv[i] == "--interval-ms":
            interval = float(argv[i + 1])
        else:
            raise SystemExit(__doc__)
        i += 2
    print(render(directory, arms, interval))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
