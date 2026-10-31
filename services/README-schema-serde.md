# Services on the schema-serde branch

On this branch the `services` reactor builds only the Prototype_Service_Set
(see `.kiro/specs/schema-decoupling-serde`, open decision OD-7 and Requirement 33):

| Module | Protocol |
|---|---|
| `sqs` | awsJson1_0 (awsQueryCompatible) |
| `secretsmanager` | awsJson1_1 |
| `account` | restJson1 |
| `route53` | restXml |
| `sns` | awsQuery |
| `cloudwatch` | rpcv2Cbor (also awsJson1_0, awsQuery) |
| `dynamodb` | awsJson1_0 (benchmarks) |

`secretsmanager` and `account` are generated from native Smithy models in `<module>/model/`
(copied from `aws-models/<service>/smithy/model.json`, OD-15); the other five go through the
C2J_Converter. The seven modules depend on the `schema` artifact for their generated Schema
classes (task 1.31). A non-prototype service built with the branch's codegen would need the same
dependency.

Every other service is listed in the `fleet-services` Maven profile in `services/pom.xml`,
which is off by default. The `aws-sdk-java` aggregator only depends on those services (and on
`s3-transfer-manager`, which needs `s3`) when the same profile is active.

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
`*NewPathTest` classes, `client-mock-plugin`'s `ResponseGeneratorRoundTripTest`, and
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

## Non-prototype services cannot regenerate here until phase 6

Schema codegen makes the IntermediateModel Smithy-only and removes the legacy marshaller
generators. After that, the codegen on this branch can no longer generate non-prototype services
the way they are built today. Regenerating the whole fleet is phase 6 of the implementation
order, which the prototype does not deliver.

`-P fleet-services` restores the full module list, for example to inspect the reactor or to
build against the merge base. Do not expect non-prototype services to generate or compile with
the branch's codegen once the phase 1 codegen changes land.

```bash
# Default: prototype services only
mvn clean install -pl :sqs,:secretsmanager,:account,:route53,:sns,:cloudwatch,:dynamodb -P quick --am

# Full module list (not expected to regenerate on this branch)
mvn validate -P quick,fleet-services
```

## Known dependencies on non-prototype services

These modules outside `services/` still depend on non-prototype service artifacts (mostly `s3`,
`sts`, `sso` and `iam`). With the profile off, those artifacts are not built by the reactor and
must come from the local Maven repository:

- `services/sqs` (test scope: `iam`, `sts`)
- `services-custom/s3-transfer-manager` (`s3`)
- `v2-migration` (`sts`)
- `test/architecture-tests`, `test/auth-tests`, `test/http-client-benchmarks`,
  `test/module-path-tests`, `test/old-client-version-compatibility-test`, `test/s3-benchmarks`,
  `test/s3-tests`, `test/sdk-benchmarks`, `test/sdk-native-image-test`,
  `test/sdk-standard-benchmarks`, `test/stability-tests`, `test/tests-coverage-reporting`,
  `test/v2-migration-tests`

## Legacy protocol test modules

`test/protocol-tests` and `test/protocol-tests-core` (the C2J-based Legacy_Protocol_Tests) are no
longer in the root reactor; `test/smithy-protocol-tests` and `test/smithy-protocol-tests-core`
replace them (Requirement 32.9). Their sources stay on disk for the legacy disposition tool
(task 1.34). These modules still depend on the legacy artifacts, which must come from the local
Maven repository:

- `test/module-path-tests` (`protocol-tests`)
- `test/sdk-benchmarks` (`protocol-tests`)
- `test/sdk-standard-benchmarks` (`protocol-tests-core`)
