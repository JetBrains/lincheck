# Brief: qos-ch/logback (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/logback/`. Work only inside that directory.

## Your repository
- GitHub: qos-ch/logback (3243 stars on 2026-12-08)
- Directory: `./repos/logback/`
- Artifacts: ch.qos.logback:logback-core:1.6.8 ch.qos.logback:logback-classic:1.6.8
- First command: `cd . && bin/hunt-fetch repos/logback ch.qos.logback:logback-core:1.6.8 ch.qos.logback:logback-classic:1.6.8`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

ch.qos.logback.core.util.COWArrayList (copy-on-write list with a cached array: add/remove/asTypedArray), ch.qos.logback.core.spi.AppenderAttachableImpl, ch.qos.logback.core.util.CachingDateFormatter (an AtomicReference cache), ch.qos.logback.classic.Logger (child creation and effective level propagation: setLevel vs getLogger(child) vs isDebugEnabled), LoggerContext.getLogger (synchronized creation, cache map), ch.qos.logback.core.AsyncAppenderBase starts a worker thread (skip).
