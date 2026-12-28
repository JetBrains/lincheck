# Brief: google/ExoPlayer (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/exoplayer/`. Work only inside that directory.

## Your repository
- GitHub: google/ExoPlayer — rank 96 of the run, 21928 stars on 2026-12-12, primary language Java
- Description: This project is deprecated and stale. The latest ExoPlayer code is available in https://github.com/androidx/media
- Default branch `release-v2`, pinned commit `dd430f7053a1a3958deea3ead6a0565150c06bfc`
- Directory: `./repos/exoplayer/`
- Where the code is: com.google.android.exoplayer:exoplayer-core, exoplayer-common (AAR) — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

com.google.android.exoplayer2.util.ConditionVariable (block/open/close with a Clock), com.google.android.exoplayer2.decoder.SimpleDecoder (lock + wait/notify with a decode thread), com.google.android.exoplayer2.upstream.DefaultAllocator (synchronized), TimedValueQueue, upstream.cache.SimpleCache (span locks). The project moved to androidx/media; test the last ExoPlayer release.
