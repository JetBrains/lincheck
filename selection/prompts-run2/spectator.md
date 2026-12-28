# Brief: Netflix/spectator (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/spectator/`. Work only inside that directory.

## Your repository
- GitHub: Netflix/spectator (769 stars on 2026-12-08)
- Directory: `./repos/spectator/`
- Artifacts: com.netflix.spectator:spectator-api:1.10.12
- First command: `cd . && bin/hunt-fetch repos/spectator com.netflix.spectator:spectator-api:1.10.12`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.netflix.spectator.impl: StepLong / StepDouble / StepValue (ManualClock: poll vs add across a step boundary), AtomicDouble; com.netflix.spectator.api: AbstractRegistry.getOrCreate (type conflicts under concurrency; compare F67), DefaultTimer / DefaultDistributionSummary (count and total updated separately), CompositeRegistry (add/remove registries vs meter use), patterns.PolledMeter, api.SwapMeter / impl.SwapMeter.
