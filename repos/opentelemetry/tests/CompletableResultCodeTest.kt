// OpenTelemetry Java SDK 1.68.0 (opentelemetry-sdk-common) — CompletableResultCode: succeed/fail race,
// whenComplete registration racing completion ("Actions are guaranteed to be called only once"), and ofAll
// ("completes after all the provided CompletableResultCodes complete. If any of the results fail, the result will
// be failed"). Completion actions run outside the lock (CompletableResultCode.java:149-153), so states and call
// counts are only observed in the post part.
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.metrics.internal.state.StorageFixture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** A completion action that counts its runs; a named class, not a lambda (addendum B3). */
class CountCalls(private val calls: AtomicInteger) : Runnable {
    override fun run() {
        calls.incrementAndGet()
    }
}

class CompletableResultCodeTest {
    init { StorageFixture.warmUp() }

    private val c1 = CompletableResultCode()
    private val c2 = CompletableResultCode()
    private val both = java.util.ArrayList<CompletableResultCode>().apply { add(c1); add(c2) }
    private val calls = AtomicInteger()
    @Volatile private var all: CompletableResultCode? = null

    @Operation fun succeed1() { c1.succeed() }
    @Operation fun fail1() { c1.fail() }
    @Operation fun succeed2() { c2.succeed() }
    @Operation fun fail2() { c2.fail() }
    @Operation fun listen1() { c1.whenComplete(CountCalls(calls)) }
    @Operation(nonParallelGroup = "combine") fun combine() { all = CompletableResultCode.ofAll(both) }
    @Operation fun state1(): String = state(c1)
    @Operation fun stateAll(): String { val a = all; return if (a == null) "none" else state(a) }
    @Operation fun calls(): Int = calls.get()

    private fun state(c: CompletableResultCode): String =
        if (!c.isDone) "pending" else if (c.isSuccess) "success" else "failure"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            // C1. Two registrations race a succeed and a later fail.
            addCustomScenario {
                parallel {
                    thread { actor(CompletableResultCodeTest::listen1); actor(CompletableResultCodeTest::listen1) }
                    thread { actor(CompletableResultCodeTest::succeed1); actor(CompletableResultCodeTest::fail1) }
                }
                post { actor(CompletableResultCodeTest::calls); actor(CompletableResultCodeTest::state1) }
            }
            // C2. ofAll registers its actions while the two codes complete, one of them with a failure.
            addCustomScenario {
                parallel {
                    thread { actor(CompletableResultCodeTest::succeed1); actor(CompletableResultCodeTest::fail2) }
                    thread { actor(CompletableResultCodeTest::combine) }
                }
                post { actor(CompletableResultCodeTest::stateAll); actor(CompletableResultCodeTest::state1) }
            }
            // C3. The two codes of an ofAll complete concurrently.
            addCustomScenario {
                initial { actor(CompletableResultCodeTest::combine) }
                parallel {
                    thread { actor(CompletableResultCodeTest::succeed1) }
                    thread { actor(CompletableResultCodeTest::succeed2) }
                }
                post { actor(CompletableResultCodeTest::stateAll) }
            }
            // C4. fail and succeed race, each followed by a registration.
            addCustomScenario {
                parallel {
                    thread { actor(CompletableResultCodeTest::fail1); actor(CompletableResultCodeTest::listen1) }
                    thread { actor(CompletableResultCodeTest::succeed1); actor(CompletableResultCodeTest::listen1) }
                }
                post { actor(CompletableResultCodeTest::calls); actor(CompletableResultCodeTest::state1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
