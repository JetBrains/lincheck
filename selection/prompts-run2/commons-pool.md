# Brief: apache/commons-pool (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/commons-pool/`. Work only inside that directory.

## Your repository
- GitHub: apache/commons-pool (556 stars on 2026-12-08)
- Directory: `./repos/commons-pool/`
- Artifacts: org.apache.commons:commons-pool2:2.13.1
- First command: `cd . && bin/hunt-fetch repos/commons-pool org.apache.commons:commons-pool2:2.13.1`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.apache.commons.pool2.impl: GenericObjectPool (borrowObject with maxWait 0 / blockWhenExhausted false, returnObject, invalidateObject, addObject, getNumIdle/getNumActive with maxTotal: never more than maxTotal objects; createCount / makeObjectCount), GenericKeyedObjectPool (per-key ObjectDeque, numInterested, clear(key) vs borrow — races were fixed there before: check the changelog), LinkedBlockingDeque (own copy of the JSR166 deque; non-blocking methods), DefaultPooledObject (state transitions). Use a trivial BasePooledObjectFactory.
