# Brief: prometheus/client_java (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/prometheus/`. Work only inside that directory.

## Your repository
- GitHub: prometheus/client_java (2290 stars on 2026-12-08)
- Directory: `./repos/prometheus/`
- Artifacts: io.prometheus:prometheus-metrics-core:1.10.0
- First command: `cd . && bin/hunt-fetch repos/prometheus io.prometheus:prometheus-metrics-core:1.10.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.prometheus.metrics.core.metrics.Buffer (observations racing with a collect: an AtomicLong observation count with a 'buffering' bit, appendToBuffer under a lock, run(): the collector waits for in-flight observations), Histogram (classic + native buckets: observe vs collect / reset), Summary (SlidingWindow of CKMS quantiles), Counter (DoubleAdder + exemplars), exemplars.ExemplarSampler (rate-limited exemplar slots).
