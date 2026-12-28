# Brief: apache/lucene (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/lucene/`. Work only inside that directory.

## Your repository
- GitHub: apache/lucene (3622 stars on 2026-12-08)
- Directory: `./repos/lucene/`
- Artifacts: org.apache.lucene:lucene-core:10.6.1
- First command: `cd . && HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 bin/hunt-fetch repos/lucene org.apache.lucene:lucene-core:10.6.1`
- JDK 21 — prefix every script call with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

Needs JDK 21. org.apache.lucene.util.SetOnce (set once, get), org.apache.lucene.index.ConcurrentApproximatePriorityQueue (per-slot locks: add/poll), org.apache.lucene.search.LRUQueryCache (lock + tryLock on reads; documented best-effort?), org.apache.lucene.util.hnsw.OnHeapHnswGraph with concurrent insertion (HnswConcurrentMergeBuilder / HnswLock), org.apache.lucene.index.IndexReader refcounting (tryIncRef/decRef on a reader over a ByteBuffersDirectory index), search.ReferenceManager / SearcherManager (acquire/release vs maybeRefresh).
