# Brief: greenrobot/EventBus (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/eventbus/`. Work only inside that directory.

## Your repository
- GitHub: greenrobot/EventBus — rank 81 of the run, 24664 stars on 2026-12-12, primary language Java
- Description: Event bus for Android and Java that simplifies communication between Activities, Fragments, Threads, Services, etc. Less code, better qualit
- Default branch `master`, pinned commit `0194926b3bcf70cc0d7bfd3c5da16708dd5ab876`
- Directory: `./repos/eventbus/`
- Where the code is: org.greenrobot:eventbus-java — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

org.greenrobot.eventbus.EventBus (register/unregister/post/postSticky/removeStickyEvent), PendingPostQueue (synchronized, wait/notify poll), BackgroundPoster (executorRunning flag + queue), AsyncPoster, PendingPost pool (static: beware addendum B3), SubscriberMethodFinder caches. Build instances with EventBus.builder() and a direct executor; avoid getDefault().
