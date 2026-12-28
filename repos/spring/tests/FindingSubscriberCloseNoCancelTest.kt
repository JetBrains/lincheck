// spring-core 7.0.10 — SubscriberInputStream: close() from another thread while the reader is in read().
// "If the InputStream is closed, the Flow.Subscription is cancelled": after both calls have returned,
// the subscription has to be cancelled.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSubscriberCloseNoCancelTest {
    private val stream = StreamHarness()

    @Operation(nonParallelGroup = "reader") fun read(): Int = stream.read()
    @Operation fun close() = stream.close()
    @Operation fun cancelled(): Boolean = stream.cancelled()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = SubscriberInputStreamSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingSubscriberCloseNoCancelTest::read) }
                    thread { actor(FindingSubscriberCloseNoCancelTest::close) }
                }
                post { actor(FindingSubscriberCloseNoCancelTest::cancelled) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { StreamHarness.warmUp() } }
}
