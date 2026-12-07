# AGENTS.md — Lincheck

Guidance for AI coding agents working in the Lincheck repository.
Follows the [agents.md](https://agents.md/) convention; `CLAUDE.md` just imports this file.

## Submodules

| Module | Purpose |
|---|---|
| [`bootstrap/`](bootstrap/) | Java classes loaded into `sun.nio.ch.lincheck` so they're visible from any classloader. JDK 8-compatible. |
| [`jvm-agent-wrapper/`](jvm-agent-wrapper/) | Dependency-free Java 8 wrapper that loads nested agent payloads through an isolated classloader. |
| [`common/`](common/) | ASM helpers, `LoggingLevel`, shared utilities. |
| [`trace/`](trace/) | Binary trace format + reader/writer (eager + lazy). |
| [`tracing-agent/`](tracing-agent/) | Runtime tracing engine shared by the agents: `premain`/`agentmain` scaffolding, tracing sessions, event tracking ([AGENTS.md](tracing-agent/AGENTS.md)). |
| [`jvm-agent/`](jvm-agent/) | Bytecode-instrumentation machinery: class-file transformer + ASM method transformers. |
| [`lincheck/`](lincheck/) | Lincheck framework: `LinChecker`, strategies, runners, verifiers. |
| [`trace-recorder/`](trace-recorder/) | JVM agent that records execution traces (stream or dump). |
| [`live-debugger/`](live-debugger/) | JVM agent for dynamic, non-suspending breakpoints ([AGENTS.md](live-debugger/AGENTS.md)). |
| [`integration-test/`](integration-test/) | `lincheck/` (JCTools etc.), `trace-recorder/` (real-world project recordings), `live-debugger/` (end-to-end coverage). |

## Build

```bash
./gradlew build                                 # full build + tests
./gradlew test                                  # unit tests
./gradlew testIsolated                          # tests that need a fresh JVM each
./gradlew test --tests "<FQN>"                  # targeted
./gradlew :<submodule>:test                     # one submodule
./gradlew test -PjdkToolchainVersion=21         # JDK 8/11/17/21; default 17
./gradlew test -PoverwriteRepresentationTestsOutput=true  # refresh baselines; diff before commit
./gradlew test -Plincheck.logLevel=DEBUG        # debug logging
```

`check` aggregates `test` + `testIsolated`.

### Integration tests

```bash
./gradlew :integration-test:lincheck:integrationTest

./gradlew :integration-test:trace-recorder:traceRecorderIntegrationTest
./gradlew :integration-test:trace-recorder:traceRecorderIntegrationTest \
  -PintegrationTestSuite=kotlinCompiler|ktor|ij|all
```

`traceRecorderIntegrationTest` downloads the target external projects via `traceAgentIntegrationTestsPrerequisites`
(so does `liveDebuggerIntegrationTest`): GitHub source archives of the repositories pinned in
[`integration-test/github-projects.properties`](integration-test/github-projects.properties), the pins' only home.
Set `LINCHECK_TEST_PROJECT_ARCHIVES` to a directory holding `<name>-<sha>.zip` files to reuse pre-fetched archives
instead of downloading (the download tasks are skipped, the log says `Reusing pre-fetched archive …`);
an archive missing from it is downloaded as usual.

The projects under [`integration-test/test-projects/`](integration-test/test-projects/) are checked in
and copied to `build/integrationTestProjects/<name>` by the same test tasks;
`trace-recorder-samples` there is a full Gradle project of sample programs
(see its [`README.md`](integration-test/test-projects/trace-recorder-samples/README.md)).

The tests drive each target project through the Gradle Tooling API.
The external projects build with their own wrapper's Gradle;
the wrapper-less projects under `test-projects/` build with
the Gradle installation running the enclosing build, which the test tasks pass in as `lincheck.hostGradleHome`,
so no Gradle distribution is downloaded at test time (and the test JVM must satisfy that Gradle's JVM floor).

## Testing

- `test` is single-fork (`maxParallelForks = 1`, 6 GB heap) — concurrency tests need JVM isolation.
  Don't run after every edit; prefer compile-check + targeted `--tests`.
- **Model-checker behavior** must be validated with end-to-end litmus tests.
  Do not use unit tests over synthetic event graphs to test that behavior.
  Reuse existing litmus tests for refactorings; add a new litmus test only when necessary and non-trivial.
  Every `litmusTest` run prints one `LITMUS_OUTCOMES test=<Class.method> ... set=[...]` line
  with the complete explored outcome set, also when the verifier checks only a subset of it or fails;
  read it from the test's stdout (`<system-out>` in `build/test-results/test/*.xml`).
- **Representation tests** compare execution traces against baselines in `src/.../resources/`.
  Refresh with `-PoverwriteRepresentationTestsOutput=true` and diff before committing.
  **Always add a representation test** illustrating new behaviour when you change the managed strategy,
  transformation pipeline, or trace output.

## Conventions

- Kotlin, 4-space indentation. `kotlin.code.style=official`.
- `allWarningsAsErrors = true` — warnings fail the build.
- **Packages**: main `org.jetbrains.lincheck.*`;
  tests `org.jetbrains.kotlinx.lincheck_test.*` (note underscore);
  bootstrap classes **must** live in `sun.nio.ch.lincheck`.
- **Test-class naming**: `*Test.kt` (regular), `*IsolatedTest*.kt` (picked up by `testIsolated`),
  `AbstractTraceIntegrationTest` for trace integ tests.
- **Conditional sources**: `src/jvm/test-jdk8/` and `src/jvm/test-jdk11/` only compile under the matching toolchain.
- Bootstrap is JDK-8 source/target; everything else uses the toolchain (default 17, `-PjdkToolchainVersion=<v>`).

## Don't

- Don't bake machine-specific paths or env assumptions into tests.
