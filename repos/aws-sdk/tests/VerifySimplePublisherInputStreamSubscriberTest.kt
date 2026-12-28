// Verifier's test (aws-sdk-java-v2 utils 2.60.1) for F1 with the SDK's own subscriber: what does InputStreamSubscriber
// do when SimplePublisher calls its onComplete before its onSubscribe (subscribe() || complete())?
// Read from the code: onComplete marks the stream STREAMING_DONE (InputStreamSubscriber.java:92-97, 186); the late
// onSubscribe then fails its UNINITIALIZED -> READABLE CAS and returns through close() (lines 69-71, 153-154) without
// passing the subscription to its ByteBufferStoringSubscriber, whose subscriptionLatch (ByteBufferStoringSubscriber.java:56,
// counted down only in onSubscribe at line 186) is then never opened; read() waits on it (line 137).
// Every sequential order gives read() = -1 (end of stream).
// Only the classic checker is meant to run.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.async.InputStreamSubscriber
import software.amazon.awssdk.utils.async.SimplePublisher
import java.nio.ByteBuffer

class VerifySimplePublisherInputStreamSubscriberTest {
    private val publisher = SimplePublisher<ByteBuffer>()
    private val subscriber = InputStreamSubscriber()

    @Operation fun subscribe() = publisher.subscribe(subscriber)
    @Operation fun complete() {
        publisher.complete()
    }

    /** One byte from the stream, -1 at its end. */
    @Operation fun read(): Int = subscriber.read()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifySimplePublisherInputStreamSubscriberTest::subscribe) }
                    thread { actor(VerifySimplePublisherInputStreamSubscriberTest::complete) }
                }
                post { actor(VerifySimplePublisherInputStreamSubscriberTest::read) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            AwsWarmUp.ensure()
            val p = SimplePublisher<ByteBuffer>()
            val s = InputStreamSubscriber()
            p.subscribe(s)
            p.complete()
            check(s.read() == -1)
        }
    }
}
