# Brief: lysine-dev/okhttp (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/okhttp/`. Work only inside that directory.

## Your repository
- GitHub: lysine-dev/okhttp — rank 20 of the run, 47134 stars on 2026-12-12, primary language Kotlin
- Description: A meticulous HTTP client for the JVM, Android, and GraalVM.
- Default branch `main`, pinned commit `86886b5856552ad9f2a1276521b39ca8d767da8a`
- Directory: `./repos/okhttp/`
- Where the code is: com.squareup.okhttp3:okhttp-jvm (5.x) or okhttp — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

okhttp3.internal.concurrent.TaskRunner / TaskQueue (lock + condition; schedule/cancel/idle), okhttp3.internal.connection.RealConnectionPool (connection reuse, cleanup), okhttp3.Dispatcher (ready/running deques, maxRequests, idle callback), okhttp3.internal.connection.RealCall (executed flag, cancel), okhttp3.internal.cache.DiskLruCache (use okio's FakeFileSystem from com.squareup.okio:okio-fakefilesystem), okhttp3.internal.http2 flow-control windows. Okio was tested in run 2.
