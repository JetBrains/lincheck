# Brief: apache/commons-lang (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/commons-lang/`. Work only inside that directory.

## Your repository
- GitHub: apache/commons-lang (3019 stars on 2026-12-08)
- Directory: `./repos/commons-lang/`
- Artifacts: org.apache.commons:commons-lang3:3.22.0
- First command: `cd . && bin/hunt-fetch repos/commons-lang org.apache.commons:commons-lang3:3.22.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.apache.commons.lang3.concurrent: AtomicSafeInitializer (the object is created only once), AtomicInitializer (documented: may be created several times), LazyInitializer (double-checked locking), Memoizer (ConcurrentHashMap of futures; recalculate flag), EventCountCircuitBreaker and ThresholdCircuitBreaker (incrementAndCheckState/checkState/open/close; time from System.nanoTime: look for an overridable clock), BackgroundInitializer (use a direct executor), TimedSemaphore (scheduler: skip), locks.LockingVisitors (StampedLock: jmm is a false positive on JDK 17, see GUIDE-ADDENDUM B1.5).
