# Optimization experiment: smithy-java SJ-ebe122c96
smithy-java `ebe122c96` ("Only invoke interceptors which have an override", 2026-10-12): call an interceptor hook
only on the interceptors whose class overrides it. FU-25 item. There is no row in `racecar-decisions.yaml` for this
id, so no row changes.
## Decision: Deferred (later individual optimization), not measured
Decided from the code in the queue's light mode (user decision, 2026-10-25: no e2e optimization experiment for this
id). No candidate commit was built, so no tests, no JMH run and no host time. The light-mode rule allows KEEP only
when a JMH run shows a gain beyond noise. No existing benchmark that this branch builds runs the interceptor chain,
so KEEP was not possible. The code reading also puts the expected e2e effect more than ten times below the smallest
CPU floor. The reasons:
1. **No buildable JMH benchmark covers the chain.** The benchmarks that make a whole client call are in
   `test/sdk-benchmarks` (`apicall/protocol/*ProtocolBenchmark`, the enhanced client benchmarks). That module does
   not build on this branch: it depends on `ec2` and `cloudfront`, which are in the off-by-default `fleet-services`
   profile (`services/pom.xml`), and on `test/protocol-tests`, which is no longer a module (root `pom.xml`, the
   Requirement 32.9 comment). `F.md` hit the same limit. `test/sdk-standard-benchmarks` only calls the codecs, the
   signer and the endpoint resolvers. `test/http-client-benchmarks` calls S3 over the network, and `s3` is not built
   here either.
2. **The expected effect is far below the e2e CPU floor.**
   - The DynamoDB clients the e2e harness uses have 4 execution interceptors. A probe against the current feature
     e2e jar (`e2e-410e742fdce3-0b18400d2093.jar`; no code change in `core`, `services` or `http-clients` between
     `410e742fdce` and `35b70eb7e55`) listed them and the hooks each one overrides. The probe, not committed, reads
     `SdkClientOption.EXECUTION_INTERCEPTORS` from each client by reflection and checks each hook's declaring class
     with `getMethod` on JDK 21 (no sub-interfaces are involved). The results were the same for
     the sync (Apache5) and async (CRT) clients:

     | interceptor | hooks it overrides |
     |---|---|
     | `HttpChecksumValidationInterceptor` | `modifyAsyncHttpResponseContent`, `modifyHttpResponseContent` |
     | `HelpfulUnknownHostExceptionInterceptor` | `modifyException` |
     | `EventStreamInitialRequestInterceptor` | `modifyHttpRequest`, `modifyAsyncHttpContent` |
     | `TraceIdExecutionInterceptor` | `beforeExecution`, `modifyHttpRequest`, `afterExecution`, `onExecutionFailure` |

   - A successful call runs 15 interceptor methods on each interceptor on the sync path and 16 on the async path
     (`modifyAsyncHttpResponse` is async only). That is 60 and 64 interface calls. With the plan's design (one list
     per hook, and the request and response modify groups decided per interceptor), 10 and 11 of them remain, so it
     skips 50 calls per sync op and 53 per async op.
   - Each skipped call is a megamorphic interface call to an empty or identity-returning default method: 4 receiver
     classes pass through each call site. This record estimates 1–3 ns per call, which was not measured. That gives
     about 0.05–0.16 µs per op. The D1 null run (`20261027-052035`) has application CPU of 94.8–145.0 µs/op on the
     four small-get and small-put cases, with floors of 2.2% (v2-sync small-get, about 2.2 µs), 3.5% (v2-async
     small-get), 3.0% (v2-sync small-put) and 2.1% (v2-async small-put, about 3.0 µs). The estimate is at most about
     7% of the smallest floor. The candidate's targets in the plan were those four `app_cpu_us_per_op` values, so
     even a full e2e experiment would most likely have ended Rejected (the plan says the same).
