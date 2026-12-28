// spring-core 7.0.10 — SubscriberInputStream: the publisher signals onError while the reader is in read().
// The reader must get the publisher's error — the very exception that was signalled.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSubscriberErrorGarbledTest {
    private val stream = StreamHarness()

    @Operation(nonParallelGroup = "publisher") fun onError() = stream.onError()
    @Operation(nonParallelGroup = "reader") fun read(): Int = stream.read()   // any other exception fails the test

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = SubscriberInputStreamSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingSubscriberErrorGarbledTest::onError) }
                    thread { actor(FindingSubscriberErrorGarbledTest::read) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { StreamHarness.warmUp() } }
}
