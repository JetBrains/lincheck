// aws-sdk-java-v2 utils 2.60.1 — SimplePublisher: subscribe() || send(2); the subscriber requests 1 from onSubscribe,
// so it must receive 2. Under jmm only, the element stays in the queue: the thread holding `processingQueue` reads the
// plain field `subscriber` (SimplePublisher.java:338) first as the new subscriber and, after its own volatile
// `processingQueue.set(false)` (line 251) and the volatile reads of the queue's peek (line 256), as null again, while
// both processEventQueue calls of subscribe() lose the CAS (line 240) to it.
// The second read goes back in time on one location across volatile accesses: see RESULT.md, F3, and herd/.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.async.SimplePublisher

class FindingSimplePublisherLostDeliveryTest {
    private val publisher = SimplePublisher<Int>()
    private val subscriber = Recorder(initialRequest = 1)

    @Operation fun subscribe() = publisher.subscribe(subscriber)
    @Operation fun send(v: Int) {
        publisher.send(v)
    }

    /** What the subscriber has received. */
    @Operation fun received(): String = subscriber.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSimplePublisherLostDeliveryTest::subscribe) }
                    thread { actor(FindingSimplePublisherLostDeliveryTest::send, 2) }
                }
                post { actor(FindingSimplePublisherLostDeliveryTest::received) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AwsWarmUp.ensure() }
    }
}