3. **The plan's design needs rework before it can be measured.** The plan assumed that "the chain's fields are built
   once per client", as in smithy-java (`ClientConfig` builds the chain once, `ClientConfig.java` line 87). V2
   builds a new `ExecutionInterceptorChain` on every call:
   `AwsExecutionContextBuilder.invokeInterceptorsAndCreateExecutionContext` (`core/aws-core/.../internal/
   AwsExecutionContextBuilder.java` line 167) and `BaseClientHandler` (line 221). Building 15 per-hook arrays in
   that constructor would add up to 15 small allocations and an override lookup per interceptor to every call, which
   could cost more than the skipped calls save. A port needs one of these designs instead:
   - a per-class override mask cached in a `ClassValue` (upstream uses a `ClassValue<Long>` too), with the chain
     keeping one mask per interceptor and testing a bit before each call; or
   - building the per-hook arrays once per client configuration, which changes where the chain is constructed.
   V2 targets Java 8, so the override check should not use the declaring class of `Class.getMethod`, as upstream
   does. Per the Java 8 `getMethod` Javadoc, the lookup searches the superclasses before the class's own interfaces
   and returns the first match. Take a class whose superclass implements `ExecutionInterceptor` directly and which
   itself implements a sub-interface that overrides a hook with a default method: the lookup can return the
   `ExecutionInterceptor` default, and the chain would skip a hook that runs today. This was read from the Javadoc,
   not tried on a Java 8 JVM. Walking the declared methods of the class, its superclasses and every interface other
   than `ExecutionInterceptor`, and running the hook when any of them declares it, has no such gap.
## What the upstream commit changes
Files: `client/client-core/src/main/java/software/amazon/smithy/java/client/core/interceptors/ClientInterceptorChain.java`
(+173/−26) and a new `ClientInterceptorChainTest` (+233).
- A `Hook` enum names the 20 `ClientInterceptor` hooks and their `Method`. A `ClassValue<Long>` caches, per
  interceptor class, a bit mask of the hooks whose `getMethod(...).getDeclaringClass()` is not `ClientInterceptor`.
- The constructor builds one array per hook, keeping the original order. Each hook loop runs over its own array.
- `modifyBeforeAttemptCompletion` and `modifyBeforeCompletion` keep the first non-overriding interceptor too,
  because upstream's default completion hooks rethrow a pending error ("keep the first default to preserve the
  chain's stopping point"). V2 has no such hook: its default `modifyException` returns `context.exception()`, and
  `onExecutionFailure` does nothing.
## Behavior in V2 (for the later port)
Every default method in `core/sdk-core/.../interceptor/ExecutionInterceptor.java` either does nothing (the `before*`,
`after*` and `onExecutionFailure` hooks) or returns the context's own value (`modifyRequest`, `modifyHttpRequest`,
`modifyHttpContent`, `modifyAsyncHttpContent`, `modifyHttpResponse`, `modifyHttpResponseContent`,
`modifyAsyncHttpResponseContent`, `modifyResponse`, `modifyException`). The chain already treats a returned value
that is identical to the context's value as "unchanged" (`ExecutionInterceptorChain`, the `!=` checks in each modify
method), so it neither copies the context nor validates the result. Skipping a default call therefore leaves the
results and the order of the overriding calls unchanged. Interceptors whose class declares every method keep
receiving every call: `java.lang.reflect.Proxy` interceptors, and mocks and spies made by Mockito's subclass mock
maker (the default in Mockito 4, which the SDK uses at 4.3.1).
One case does change and needs a decision before a port: Mockito's inline mock maker (used by
`core/http-auth-aws`'s tests, and the default from Mockito 5) spies on the real class in place. A spy of an
interceptor class that does not override a hook would no longer see that hook, so a test that verifies the call on
the spy would fail. The interceptor's behavior does not change, but such tests, in this repository or in users'
code, would.
## Observation, not measured
Eight of the success-path hooks pass a capturing lambda to `ArrayList.forEach` or to `reverseForEach`
(`ExecutionInterceptorChain` at `35b70eb7e55`, lines 59, 76, 80 and 105, and the four `reverseForEach` hooks:
`afterTransmission`, `beforeUnmarshalling`, `afterUnmarshalling` and `afterExecution`). Whether C2 removes those
allocations was not checked. If an allocation profile shows `ExecutionInterceptorChain` lambdas, plain indexed loops
would remove them without the override machinery, with no behavior change.
## To measure it later
Implement the `ClassValue` mask design above, with the differential test the plan describes (the previous chain
copied into the test; random interceptors overriding random hook subsets through subclasses, anonymous classes, a
superclass override and a sub-interface default override; results and call order compared). Then run
`install -pl :sdk-core`, the `codegen-generated-classes-test` interceptor tests, `SerdeBenchmarkEquivalenceTest` and
the protocol suites, and `optimization_experiment.sh` with a new `targets.json` entry (`"source": "smithy-java"`,
e2e small-get and small-put `app_cpu_us_per_op`, both clients). Measure it together with other per-call pipeline
work, because on its own it is below the e2e floor.
## FU-25 change
The `ebe122c96` clause of FU-25 in `.kiro/specs/schema-decoupling-serde/followups.md` now gives the decision and
points to this record.
