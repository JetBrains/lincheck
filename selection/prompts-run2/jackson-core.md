# Brief: FasterXML/jackson-core (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/jackson-core/`. Work only inside that directory.

## Your repository
- GitHub: FasterXML/jackson-core (2378 stars on 2026-12-08)
- Directory: `./repos/jackson-core/`
- Artifacts: com.fasterxml.jackson.core:jackson-core:2.23.0
- First command: `cd . && bin/hunt-fetch repos/jackson-core com.fasterxml.jackson.core:jackson-core:2.23.0`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.fasterxml.jackson.core.util.JsonRecyclerPools / RecyclerPool: LockFreePoolBase (a lock-free stack of nodes: acquirePooled/releasePooled), ConcurrentDequePoolBase, BoundedPoolBase; BufferRecycler (AtomicReferenceArray slots: allocByteBuffer/releaseByteBuffer); com.fasterxml.jackson.core.sym.ByteQuadsCanonicalizer / CharsToNameCanonicalizer (a root table shared by parsers: makeChild + release merges child tables back through an AtomicReference).
