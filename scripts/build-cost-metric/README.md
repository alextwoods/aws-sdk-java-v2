# Build-cost metric (basket v1)

A fixed basket of the Maven commands developers and coding agents run most often, timed on two trees and
aggregated into one number. Use it to compare build and test cost before and after a build change.

## The basket

`basket.sh` defines the 12 items, B1 to B12: dependency builds (cold and warm), a single-module install, iterating
on sdk-core, utils, s3 and codegen-generated-classes-test, single-test runs, an upstream change, a code generator
change, and the final default-profile check. Each item has a fixed starting state. Some items apply a scripted
method-body edit (`edits.py`) that changes bytecode, and revert it afterwards. The command strings are identical on
every tree. On a tree without the `dev` profile, Maven warns and runs the default build.

## Running it

Run each item from the root of the tree being measured, one Maven build at a time, on a machine with nothing else
running:

```bash
TREE=master COMMIT=$(git rev-parse --short HEAD) M2=/path/to/private/m2 OUT=/path/to/out \
  scripts/build-cost-metric/basket.sh B4 1
```

A round runs B1 to B12 in order, because each item starts from the state the previous items leave. Run 3 rounds per
tree, and interleave the trees per item so slow drift on the host affects all of them equally. Use a separate local
repository per tree, seeded with third-party artifacts only. Each run appends one row to `$OUT/basket-v1.tsv`.

`console_tests.py tsv` adds the test counts from surefire's console output to the TSV. The XML reports undercount
on some surefire versions; see the script's docstring.

## Aggregating

```bash
python3 scripts/build-cost-metric/aggregate.py --tsv <basket-v1.tsv> --compare master:poc
```

It reports the equal-weight geomean speedup (the headline), the weighted geomean (`weights.tsv`), expected build
minutes per typical task, the worst-case ratio, and a per-item table with test counts. A 3 s noise floor is applied,
and the result without it is reported too.

## Results

`results/` holds the v1 campaign: origin/master `8e8ea9638fd` against the PR 1-5 proof of concept `1c70d93fdd9`,
3 rounds on an 8-vCPU Linux host with JDK 21 and Maven 3.9.16. The headline is a 3.89x equal-weight geomean speedup;
`results/aggregate-output.md` has the full table.
