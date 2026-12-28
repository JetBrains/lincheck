# Brief: alibaba/spring-cloud-alibaba (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/spring-cloud-alibaba/`. Work only inside that directory.

## Your repository
- GitHub: alibaba/spring-cloud-alibaba — rank 62 of the run, 29150 stars on 2026-12-12, primary language Java
- Description: Spring Cloud Alibaba provides a one-stop solution for application development for the distributed solutions of Alibaba middleware.
- Default branch `2025.1.x`, pinned commit `9bb0335d7f9109d7ab2394d269c0e69b156298e7`
- Directory: `./repos/spring-cloud-alibaba/`
- Where the code is: com.alibaba.cloud:spring-cloud-starter-alibaba-nacos-config, -nacos-discovery — check the newest release; fall back to upstream sources for unpublished modules
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

com.alibaba.cloud.nacos.refresh.NacosRefreshHistory (bounded history list), NacosContextRefresher (listener map, refresh counter), com.alibaba.cloud.nacos.discovery.NacosWatch (running flag, index), Sentinel adapters. Nacos and Sentinel themselves are separate repositories.
