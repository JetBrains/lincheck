# Brief: apache/cassandra

You are one agent of a bug hunt that tests the concurrent data structures of 40 open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md` completely before doing anything else. It defines the rules, the tools,
   how to write tests, how to triage failures, and the exact format of the deliverable.
2. Look at the reference example `./repos/jctools/` (RESULT.md, tests/, jcstress/).
3. Do the work for your repository and write `./repos/cassandra/RESULT.md`.

## Your repository
- GitHub: apache/cassandra (10152 stars on 2026-11-18)
- Directory: `./repos/cassandra/`
- Artifacts: org.apache.cassandra:cassandra-all:5.0.9
- First command: `cd . && bin/hunt-fetch repos/cassandra org.apache.cassandra:cassandra-all:5.0.9`
- JDK 17 (the default).

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources, drop what does not exist, and choose better targets if you find them (GUIDE §3a).

Avoid anything that initialises DatabaseDescriptor. org.apache.cassandra.utils.concurrent: Accumulator (add/snapshot/isEmpty/size; plain array slots published through a counter), OpOrder (start/close of Groups, newBarrier/issue/isAfter/markBlocking: an issued barrier separates groups started before and after it), WaitQueue (register/signal: no lost signal), IntrusiveStack, Ref / RefCounted (ref/tryRef/release; leak detector uses reference queues: may be heavy), ConcurrentBiMap, LockedDynamicList, WeightedQueue-free, Semaphore / CountDownLatch / Condition own implementations (async, non-blocking parts), LoadingMap; org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue (package-private; offer/poll/peek/drain/relaxedPeekLastAndOffer; lazySet-based MPSC), org.apache.cassandra.utils.memory.MemtablePool SubPool accounting-free, org.apache.cassandra.utils.ExpiringMemoizingSupplier, org.apache.cassandra.concurrent.SEPExecutor-free (threads).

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
