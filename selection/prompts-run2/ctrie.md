# Brief: romix/java-concurrent-hash-trie-map (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/ctrie/`. Work only inside that directory.

## Your repository
- GitHub: romix/java-concurrent-hash-trie-map (155 stars on 2026-12-08)
- Directory: `./repos/ctrie/`
- Artifacts: com.github.romix:java-concurrent-hash-trie-map:0.2.23
- First command: `cd . && bin/hunt-fetch repos/ctrie com.github.romix:java-concurrent-hash-trie-map:0.2.23`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.romix.scala.collection.concurrent.TrieMap (a Java port of Scala's Ctrie: put/get/remove/putIfAbsent/replace/snapshot/readOnlySnapshot/size; INode with GCAS and RDCSS on field updaters). The first run tested Scala's own TrieMap (no finding): differences of the port are the target.
