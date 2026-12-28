// Armeria 1.43.1 — DefaultStreamMessage: the variant of FindingStreamWriteAfterCloseTest with a successful close.
// tryClose() puts the shared SUCCESSFUL_CLOSE event into the queue; a tryWrite() that passed its isOpen() check
// before the close adds its element behind that event. The subscriber gets onComplete(), "to signal that the
// Subscriber has consumed the stream completely", without the element that tryWrite() accepted.
// SUCCESSFUL_CLOSE is a static singleton (addendum B3), so only the `classic` method is meant to be run.
import com.linecorp.armeria.common.stream.DefaultStreamMessage
import com.linecorp.armeria.common.stream.SubscriptionOption
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStreamWriteAfterCompleteTest {
    @Suppress("DEPRECATION")
    private val stream = DefaultStreamMessage<Int>()
    private val loop = ManualEventLoop()
    private val subscriber = RecordingSubscriber()

    @Operation fun write(v: Int): Boolean = stream.tryWrite(v)
    @Operation fun close(): Boolean = stream.tryClose()
    @Operation fun subscribe() = stream.subscribe(subscriber, loop, *arrayOf<SubscriptionOption>())
    @Operation fun runLoop(): String {
        loop.runAll()
        return subscriber.events.joinToString(",")
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStreamWriteAfterCompleteTest::write, 1) }
                    thread { actor(FindingStreamWriteAfterCompleteTest::close) }
                }
                post {
                    actor(FindingStreamWriteAfterCompleteTest::subscribe)
                    actor(FindingStreamWriteAfterCompleteTest::runLoop)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
