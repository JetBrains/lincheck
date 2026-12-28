# Brief: line/armeria (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/armeria/`. Work only inside that directory.

## Your repository
- GitHub: line/armeria (5153 stars on 2026-12-08)
- Directory: `./repos/armeria/`
- Artifacts: com.linecorp.armeria:armeria:1.43.1
- First command: `cd . && bin/hunt-fetch repos/armeria com.linecorp.armeria:armeria:1.43.1`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.linecorp.armeria.common.stream: DefaultStreamMessage / StreamMessageAndWriter (write/close/abort vs subscribe, with an event loop: pass an executor that runs inline if the API allows), com.linecorp.armeria.client.circuitbreaker: NonBlockingCircuitBreaker + SlidingWindowCounter (lock-free bucket rotation; a ticker can be injected through CircuitBreakerBuilder.ticker), com.linecorp.armeria.common.util.ReentrantShortLock, client.endpoint selection strategies (WeightedRoundRobinStrategy), common.util.AsyncCloseableSupport (close once, whenClosed).
