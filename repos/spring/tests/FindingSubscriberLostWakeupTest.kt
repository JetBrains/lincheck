// spring-core 7.0.10 — SubscriberInputStream: one buffer, then completion; the reader reads twice.
// The second read() has to return the end of the stream: the reader, parked a second time, must be woken
// by onComplete.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSubscriberLostWakeupTest {
    private val stream = StreamHarness()

    @Operation(nonParallelGroup = "publisher") fun onNext(b: Int) = stream.onNext(b)
    @Operation(nonParallelGroup = "publisher") fun onComplete() = stream.onComplete()
    @Operation(nonParallelGroup = "reader") fun read(): Int = stream.read()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = SubscriberInputStreamSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(FindingSubscriberLostWakeupTest::onNext, 1); actor(FindingSubscriberLostWakeupTest::onComplete) }
                    thread { actor(FindingSubscriberLostWakeupTest::read); actor(FindingSubscriberLostWakeupTest::read) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { StreamHarness.warmUp() } }
}
