# Services on the schema-serde branch

A C2J service module is generated with schema-based serialization when every `customization.config` under its
`codegen-resources` sets `"schemaSerde": true` (sqs, route53, sns, cloudwatch, dynamodb, bedrockruntime,
transcribestreaming, cloudwatchlogs, kinesis; secretsmanager and account are generated from native Smithy models in
`<module>/model/`); every other service keeps its generated marshallers.

## Moving a service to schema serde

The flag selects the code generator, but the module's `pom.xml` must change with it. `services/sqs/pom.xml` is the
reference. To move a C2J service module:

1. Set `"schemaSerde": true` in every `customization.config` under the module's `codegen-resources`. A module with
   several model roots (DynamoDB has `dynamodb` and `dynamodbstreams`) sets it in each one; setting it in only some of
   them fails generation. Remove a `customServiceMetadata.protocol` entry that names a protocol the converter does
   not map (Kinesis had `cbor`, which gives no protocol trait); Kinesis then sends awsJson1_1 (FU-55).
2. Replace the dependencies on the legacy protocol module (`aws-json-protocol`, `aws-xml-protocol`,
   `aws-query-protocol`, `smithy-rpcv2-protocol` or, for Kinesis, `aws-cbor-protocol`) and `protocol-core` with:
   - `schema`, for the generated schema classes;
   - `http-client-protocol`, for `ClientProtocolHandlers`, which the generated clients call
     (`dependency:analyze-only` fails the build without it);
   - the client protocol module of the service's protocol: `aws-json-client-protocol` (awsJson1_0, awsJson1_1),
     `rest-json-client-protocol`, `rest-xml-client-protocol`, `aws-query-client-protocol` or
     `rpcv2-cbor-client-protocol`. Add the module of each other protocol a test or a `serviceProtocol(...)` value
     uses (CloudWatch also has `aws-json-client-protocol` and `aws-query-client-protocol`).

   Keep the legacy protocol module and `protocol-core` while the module still generates any marshaller: a model root
   that gets no schemas (DynamoDB Streams), or an event-stream operation that stays on the legacy path because its
   default protocol is awsQuery or ec2Query or an event class has no schema serde members. Other event-stream
   operations run on the schema path and need no legacy module; keep `eventstream`, `http-auth-aws-eventstream` and
   `aws-crt-client` dependencies as they are.
3. Configure japicmp as `services/sqs/pom.xml` does: exclude `software.amazon.awssdk.services.<svc>.transform.*`,
   the `@SdkInternalApi` marshallers that are no longer generated; add the module to `includeModules` if the root
   `pom.xml` does not list it; and keep the `interfaces` execution and the compatibility-change overrides, with the
   reasons given in the SQS pom.
4. Set `<schema-serde.ban-smithy.skip>false</schema-serde.ban-smithy.skip>` in the module's properties, so the
   enforcer rule in `services/pom.xml` keeps Smithy out of the compile and runtime scopes.
5. Move hand-written code and tests that use the generated `transform` marshallers off them.
6. For a service with event-stream operations, check the event-stream differences from the legacy SDK
   (`docs/design/schema-serde/porting-deviations.md`, "Event stream encoders and decoders") before the move ships:
   with event-stream input, run a real-endpoint integration test that sends events through the schema client
   (no per-event `Content-Length`, FU-56); with non-string `eventheader` members, check that the service accepts typed
   headers (FU-54); on restXml, check the event-stream error mapping (FU-59).
7. Build the module with its tests and japicmp (`mvn install -pl :<svc>`), and add it to the list above.

Moving a service back reverses these steps: remove the flag and restore the legacy dependencies and japicmp
configuration of the Baseline_Build.

## Schema layout and operation shape

Schema-path services are generated with the shape-local schema layout and lazy operation
accessors (HL-D, the cold-start fix): each model class holds its own `SCHEMA` and the lists and
maps anchored on it, `<Svc>SchemaHolders` holds recursive components and structures without a
class, `<Svc>Schemas*` holds only the leaf schemas, and `<Svc>Operations` builds each
`ApiOperation` on the first call of its accessor, such as `SqsOperations.sendMessage()`.

The previous output, partition classes with one `ApiOperation` constant per operation (P-A), is
a codegen-time rollback. The two switches are independent:

```bash
mvn ... -Daws.codegen.schemaLayout=partitions -Daws.codegen.operationsShape=constants
```

All four combinations generate, but only P-A and HL-D have been measured. Types-only generation
(`s3-event-notifications`) always uses the partitions layout.

The rollback covers generated code only. Hand-written code calls the default accessors
(`DynamoDbOperations.getItem()`), which `constants` does not generate: the seven services'
`*SchemaSerdeTest` classes, `client-mock-plugin`'s `ResponseGeneratorRoundTripTest`, and
`sdk-standard-benchmarks`' main code (`SerdeBenchmarkProtocols`, `SchemaSerdeProtocol`,
`SchemaExtensionBenchmark`). With `-Daws.codegen.operationsShape=constants`, build with
`-Dmaven.test.skip=true` and leave `sdk-standard-benchmarks` out:

```bash
mvn ... install -P quick -Dmaven.test.skip=true \
    -Daws.codegen.schemaLayout=partitions -Daws.codegen.operationsShape=constants \
    -pl :sqs,:secretsmanager,:account,:route53,:sns,:cloudwatch,:dynamodb,:client-mock-plugin
```

Using the rollback for more than that means moving those callers back to the constants
(`DynamoDbOperations.GET_ITEM`). The layout switch alone (`-Daws.codegen.schemaLayout=partitions`)
has no such limit, because no hand-written code references holders or hosted fields.

## Model `equals` and `hashCode`

Schema-path model classes compute `hashCode()` and the member comparison of `equals()`
(`equalsBySdkFields`) from the model schema through `SchemaEquality` (size-report row 7). The
results are the same as the per-member generated methods, but the calls are about 2–12× slower.
The SDK's request and response processing does not call them; user code that compares models or
uses them as map or set keys pays the difference. A service keeps the per-member generated
methods with this `customization.config` entry:

```json
"generatedEqualsAndHashCode": true
```

No service on this branch sets it.

## `sdkFields()` and code shrinkers

Generated builders inherit `sdkFields()` and `sdkFieldNameToField()` from `SdkPojo`; model
classes keep overrides that call the same code. Both read the field settings of the service from
the `@SdkFieldsSettings` annotation on the model package's `package-info` class. An application
that shrinks or obfuscates its code (ProGuard, R8) must keep both:

```
-keep class **.package-info
-keepattributes RuntimeVisibleAnnotations
```

Without them, `sdkFields()` and `sdkFieldNameToField()` of the generated classes throw
`IllegalStateException`. The schema serde path itself never calls them.
