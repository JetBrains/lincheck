# Brief: spring-projects/spring-boot (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/spring-boot/`. Work only inside that directory.

## Your repository
- GitHub: spring-projects/spring-boot — rank 3 of the run, 81902 stars on 2026-12-12, primary language Java
- Description: Spring Boot helps you to create Spring-powered, production-grade applications and services with absolute minimum fuss.
- Default branch `main`, pinned commit `1e2393bdd5d150bbc9b8defdcc8385f798785c3c`
- Directory: `./repos/spring-boot/`
- Where the code is: org.springframework.boot:spring-boot, spring-boot-loader, spring-boot-actuator — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup (bounded buffer of steps), org.springframework.boot.logging.DeferredLog / DeferredLogs, org.springframework.boot.context.properties.source.SoftReferenceConfigurationPropertyCache, spring-boot-loader jar caches (org.springframework.boot.loader.net.protocol.jar.UrlJarFiles / Cache, UrlNestedJarFile), actuator in-memory repositories (InMemoryHttpExchangeRepository, InMemoryAuditEventRepository: synchronized ring buffers), org.springframework.boot.web.server.GracefulShutdown. Spring Framework itself was tested in the first run (repos/spring): do not repeat it.
