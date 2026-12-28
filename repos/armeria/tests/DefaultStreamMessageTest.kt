// Armeria 1.43.1 — DefaultStreamMessage (StreamMessage.streaming()): writers on any thread, one subscriber whose
// signals run on its event loop. The writer side publishes through the MPSC queue, the volatile `state`, `wroteAny`
// and `subscription` fields; the subscriber side keeps `demand`, `inOnNext` and `invokedOnSubscribe` in plain fields
// that only the event loop touches. The test checks that every element written before close() reaches the subscriber
// exactly once and in order, with the subscriber's loop running while the writers write.
import com.linecorp.armeria.common.stream.DefaultStreamMessage
import com.linecorp.armeria.common.stream.SubscriptionOption
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DefaultStreamMessageTest {
    @Suppress("DEPRECATION")
    private val stream = DefaultStreamMessage<Int>()
    private val loop = ManualEventLoop()
    private val subscriber = RecordingSubscriber()

    /** `StreamWriter.tryWrite`: true iff the element "has been scheduled for publication". */
    @Operation fun write(v: Int): Boolean = stream.tryWrite(v)

    /** `DefaultStreamMessage.tryClose(cause)`: true iff this call closed the stream. */
    @Operation fun close(): Boolean = stream.tryClose(CloseCause())

    /** Subscribes the recording subscriber with the manual event loop as its executor. */
    @Operation fun subscribe() = stream.subscribe(subscriber, loop, *arrayOf<SubscriptionOption>())

    /** Runs the event loop until it is idle and returns every signal the subscriber has received so far. */
    @Operation fun runLoop(): String {
        loop.runAll()
        return subscriber.events.joinToString(",")
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500 // 5_000 timed out (120 s) in the first scenario under all three checkers
            // A writer writes and closes while the subscriber subscribes and runs its loop.
            addCustomScenario {
                parallel {
                    thread {
                        actor(DefaultStreamMessageTest::write, 1)
                        actor(DefaultStreamMessageTest::close)
                    }
                    thread {
                        actor(DefaultStreamMessageTest::subscribe)
                        actor(DefaultStreamMessageTest::runLoop)
                    }
                }
                post { actor(DefaultStreamMessageTest::runLoop) }
            }
            // Two writers (the queue is multi-producer); the stream is closed and consumed afterwards.
            addCustomScenario {
                parallel {
                    thread { actor(DefaultStreamMessageTest::write, 1) }
                    thread { actor(DefaultStreamMessageTest::write, 2) }
                }
                post {
                    actor(DefaultStreamMessageTest::close)
                    actor(DefaultStreamMessageTest::subscribe)
                    actor(DefaultStreamMessageTest::runLoop)
                }
            }
            // A subscriber that is already running receives two writes from different threads.
            addCustomScenario {
                initial {
                    actor(DefaultStreamMessageTest::subscribe)
                    actor(DefaultStreamMessageTest::runLoop)
                }
                parallel {
                    thread { actor(DefaultStreamMessageTest::write, 1) }
                    thread {
                        actor(DefaultStreamMessageTest::write, 2)
                        actor(DefaultStreamMessageTest::runLoop)
                    }
                }
                post {
                    actor(DefaultStreamMessageTest::close)
                    actor(DefaultStreamMessageTest::runLoop)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
