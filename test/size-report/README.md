# size-report

Builds the Size_Report (Requirement 36) and checks it against `docs/design/schema-serde/size-report.md`. The report
compares the Baseline_Build with the feature build for each reported Prototype_Service_Set service: compressed JAR
bytes, uncompressed class bytes, class count, bytes per package, the seven-category breakdown of Requirement 36.2,
and the runtime module JARs (Requirement 36.6). It also measures the JARs of the higher-level libraries in the
Library_Integration_Analysis (Requirement 38.2, `size-report.libraries`). The report's Method section documents the
category rules and the ASM attribution.

## Baseline_Build

The Baseline_Build is the merge base of this branch (`1f0718270f8c`), built from source with the same JDK, Maven
flags and compiler options as the feature build (Requirement 36.7). The released `2.49.6` JAR is not used: it was
built by the release pipeline with JDK 17.

```bash
scripts/schema-serde/build-size-baseline.sh            # all seven prototype services and the three libraries by default
```

The script checks the commit out into a worktree under `$TMPDIR`, runs
`mvn -o clean install -P quick -pl <modules> -am` there with its own local repository (`maven.repo.local.tail`
reads the shared one), and writes `~/.cache/aws-sdk-java-v2/size-baseline/1f0718270f8c/`:

- `jars/<artifactId>.jar`: each service JAR and its `software.amazon.awssdk` runtime dependencies
- `build-info.properties`: commit, JDK, Maven version and flags, and the effective compiler options

It fails if the effective `maven-compiler-plugin` configuration differs between the commit and the current checkout.
Rerun it after changing JDK. Point the build at another directory with `-Dsize-report.baselineDir=<dir>`.

## Check and regenerate

Build the reported services first (checkpoint 6 builds them with `-P quick --am`), then:

```bash
mvn clean install -pl :size-report                            # fails if size-report.md is out of date
mvn clean install -pl :size-report -Dsize-report.update=true  # rewrites size-report.md
```

`SizeReportDocumentTest` fails if the Baseline_Build is missing, if its JDK differs from the JDK running the build,
or if the class files of the two builds show different compiler options. Any change to a reported service's
generated code changes the report, so regenerate and commit `size-report.md` with such changes.

## Adding services

The report covers the seven Prototype_Service_Set services (`size-report.services` in `pom.xml`). To add one:

1. Add the service as a `test`-scoped dependency in `pom.xml` and to `size-report.services`
   (`artifactId=Display name`, comma-separated, report order; the display name is the one
   `disabled-customizations.md` uses).
2. Rebuild the baseline with every reported service: `scripts/schema-serde/build-size-baseline.sh --modules
   <all reported services>`.
3. Regenerate the report.

## Adding libraries

The report also measures the `services-custom` libraries of the Library_Integration_Analysis (`size-report.libraries`
in `pom.xml`: S3 Event Notifications, SNS Message Manager and `message-payloads`). Each row is the library's own JAR:
compressed bytes, uncompressed class bytes and class count, with no categories.
`scripts/schema-serde/library_integration_analysis.py` reads these rows. To add a library:

1. Add it as a `test`-scoped dependency in `pom.xml` and to `size-report.libraries`.
2. Rebuild the baseline with `--libraries <all reported libraries>`. A library with no module in the Baseline_Build
   commit is recorded in `baseline.absentLibraries` and reported as new, with 0 bytes in the Baseline_Build.
3. Regenerate the report.

## Size-reduction opportunities

`ReductionOpportunity` lists the further reductions of Requirement 36.5. Each one selects the feature build code it
would remove (whole classes, or members of `model` classes), and the report measures that code in every service JAR.
Add an opportunity there, not in `size-report.md`. Each opportunity has a `Status`. One the feature build applies is
`APPLIED`, and its selection is narrowed to the code its lever removes: the report shows it as *Applied* and leaves it
out of the sums (row 3, applied by size lever 1 on `perf/size-levers`; rows 4 to 8 and 10, applied by the round-2 size
levers on `perf/size-levers-round2-apply`). Code an applied row still selects is code its lever leaves in place, such
as the generated fetchers of the paginators that cannot use `SchemaPageFetcher`; the report shows it as *Applied,
except* with its estimate and class count, also outside the sums. One that was implemented, measured and decided against
is `NOT_APPLIED`, with the reason in its description: the report shows *Not applied* with its measured estimate and
leaves it out of the sums (row 1, the generic collection serde of size lever 2; FU-1). Every other opportunity is
`OPEN`.
