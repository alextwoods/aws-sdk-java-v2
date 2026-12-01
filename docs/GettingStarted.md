## Working on the SDK

### Things to Know
* The SDK is built on Java 8
* [Maven][maven] is used as the build and dependency management system
* The majority of the service client code is auto-generated using the [code
  generator][codegen]

### Development Environment Setup Tips
If you use IntelliJ IDEA, the following config files will be used by default for your project-level settings:

- [Copyright](https://raw.githubusercontent.com/aws/aws-sdk-java-v2/master/.idea/copyright/AWS_Java_SDK_2_0.xml)

  This automatically inserts the license header to the top of source files that you create.

- [Code style](https://raw.githubusercontent.com/aws/aws-sdk-java-v2/master/.idea/codeStyles/Project.xml)
  
  This will help ensure your code follows our code style guidelines.

- [Inspections](https://raw.githubusercontent.com/aws/aws-sdk-java-v2/master/.idea/inspectionProfiles/AWS_Java_SDK_2_0.xml)

  This will help ensure your code is correct and follows our best practices. Please ensure your changes do not generate any new inspection warnings.

If you have Checkstyle integrated with your IDE, we also recommend
configuring it with our
[Checkstyle config](https://raw.githubusercontent.com/aws/aws-sdk-java-v2/master/build-tools/src/main/resources/software/amazon/awssdk/checkstyle.xml)
so you can see any violations in line with the code.

### Building
Since the SDK is a normal Maven project, the usual `mvn package` and `mvn
install` commands are all you need to build the SDK.

One important thing to note is that if you're working on the [code
generator][codegen], be sure to do a `mvn install` rather than a phase that
comes earlier such as `compile` or `test` so that the build uses the
correct code generator JAR (i.e. the one including your changes). When in
doubt, just use `mvn package`.

#### Disabling Checkstyle/SpotBugs
Normally Checkstyle and SpotBugs scans run as part of the build process.
However, this slows down the build significantly so if you need to be able to
iterate quickly locally, you can turn either of them off by setting the
appropriate properties:

```sh
# skips both Checkstyle and SpotBugs
$ mvn install -Dspotbugs.skip=true -Dcheckstyle.skip=true
```

#### Fast iteration on a single module
To check a change to one module quickly, build its dependencies once and then
verify only that module with the `dev` profile:

```sh
# once, and again after pulling or after changing a module it depends on
# (for example test/service-test-utils or the code generator)
mvn install -pl :<module> -am -P quick -T 1C -Dmaven.test.skip=true

# then, while iterating
mvn verify -pl :<module> -P dev

# or run one test class
mvn test -pl :<module> -P dev -Dtest=MyClassTest
```

The `dev` profile keeps Checkstyle and the unit tests, and runs test classes in
parallel JVM forks (`forkCount=1C`). It skips SpotBugs, dependency analysis,
japicmp, Javadoc, and JaCoCo. CI still runs all of these, so run
`mvn clean verify -pl :<module>` (the default profile) as the final check
before you open a pull request.

The profile also sets the `awssdk.test.shortDurations` system property (see
[Shorter load and soak tests](#shorter-load-and-soak-tests-awssdktestshortdurations)).

Leaving out `clean` lets Checkstyle and the compiler reuse earlier work.
Service code generation detects changes to service models, customizations and
the code generator, and regenerates without `clean`. Add
`-Dcodegen.forceGenerate=true` to force it. Run `clean` in `core/regions` or
`core/aws-core` after changing `codegen-lite` or its inputs (for example
`partitions.json`): that generator still refuses to overwrite a generated file
whose content changes ("Attempted to clobber existing file"). Building a branch
whose code generator has no up-to-date check (its codegen step logs neither
`Generated code is up to date` nor `Generating code [reason=...]`) in a tree
that a newer branch built can need `clean` once, for the modules that fail.

Optionally, [mvnd](https://github.com/apache/maven-mvnd) (the Maven Daemon) can
run the same command with a warm JVM: `mvnd verify -pl :<module> -P dev`.

See [Building and Testing](guidelines/building-and-testing.md) for changing an
upstream module, changing the code generator, and working in several checkouts.

#### Shorter load and soak tests (`awssdk.test.shortDurations`)
The root POM passes `awssdk.test.shortDurations` to every surefire fork. It is
`false` by default and `true` only in the `dev` profile. Tests read it through
`TestDurations.select(fullLength, shortened)` (in `test-utils`) and run a
shorter soak, load, or convergence window when it is `true`. For example,
`SimplePublisherTest` soaks for 500 ms instead of 5 s.

CI does not use the `dev` profile, so it always runs these tests at full
length. Add `-Dawssdk.test.shortDurations=true` to another build to get the
short values there. Because Maven always sets the property, the
`AWSSDK_TEST_SHORT_DURATIONS` environment variable has no effect in a Maven
build.

Only use `TestDurations` for tests whose duration or volume is the point of the
test (load, soak, and rate-convergence tests), and keep every assertion
meaningful at the shorter value. Do not use it to hide sleeps, retry backoff,
or long timeouts. Fix those tests instead (wait on the actual condition, use
`BackoffStrategy.retryImmediately()`, configure a shorter timeout), so they are
fast in CI as well.

### Testing
#### Unit Tests
As described in the project structure, tests are split between unit and
integration tests. During the normal `test` lifecycle phase, only the unit
tests are run.

```sh
# runs the unit tests
mvn install
```

This builds and tests the whole repository (about an hour in CI). To test
one module, see [Fast iteration on a single module](#fast-iteration-on-a-single-module).

### Integration Tests
__Before running the integration tests, be aware that they require active AWS
IAM credentials, and because they will make actual calls to AWS, will incur a
cost to the owner of the account.__

If you're writing an integration test, try to see if it's possible to write it
as a set of unit tests with mocked responses instead.

#### Test Credentials

As mentioned above, you will need to have active IAM credentials that the tests
will use to authenticate with AWS, and it will need to have an attached IAM
policy that is allowed to perform the actions the tests will be running.

All integration tests are written to locate these credentials in
`$HOME/.aws/awsTestAccount.properties`:

```
$ cat $HOME/.aws/awsTestAccount.properties

accessKey = ...
secretKey = ...
```

#### Running the Integration Tests

In order to run the integration tests along with the unit tests, you must
activate the `integration-tests` profile

```sh
# runs both unit and integration tests
mvn install -P integration-tests
```

[maven]: https://maven.apache.org/
[codegen]: https://github.com/aws/aws-sdk-java-v2/blob/master/codegen
