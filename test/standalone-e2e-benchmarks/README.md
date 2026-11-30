# Standalone E2E DynamoDB benchmarks

Fixed-iteration DynamoDB benchmarks for the V2 SDK, with the V1 SDK as the control, against an out-of-process Jetty
`MockDdbServer` on `127.0.0.1`. Ported from racecar (`feature/poc/racecar`, commit `dc26e4aee93`) as benchmark
tooling only: no racecar runtime code comes with it. See `docs/design/schema-serde/porting-deviations.md`
("task 9.17") for what was copied and what changed.

## Scenarios and clients

| Scenario | Operation | Payload |
|---|---|---|
| `small-get` | GetItem | 12 mixed-type attributes, ~0.4 KB response |
| `small-put` | PutItem | the same item in the request |
| `describe-table` | DescribeTable | structure-heavy response (46 nested structures); not part of `all` |
| `batch-get` | BatchGetItem | 25 ~2 KB items (~38 KB response) |
| `batch-put` | BatchWriteItem | 25 ~2 KB items in the request |
| `batch-put-large` | BatchWriteItem | 25 ~4.2 KB items, a request body of at least 100 KB (104,740 bytes); not part of `all` |

Clients: `v1` (`aws-java-sdk-dynamodb` 1.12.797, Apache 4.x, transport `apache4-v1`), `v2-sync` (Apache5) and
`v2-async` (CRT). Each V2 run first makes a probe call and reports which request pipeline the SDK on the classpath
ran (`stock` = the legacy pipeline, `schema` = the schema path), in the `RESULT` line and the `pipeline` results
column; `v1` reports `pipeline=v1` without a probe.

The `v1` client is racecar's, kept as the control: its code and SDK version are the same in every jar this harness
builds, so it can run in every arm of a paired session (`paired-ab.sh --clients v1,v2-sync,v2-async`) and is the
reference for V1 parity. All clients make at most 3 attempts (V2 `RetryMode.STANDARD`, V1 `maxErrorRetry=2`) and
size their connection pool to `--concurrency`. `v1` does not implement `describe-table` or `batch-put-large`. With
`--metrics` it prints its own V1 metric summary but leaves `marshalling_us`, `signing_us` and `request_body_bytes`
at -1.

Every results row also has `alloc_bytes_per_op`: heap bytes allocated by all client-JVM threads in the measured
window divided by the operation count (Requirement 37.9). The mock server runs in its own JVM, so its allocation
is not counted.

With `--metrics`, rows also carry `marshalling_us` (mean `MarshallingDuration`: request marshalling only),
`signing_us` (mean `SigningDuration`, which contains SigV4's payload SHA-256) and `request_body_bytes` (the largest
request body sent). Together they report marshalling separately from payload hashing for bodies of 100 KB or more
(Requirement 34.2). The metric publisher changes what is measured, so take timing and B/op from runs without
`--metrics` and the split from a separate `--metrics` run.

## Cold start

`ClientColdStartBenchmark` times one client builder `build()` and the first GetItem against the mock server, in a
fresh JVM (Requirement 34.7). It runs from the same jar, so every arm gets it:

```
test/standalone-e2e-benchmarks/scripts/benchmark.sh --jar target/e2e-feature.jar --main ClientColdStartBenchmark \
    --repeat 10 --client v2-sync --append-to-results-file /tmp/cold-start.csv
```

`--repeat N` starts one server and N client JVMs. Each prints a `COLDSTART` line with `build_ms`, `first_call_ms`
and the JVM's uptime when `main` started.

## Build

This module is not part of the root reactor and does not inherit the root pom, because each arm of a paired run
builds it against a different SDK build. It uses Java 21 language features, as racecar's harness does.

```
# against the SDK artifacts in the local repository (default: this branch's version)
mvn -o -f test/standalone-e2e-benchmarks/pom.xml package -Dbenchmark.phase=feature
# against another SDK version or local repository
mvn -o -f test/standalone-e2e-benchmarks/pom.xml package -Daws.sdk.v2.version=2.54.18-SNAPSHOT \
    -Dmaven.repo.local=<arm repository>
```

The shaded jar is `target/e2e-<phase>.jar`; `benchmark-provenance.properties` inside it records the phase label,
harness commit, SDK commit and SDK version.

## Run one scenario

```
test/standalone-e2e-benchmarks/scripts/benchmark.sh --jar target/e2e-feature.jar --client v2-sync \
    --scenario small-get --iterations 50000 --warmup 10000 --append-to-results-file /tmp/results.csv
```

`benchmark.sh` starts the mock server, waits for its `READY` line, runs `BenchmarkRunner` and stops the server.
`BenchmarkRunner --help` lists the runner options; `benchmark.sh` adds `--port`, `--tls`, `--profile`,
`--jvm-args`, `--server-jvm-args`, `--pin-client`, `--pin-server`, `--main` and `--repeat`. `scripts/server.sh` runs the server alone.
`ResponseDigest <endpoint>` prints every scenario's response field by field, so two arms can be diffed as text.

## Paired A/B runs

Use `scripts/schema-serde/paired-ab.sh`, which builds each arm from a git ref, interleaves the runs and writes
`paired-ab.json` for `scripts/schema-serde/paired_ab_summary.py`. See the header of each script.
On a shared benchmark host, run them through `scripts/schema-serde/e2e-remote.sh`, which queues each session on
`~/bench.lock` ("Running on a remote metal host" in `test/sdk-standard-benchmarks/README.md`).
