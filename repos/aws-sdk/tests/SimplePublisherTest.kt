// aws-sdk-java-v2 utils 2.60.1 — SimplePublisher: send/complete from any thread against subscribe/request/cancel.
// Class Javadoc: "Callers are expected to invoke a series of send(Object)s followed by a single complete() or
// error(Throwable)"; send: "This method may be invoked concurrently when the order of messages is not important."
// All work is done by whichever thread wins the `processingQueue` CAS; a thread that loses it relies on the winner's
// re-check after `processingQueue.set(false)` (SimplePublisher.java:240-257), so these scenarios aim at a lost
// delivery. The subscriber logs `subscribe` when onSubscribe is entered and requests 1 from it; the post part reads the
// log after both threads have finished, so asynchronous delivery by the other thread is fine.
// The first version also held the scenario subscribe() || send(2); it failed under jmm only and moved to
// FindingSimplePublisherLostDeliveryTest (logs of the first version in out/logs/first-version/).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.async.SimplePublisher

class SimplePublisherTest {
    private val publisher = SimplePublisher<Int>()
    private val subscriber = Recorder(initialRequest = 1)

    @Operation(nonParallelGroup = "subscriber") fun subscribe() = publisher.subscribe(subscriber)
    @Operation(nonParallelGroup = "subscriber") fun request(n: Long) = subscriber.request(n)
    @Operation(nonParallelGroup = "subscriber") fun cancel() = subscriber.cancel()
    @Operation fun send(v: Int) {
        publisher.send(v)
    }
    @Operation fun complete() {
        publisher.complete()
    }

    /** What the subscriber has received. */
    @Operation fun received(): String = subscriber.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // Demand arrives while another send holds the processing flag: 3 must still be delivered.
            addCustomScenario {
                initial {
                    actor(SimplePublisherTest::subscribe)
                    actor(SimplePublisherTest::send, 2)
                    actor(SimplePublisherTest::send, 3)
                }
                parallel {
                    thread { actor(SimplePublisherTest::request, 1L) }
                    thread { actor(SimplePublisherTest::send, 4) }
                }
                post { actor(SimplePublisherTest::received) }
            }
            // Completion against a send: 2 is delivered before onComplete or rejected, onComplete comes once.
            addCustomScenario {
                initial { actor(SimplePublisherTest::subscribe) }
                parallel {
                    thread { actor(SimplePublisherTest::complete) }
                    thread { actor(SimplePublisherTest::send, 2) }
                }
                post { actor(SimplePublisherTest::received) }
            }
            // Cancellation (high-priority queue) against a send: 2 is delivered or not, nothing else.
            addCustomScenario {
                initial { actor(SimplePublisherTest::subscribe) }
                parallel {
                    thread { actor(SimplePublisherTest::cancel) }
                    thread { actor(SimplePublisherTest::send, 2) }
                }
                post { actor(SimplePublisherTest::received) }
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
