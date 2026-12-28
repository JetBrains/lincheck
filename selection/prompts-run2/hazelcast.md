# Brief: hazelcast/hazelcast (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/hazelcast/`. Work only inside that directory.

## Your repository
- GitHub: hazelcast/hazelcast (6641 stars on 2026-12-08)
- Directory: `./repos/hazelcast/`
- Artifacts: com.hazelcast:hazelcast:5.7.0
- First command: `cd . && bin/hunt-fetch repos/hazelcast com.hazelcast:hazelcast:5.7.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.hazelcast.internal.util.concurrent: MPSCQueue (single consumer; offer/poll, blocked-consumer wakeup via a putStack + takeStack), ManyToOneConcurrentArrayQueue / OneToOneConcurrentArrayQueue (Agrona copies: compare with the first run's agrona findings F13), ConcurrentConveyor (drainers, submitter/drainer roles), com.hazelcast.internal.util.counters.SwCounter (single writer, lazySet / putOrdered) and MwCounter; com.hazelcast.internal.util.ConcurrentReferenceHashMap; com.hazelcast.spi.impl.AbstractInvocationFuture (state CAS + waiter stack: complete/whenComplete/getNow). The first run's GUIDE-ADDENDUM mentions SbRfiReleaseVolatile litmus files from a partial hazelcast scout: they are not published; start fresh.
