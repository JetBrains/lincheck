# Brief: apache/bookkeeper (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/bookkeeper/`. Work only inside that directory.

## Your repository
- GitHub: apache/bookkeeper (2022 stars on 2026-12-08)
- Directory: `./repos/bookkeeper/`
- Artifacts: org.apache.bookkeeper:bookkeeper-common:4.18.2
- First command: `cd . && bin/hunt-fetch repos/bookkeeper org.apache.bookkeeper:bookkeeper-common:4.18.2`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.apache.bookkeeper.common.collections: GrowableMpScArrayConsumerBlockingQueue (multi-producer, single consumer; plain fields + lazySet; non-blocking offer/poll/peek/size), BatchedArrayBlockingQueue (offer/poll/drainTo), BlockingMpscQueue, RecyclableArrayList; bookkeeper-server's util.collections ConcurrentLongHashMap / ConcurrentOpenHashMap use StampedLock optimistic reads (jmm is a false positive on JDK 17: use sc/classic) and are the family of Pulsar's maps (first run: Pulsar F17, F60, F61).
