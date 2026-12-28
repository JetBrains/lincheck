# Brief: keycloak/keycloak (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/keycloak/`. Work only inside that directory.

## Your repository
- GitHub: keycloak/keycloak — rank 29 of the run, 38345 stars on 2026-12-12, primary language Java
- Description: Open Source Identity and Access Management For Modern Applications and Services
- Default branch `main`, pinned commit `8e7f0ca5fe7ff65e724d0ac5ce2cd1a0d2ecefdc`
- Directory: `./repos/keycloak/`
- Where the code is: org.keycloak:keycloak-common, keycloak-core, keycloak-services, keycloak-model-infinispan — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

org.keycloak.common.util.ConcurrentMultivaluedHashMap, org.keycloak.common.util.Time (static offset), public key caches with futures (org.keycloak.keys.infinispan.InfinispanPublicKeyStorageProvider, org.keycloak.keys.PublicKeyStorageUtils), org.keycloak.services.scheduled, org.keycloak.models.cache.infinispan revisions/locks, org.keycloak.utils.LockObjectsForModification.
