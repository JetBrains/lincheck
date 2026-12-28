# Brief: npgall/concurrent-trees (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/concurrent-trees/`. Work only inside that directory.

## Your repository
- GitHub: npgall/concurrent-trees (517 stars on 2026-12-08)
- Directory: `./repos/concurrent-trees/`
- Artifacts: com.googlecode.concurrent-trees:concurrent-trees:2.6.1
- First command: `cd . && bin/hunt-fetch repos/concurrent-trees com.googlecode.concurrent-trees:concurrent-trees:2.6.1`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

com.googlecode.concurrenttrees.radix.ConcurrentRadixTree (writes under a lock, lock-free reads of nodes published with volatile writes: put/putIfAbsent/getValueForExactKey/remove/getKeysStartingWith/size), radixinverted.ConcurrentInvertedRadixTree, suffix.ConcurrentSuffixTree; read the class Javadoc for what readers are promised while a write is in progress.
