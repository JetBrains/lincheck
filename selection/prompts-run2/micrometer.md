# Brief: micrometer-metrics/micrometer (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/micrometer/`. Work only inside that directory.

## Your repository
- GitHub: micrometer-metrics/micrometer (4910 stars on 2026-12-08)
- Directory: `./repos/micrometer/`
- Artifacts: io.micrometer:micrometer-core:1.18.0
- First command: `cd . && bin/hunt-fetch repos/micrometer io.micrometer:micrometer-core:1.18.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.micrometer.core.instrument.step: StepValue / StepLong / StepDouble (rollover driven by a Clock: use MockClock; poll vs record at a step boundary), io.micrometer.core.instrument.distribution: TimeWindowMax (ring of AtomicLongs, rotation by CAS on the last rotation time), AbstractTimeWindowHistogram / TimeWindowPercentileHistogram (rotate vs record vs takeSnapshot), io.micrometer.core.instrument.MeterRegistry (getOrCreateMeter / remove under concurrency; compare with the first run's Dropwizard findings F67, F86), CompositeMeterRegistry (add/remove registries while meters are created).
