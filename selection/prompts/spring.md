# Brief: spring-projects/spring-framework

You are one agent of a bug hunt that tests the concurrent data structures of 40 open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md` completely before doing anything else. It defines the rules, the tools,
   how to write tests, how to triage failures, and the exact format of the deliverable.
2. Look at the reference example `./repos/jctools/` (RESULT.md, tests/, jcstress/).
3. Do the work for your repository and write `./repos/spring/RESULT.md`.

## Your repository
- GitHub: spring-projects/spring-framework (60320 stars on 2026-11-18)
- Directory: `./repos/spring/`
- Artifacts: org.springframework:spring-core:7.0.10
- First command: `cd . && bin/hunt-fetch repos/spring org.springframework:spring-core:7.0.10`
- JDK 17 (the default).

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources, drop what does not exist, and choose better targets if you find them (GUIDE §3a).

org.springframework.util.ConcurrentReferenceHashMap (strong refs are not available: use ReferenceType.SOFT with a tiny map; put/get/remove/putIfAbsent/replace/size; lock-free reads of plain array slots), org.springframework.util.ConcurrentLruCache (get(key) with a generator, contains/remove/size; read/write buffers with lazySet), org.springframework.util.function.SingletonSupplier, org.springframework.util.ConcurrentLinkedMultiValueMap-free, org.springframework.core.io.buffer.*-free, org.springframework.util.concurrent.* futures (SettableListenableFuture if still present), org.springframework.cache.concurrent.ConcurrentMapCache (spring-context; optional), org.springframework.util.backoff-free.

## Reminders
- The machine is busy: two cores are shared by about ten agents, so every `hunt-*` call queues, often for
  5–15 minutes. That is normal; do not retry, do not work around it. Batch your work: write all test classes
  first, compile once, then use `hunt-run-class` (it runs `jmm` first and stops when that passes).
- Budget for this repository: 4–6 test classes, chosen where relaxed memory can matter (GUIDE §3a);
  prefer one custom scenario per suspicion over long random runs.
- Never start a JVM except through the `hunt-*` scripts; never run anything in the background; never use
  `pkill`/`kill`.
- Only `./bin/hunt-*` scripts may start JVMs; work only inside your directory; GitHub is read-only.
- A finding counts only after GUIDE §6: minimized test, explanation from the library's source lines,
  quoted contract, model check (tool gap?), jcstress for store-buffering patterns, upstream check.
- Report exactly what ran. TIMEOUT, "not run" and NO-FINDING are fine results; invented passes and
  unverified "bugs" are not.
- Your final message: the results table from RESULT.md, one paragraph per finding, one line per tool gap.
