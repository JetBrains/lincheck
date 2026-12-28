# Brief: apache/logging-log4j2 (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/log4j2/`. Work only inside that directory.

## Your repository
- GitHub: apache/logging-log4j2 (3643 stars on 2026-12-08)
- Directory: `./repos/log4j2/`
- Artifacts: org.apache.logging.log4j:log4j-core:2.26.1
- First command: `cd . && bin/hunt-fetch repos/log4j2 org.apache.logging.log4j:log4j-core:2.26.1`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.apache.logging.log4j.core.config.AppenderControlArraySet (copy-on-write array with CAS: add/remove/get), org.apache.logging.log4j.core.util.datetime.FixedDateFormat and pattern.DatePatternConverter (cached formatted time: racy caches by design? check the docs), org.apache.logging.log4j.core.filter.BurstFilter (token bucket on a DelayQueue: time-based), org.apache.logging.log4j.core.AbstractLifeCycle state, org.apache.logging.log4j.core.appender.AbstractManager (reference-counted registry: getManager/stop). Status logger and plugins load static state: create everything inside the test.
