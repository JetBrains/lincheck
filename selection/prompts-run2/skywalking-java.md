# Brief: apache/skywalking-java (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/skywalking-java/`. Work only inside that directory.

## Your repository
- GitHub: apache/skywalking-java (928 stars on 2026-12-08)
- Directory: `./repos/skywalking-java/`
- Artifacts: org.apache.skywalking:apm-agent-core:9.6.0
- First command: `cd . && bin/hunt-fetch repos/skywalking-java org.apache.skywalking:apm-agent-core:9.6.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

The agent-side twin of the first run's apache/skywalking, whose DataCarrier had F40 (lost close) and F41 (Buffer.save over-acceptance): check whether the agent's own DataCarrier (org.apache.skywalking.apm.commons.datacarrier: buffer.Buffer, buffer.Channels, common.AtomicRangeInteger, consumer.ConsumerThread / MultipleChannelsConsumer / ConsumeDriver) has the same defects — it may live in a separate artifact (org.apache.skywalking:apm-datacarrier, last on Central 8.8.1) or be bundled/shaded into apm-agent-core. Also org.apache.skywalking.apm.agent.core.sampling.SamplingService (trySampling vs the periodic reset).
