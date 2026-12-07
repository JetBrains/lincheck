# trace-recorder-samples

A small Gradle project the Trace Recorder agent is tested against:
Kotlin and Java tests under `src/test`, plus the `test-kover` subproject, whose tests run under the Kover plugin.
`integration-test/trace-recorder`'s `Samples*TraceRecorderIntegrationTest` record these tests with the agent
and compare the traces against the goldens under
`integration-test/trace-recorder/src/main/resources/integrationTestData/trace-recorder-samples*`.
Other Trace Recorder test suites open this project in an IDE and assert on the traces of its tests too,
so prefer adding tests over changing the existing ones.

Like the other projects here it ships no Gradle wrapper and builds with the Gradle installation running the
enclosing build, so the whole-application-mode goldens, which record Gradle's own test-worker threads too,
follow lincheck's Gradle version.
The Kotlin version in `build.gradle.kts` is kept equal to lincheck's `kotlinVersion`:
the goldens depend on the compiler's bytecode.
