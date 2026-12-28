# Brief: bumptech/glide (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/glide/`. Work only inside that directory.

## Your repository
- GitHub: bumptech/glide — rank 37 of the run, 34988 stars on 2026-12-12, primary language Java
- Description: An image loading and caching library for Android focused on smooth scrolling
- Default branch `master`, pinned commit `18cc84c71c338573c194d990c49d511ebc0d0d94`
- Directory: `./repos/glide/`
- Where the code is: com.github.bumptech.glide:glide (AAR), com.github.bumptech.glide:disklrucache (jar) — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

com.bumptech.glide.load.engine.cache.DiskCacheWriteLocker (per-key ReentrantLock with pooled entries), com.bumptech.glide.disklrucache.DiskLruCache (pure Java), com.bumptech.glide.util.LruCache, com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool, ActiveResources, com.bumptech.glide.request.RequestFutureTarget (synchronized wait/notify future).
