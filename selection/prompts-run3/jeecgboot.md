# Brief: jeecgboot/JeecgBoot (third run)

You are one agent of the third run of a bug hunt that tests the concurrent primitives of the 100 most popular JVM
repositories on GitHub with Lincheck (the classic model checker, and the experimental one under sequential
consistency and under the relaxed Java memory model).

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md`, `./GUIDE-RUN2.md` and
   `./GUIDE-RUN3.md` completely before doing anything else. `GUIDE-RUN3.md` wins where they differ.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), a second-run
   result such as `./repos/hazelcast/` or `./repos/xodus/`, and an explanation with its state story:
   `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Find the concurrent primitives of your repository, test the most valuable ones, and write the deliverables of
   `GUIDE-RUN3.md` §4 into `./repos/jeecgboot/`. Work only inside that directory.

## Your repository
- GitHub: jeecgboot/JeecgBoot — rank 17 of the run, 48783 stars on 2026-12-12, primary language Java
- Description: 一款免费开源的 AI 低代码平台，也是 AI 时代构建复杂业务系统的开源基座！权限、多租户、工作流、报表、大屏、AI 知识库等通用能力开箱即用，AI 只需生成业务差异部分。AI Skills 一句话生成完整系统——建表、前后端代码、菜单权限、BPM 流程、表单、报表、大屏全自动。
- Default branch `main`, pinned commit `909c80430912d03b9ebd090b64919a3e187cf183`
- Directory: `./repos/jeecgboot/`
- Where the code is: not published as a library: upstream sources at the pinned commit (`GUIDE-RUN3.md` §3)
- JDK 17 (the default); switch to JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` before every script
  call) only if the class files need it, and record it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the sources
before writing a test, and do your own survey (`GUIDE-RUN3.md` §2) — the hints may miss the best candidates.

Spring Boot low-code platform; look for own caches, id generators, rate limiters, locks in jeecg-boot-base-core.
