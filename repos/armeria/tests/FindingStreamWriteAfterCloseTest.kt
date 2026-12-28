// Armeria 1.43.1 — DefaultStreamMessage: tryWrite() checks isOpen() and only then adds the element to the queue.
// A close() on another thread in between puts its close event in the queue first: tryWrite() returns true
// ("scheduled for publication"), but the subscriber receives the close signal without the element.
import com.linecorp.armeria.common.stream.DefaultStreamMessage
import com.linecorp.armeria.common.stream.SubscriptionOption
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingStreamWriteAfterCloseTest {
    @Suppress("DEPRECATION")
    private val stream = DefaultStreamMessage<Int>()
    private val loop = ManualEventLoop()
    private val subscriber = RecordingSubscriber()

    @Operation fun write(v: Int): Boolean = stream.tryWrite(v)
    @Operation fun close(): Boolean = stream.tryClose(CloseCause())
    @Operation fun subscribe() = stream.subscribe(subscriber, loop, *arrayOf<SubscriptionOption>())
    @Operation fun runLoop(): String {
        loop.runAll()
        return subscriber.events.joinToString(",")
    }

    // One thread writes 1 while another closes the stream; a subscriber consumes the stream afterwards.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStreamWriteAfterCloseTest::write, 1) }
                    thread { actor(FindingStreamWriteAfterCloseTest::close) }
                }
                post {
                    actor(FindingStreamWriteAfterCloseTest::subscribe)
                    actor(FindingStreamWriteAfterCloseTest::runLoop)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
