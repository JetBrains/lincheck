# Brief: undertow-io/undertow (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/undertow/`. Work only inside that directory.

## Your repository
- GitHub: undertow-io/undertow (3760 stars on 2026-12-08)
- Directory: `./repos/undertow/`
- Artifacts: io.undertow:undertow-core:2.4.4.Final
- First command: `cd . && bin/hunt-fetch repos/undertow io.undertow:undertow-core:2.4.4.Final`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.undertow.util: FastConcurrentDirectDeque / PortableConcurrentDirectDeque (copies of the JSR166 ConcurrentLinkedDeque with offerFirstAndReturnToken/removeToken), ConcurrentDirectDeque factory; io.undertow.server.handlers.cache.LRUCache (access queue on a direct deque + ConcurrentHashMap), io.undertow.server.handlers.RequestLimit (state via a field updater + a queue of waiting exchanges: needs exchanges; maybe skip), io.undertow.util.SubstringMap (copy-on-write?).
