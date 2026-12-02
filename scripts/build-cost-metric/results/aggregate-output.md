Rows used: 81 (rounds >= 1). Times are MEASURED (cloud desktop, 8 vCPU, Linux).

### master -> poc

| aggregate | value |
|---|---|
| equal-weight geomean speedup, noise floor 3.0 s (headline) | 3.889x |
| equal-weight geomean speedup, no floor | 3.889x |
| weighted geomean speedup, noise floor 3.0 s | 4.227x |
| weighted geomean speedup, no floor | 4.227x |
| expected build minutes per task, master | 40.6 min |
| expected build minutes per task, poc | 14.6 min (2.78x less) |
| worst case max(new/base) | 0.602 (B12) |

| item | weight | master median (min-max) s | poc median (min-max) s | speedup | n | tests master | tests poc | flags |
|---|---|---|---|---|---|---|---|---|
| B1 | 5.7% | 109.3 (102.8-109.4) | 58.4 (57.3-58.5) | 1.87x | 3/3 |  |  |  |
| B2 | 5.7% | 104.4 (103.5-105.2) | 18.1 (18.0-18.1) | 5.77x | 3/3 |  |  |  |
| B3 | 13.3% | 65.2 (63.9-65.8) | 14.5 (14.2-14.6) | 4.51x | 3/3 |  |  |  |
| B4 | 15.2% | 176.2 (175.9-176.9) | 40.9 (40.9-41.1) | 4.31x | 3/3 | sdk-core=2422/0/0/281 or sdk-core=2422/0/0/282 | sdk-core=2422/0/0/282 | test counts vary between runs |
| B5 | 4.8% | 120.9 (120.8-121.4) | 24.6 (24.6-24.8) | 4.92x | 3/3 | utils=955/0/0/156 | utils=955/0/0/156 | base:downloads |
| B6 | 7.2% | 311.7 (310.0-317.3) | 105.7 (105.4-106.6) | 2.95x | 3/3 | s3=2233/0/0/78 | s3=2233/0/0/78 |  |
| B7 | 15.6% | 533.8 (527.4-534.1) | 74.6 (74.5-77.1) | 7.15x | 3/3 | codegen-generated-classes-test=3753/0/0/1 | codegen-generated-classes-test=3769/0/0/1 | more tests on poc (3769 vs 3753) |
| B8 | 14.9% | 20.8 (20.5-20.9) | 6.8 (6.7-7.0) | 3.03x | 3/3 | sdk-core=3/0/0/0 | sdk-core=3/0/0/0 |  |
| B9 | 7.0% | 74.1 (73.7-74.5) | 10.3 (10.3-10.4) | 7.18x | 3/3 | s3=40/0/0/0 | s3=40/0/0/0 |  |
| B10 | 4.8% | 473.6 (473.5-475.7) | 128.8 (126.6-130.4) | 3.68x | 3/3 | sdk-core=2422/0/0/282;s3=2233/0/0/78 | sdk-core=2422/0/0/282;s3=2233/0/0/78 | new:3 failed run(s); new:6 flaky run(s) retried |
| B11 | 2.9% | 599.1 (587.9-609.4) | 144.5 (144.4-145.9) | 4.14x | 3/3 | codegen=853/0/0/0;codegen-maven-plugin=0/0/0/0;codegen-generated-classes-test=3753/0/0/1 | codegen=1441/0/0/0;codegen-maven-plugin=119/0/0/0;codegen-generated-classes-test=3769/0/0/1 | more tests on poc (5329 vs 4606) |
| B12 | 2.9% | 491.0 (489.4-497.4) | 295.6 (292.7-298.3) | 1.66x | 3/3 | sdk-core=2422/0/0/282;s3=2233/0/0/78 | sdk-core=2422/0/0/282;s3=2233/0/0/78 |  |

