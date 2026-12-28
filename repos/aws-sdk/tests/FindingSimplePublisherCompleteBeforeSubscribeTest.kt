// aws-sdk-java-v2 utils 2.60.1 — SimplePublisher: complete() racing with subscribe() calls onComplete on the
// subscriber before its onSubscribe has returned (or before it is called at all).
// subscribe() stores the subscriber (SimplePublisher.java:220) before it raises `onSubscribeInProgress` (line 221);
// a thread processing the queue in between finds a subscriber, no onSubscribe in progress, and a terminal entry,
// which needs no demand (lines 338-350), and calls subscriber.onComplete() (line 297).
// The subscriber logs `subscribe` when onSubscribe returns, so every order of the two operations gives
// `subscribe,complete`; `complete,subscribe` means onComplete came first.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.async.SimplePublisher

class FindingSimplePublisherCompleteBeforeSubscribeTest {
    private val publisher = SimplePublisher<Int>()
    private val subscriber = Recorder(initialRequest = 1, subscribeLoggedOnReturn = true)

    @Operation fun subscribe() = publisher.subscribe(subscriber)
    @Operation fun complete() {
        publisher.complete()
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
                    thread { actor(FindingSimplePublisherCompleteBeforeSubscribeTest::subscribe) }
                    thread { actor(FindingSimplePublisherCompleteBeforeSubscribeTest::complete) }
                }
                post { actor(FindingSimplePublisherCompleteBeforeSubscribeTest::received) }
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
