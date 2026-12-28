# Brief: apache/ignite (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/ignite/`. Work only inside that directory.

## Your repository
- GitHub: apache/ignite (5094 stars on 2026-12-08)
- Directory: `./repos/ignite/`
- Artifacts: org.apache.ignite:ignite-core:2.18.0
- First command: `cd . && bin/hunt-fetch repos/ignite org.apache.ignite:ignite-core:2.18.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

Ignite 2.x (ignite-core 3.x is a different product). org.apache.ignite.internal.util: GridCircularBuffer (add with an atomic index into a plain array of items), GridSpinReadWriteLock, GridSpinBusyLock / GridBusyLock, GridAtomicLong (setIfGreater/setIfLess), GridBoundedConcurrentLinkedHashMap, GridConcurrentHashSet, StripedCompositeReadWriteLock, future.GridFutureAdapter (state CAS + listener chain: onDone/listen/isDone/result); org.jsr166.ConcurrentLinkedHashMap (Ignite's fork). Ignite needs --add-opens flags on JDK 17 (java.base/jdk.internal.misc, java.base/sun.nio.ch, java.base/java.nio, java.base/java.lang ...).
