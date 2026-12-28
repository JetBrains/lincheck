# Brief: neo4j/neo4j

You are one agent of a bug hunt that tests the concurrent data structures of 40 open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md` completely before doing anything else. It defines the rules, the tools,
   how to write tests, how to triage failures, and the exact format of the deliverable.
2. Look at the reference example `./repos/jctools/` (RESULT.md, tests/, jcstress/).
3. Do the work for your repository and write `./repos/neo4j/RESULT.md`.

## Scout mode — read this, it overrides the guide where they differ

CPU time on this machine turned out to be the scarce resource: two cores, about ten agents, and every
`hunt-*` call waits several minutes in a queue. Your job is therefore a **scouting pass**, not a full
investigation; the lead agent re-verifies every candidate afterwards.

- **Hard cap: 12 `hunt-*` calls in total** (fetch and compile included). Plan them before you start.
- Read the sources first (free), pick **at most 4 structures** where relaxed memory can matter (GUIDE §3a),
  write all test classes, compile **once**, then run each class once with
  `bin/hunt-run-class repos/<slug> <Class> 180` (it runs `jmm` first and stops when that passes).
- Prefer one or two **custom scenarios** aimed at a specific suspicion (`iterations(0)`, seconds to run) over
  random scenarios; if you use random scenarios keep `iterations(8).invocationsPerIteration(1000)`.
- For a failure: read the log, explain it from the library's source lines and access modes, quote the
  documentation, and classify it **provisionally**. You may spend one call on a minimized custom-scenario
  test per candidate. **Do not run jcstress, do not write tool-gap reproducers, do not re-run to be sure**
  (GUIDE §6 steps 5 and 7 are done by the lead; step 6, the upstream check, is free and welcome).
  herd7 (`bin/hunt-herd`) needs no JVM slot and does not count against the cap.
- If a class cannot be loaded or a run times out, record it and move on.
- Then write RESULT.md in the format of GUIDE §7; in "Findings" call each entry a *candidate* and state what
  is verified (sc passes? explained from source? contract quoted?) and what is not.

## Your repository
- GitHub: neo4j/neo4j (17454 stars on 2026-11-18)
- Directory: `./repos/neo4j/`
- Artifacts: org.neo4j:neo4j-concurrent:2026.10.2 org.neo4j:neo4j-common:2026.10.2 org.neo4j:neo4j-id-generator:2026.10.2 org.neo4j:neo4j-collections:2026.10.2
- First command: `cd . && bin/hunt-fetch repos/neo4j org.neo4j:neo4j-concurrent:2026.10.2 org.neo4j:neo4j-common:2026.10.2 org.neo4j:neo4j-id-generator:2026.10.2 org.neo4j:neo4j-collections:2026.10.2`
- This one probably needs JDK 21: prefix every hunt-* call with HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 (try 17 first only if the class files allow it).

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources, drop what does not exist, and choose better targets if you find them (GUIDE §3a).

Needs JDK 21 (HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64); verify each coordinate exists and drop the ones that do not. org.neo4j.util.concurrent: WorkSync (apply(work): every submitted Work is applied exactly once; combining queue), BinaryLatch (release/await), ArrayQueueOutOfOrderSequence / OutOfOrderSequence (offer(number, meta)/get/highestEverSeen), DecayingFlags-free, Futures-free; org.neo4j.internal.id.indexed: ConcurrentSparseLongBitSet, MpmcLongQueue / SpmcLongQueue / DynamicConcurrentLongQueue (offer/takeOrDefault/size); org.neo4j.collection: -free; org.neo4j.kernel.impl.locking (forseti) is in neo4j-kernel (heavy: optional).

## Reminders
- The machine is busy: two cores are shared by about ten agents, so every `hunt-*` call queues, often for
  5–15 minutes. That is normal; do not retry, do not work around it. Batch your work: write all test classes
  first, compile once, then use `hunt-run-class` (it runs `jmm` first and stops when that passes).
- Budget for this repository: 3–5 test classes, chosen where relaxed memory can matter (GUIDE §3a);
  prefer one custom scenario per suspicion over long random runs.
- Never start a JVM except through the `hunt-*` scripts; never run anything in the background; never use
  `pkill`/`kill`.
- Only `./bin/hunt-*` scripts may start JVMs; work only inside your directory; GitHub is read-only.
- A finding counts only after GUIDE §6: minimized test, explanation from the library's source lines,
  quoted contract, model check (tool gap?), jcstress for store-buffering patterns, upstream check.
- Report exactly what ran. TIMEOUT, "not run" and NO-FINDING are fine results; invented passes and
  unverified "bugs" are not.
- Your final message: the results table from RESULT.md, one paragraph per finding, one line per tool gap.
