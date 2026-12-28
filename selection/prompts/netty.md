# Brief: netty/netty

You are one agent of a bug hunt that tests the concurrent data structures of 40 open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md` completely before doing anything else. It defines the rules, the tools,
   how to write tests, how to triage failures, and the exact format of the deliverable.
2. Look at the reference example `./repos/jctools/` (RESULT.md, tests/, jcstress/).
3. Do the work for your repository and write `./repos/netty/RESULT.md`.

## Your repository
- GitHub: netty/netty (35067 stars on 2026-11-18)
- Directory: `./repos/netty/`
- Artifacts: io.netty:netty-common:4.2.21.Final io.netty:netty-buffer:4.2.21.Final
- First command: `cd . && bin/hunt-fetch repos/netty io.netty:netty-common:4.2.21.Final io.netty:netty-buffer:4.2.21.Final`
- JDK 17 (the default).

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources, drop what does not exist, and choose better targets if you find them (GUIDE §3a).

io.netty.util.Recycler (get/recycle of handles across threads; state via field updater with lazySet in the unguarded path), io.netty.util.internal: PlatformDependent.newMpscQueue / newFixedMpscQueue / newSpscQueue (shaded JCTools: the reference repo already covers the algorithms; one test that the shaded copy behaves the same is enough), MpscIntQueue (new in 4.2: offer/poll/drain/fill), ReferenceCountUpdater via AbstractReferenceCounted (retain/release/refCnt), io.netty.util.concurrent.DefaultPromise (trySuccess/tryFailure/isDone/getNow/cancel, addListener with ImmediateEventExecutor), io.netty.util.DefaultAttributeMap (attr/hasAttr, getAndSet/compareAndSet/remove), io.netty.util.internal.ConcurrentSet-free, io.netty.util.HashedWheelTimer (thread: skip), io.netty.buffer.AbstractReferenceCountedByteBuf refCnt via UnpooledByteBufAllocator heap bufs.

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
