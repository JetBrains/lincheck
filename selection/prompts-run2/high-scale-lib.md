# Brief: stephenc/high-scale-lib (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/high-scale-lib/`. Work only inside that directory.

## Your repository
- GitHub: stephenc/high-scale-lib (165 stars on 2026-12-08)
- Directory: `./repos/high-scale-lib/`
- Artifacts: com.github.stephenc.high-scale-lib:high-scale-lib:1.1.4
- First command: `cd . && bin/hunt-fetch repos/high-scale-lib com.github.stephenc.high-scale-lib:high-scale-lib:1.1.4`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

org.cliffc.high_scale_lib (Cliff Click's original): NonBlockingHashMap (put/get/remove/putIfAbsent/replace, resize with a cooperative copy), NonBlockingHashMapLong, NonBlockingIdentityHashMap, NonBlockingSetInt, ConcurrentAutoTable / Counter (add/get; estimate_get is approximate). JCTools carries a maintained fork with later fixes: a difference in behaviour is a candidate (and an upstream check against JCTools' history is welcome). Unsafe-based.
