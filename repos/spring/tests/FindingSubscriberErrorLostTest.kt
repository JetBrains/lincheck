// spring-core 7.0.10 — SubscriberInputStream: the publisher signals onError while the reader is in read().
// The reader must get an error; it must not see a clean end of stream.
// (Any exception thrown by read() counts as "an error was signalled" here; the stricter question, whether
// it is the publisher's exception, is FindingSubscriberErrorGarbledTest.)
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSubscriberErrorLostTest {
    private val stream = StreamHarness()

    @Operation(nonParallelGroup = "publisher") fun onError() = stream.onError()
    @Operation(nonParallelGroup = "reader") fun read(): Int = stream.readAnyError()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = SubscriberInputStreamSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingSubscriberErrorLostTest::onError) }
                    thread { actor(FindingSubscriberErrorLostTest::read) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { StreamHarness.warmUp() } }
}
