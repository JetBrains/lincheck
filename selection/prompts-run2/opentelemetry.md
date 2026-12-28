# Brief: open-telemetry/opentelemetry-java (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/opentelemetry/`. Work only inside that directory.

## Your repository
- GitHub: open-telemetry/opentelemetry-java (2491 stars on 2026-12-08)
- Directory: `./repos/opentelemetry/`
- Artifacts: io.opentelemetry:opentelemetry-sdk-metrics:1.68.0
- First command: `cd . && bin/hunt-fetch repos/opentelemetry io.opentelemetry:opentelemetry-sdk-metrics:1.68.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.opentelemetry.sdk.metrics.internal.state.DefaultSynchronousMetricStorage (delta temporality: the AggregatorHolder is swapped at collection while recording threads count themselves in and out; record vs collect must not lose or double-count a measurement), aggregator handles (DoubleSumAggregator / LongSumAggregator handles, DoubleExplicitBucketHistogramAggregator), exemplar reservoirs (ReservoirCell), io.opentelemetry.sdk.common.CompletableResultCode (succeed/fail/whenComplete). Drive collection through an InMemoryMetricReader-like reader if the artifact has one (opentelemetry-sdk-testing), or through the storage classes directly.
