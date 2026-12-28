// Mutiny 3.3.2 — io.smallrye.mutiny.operators.multi.processors.UnicastProcessor over Mutiny's default queue
// (JCTools' SpscUnboundedAtomicUnpaddedArrayQueue, Queues.createSpscUnboundedQueue).
import hunt.mutiny.*
import io.smallrye.mutiny.helpers.queues.Queues
import io.smallrye.mutiny.operators.multi.processors.UnicastProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * The upstream signals on one thread (Reactive Streams rule 1.3), the single subscriber subscribes, requests and
 * cancels on the other (rule 2.7; the class "expects exactly 1 subscriber"). The subscriber's log is read only after
 * the parallel part: an item or terminal signal is delivered by whichever thread wins the drain loop.
 */
class UnicastProcessorTest {
    private val processor = UnicastProcessor.create<Int>(Queues.createSpscUnboundedQueue(16), null)
    private val downstream = Recorder()

    @Operation(nonParallelGroup = "upstream") fun onNext(x: Int) = processor.onNext(x)
    @Operation(nonParallelGroup = "upstream") fun onComplete() = processor.onComplete()
    @Operation(nonParallelGroup = "upstream") fun onError() = processor.onError(TestFailure())
    @Operation(nonParallelGroup = "downstream", runOnce = true) fun subscribe() = processor.subscribe(downstream)
    @Operation(nonParallelGroup = "downstream") fun request(n: Int) { downstream.subscription?.request(n.toLong()) }
    @Operation(nonParallelGroup = "downstream") fun cancel() { downstream.subscription?.cancel() }
    @Operation fun events(): String = downstream.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            // Item and completion against the first request: always "next(1),complete".
            addCustomScenario {
                initial { actor(UnicastProcessorTest::subscribe) }
                parallel {
                    thread { actor(UnicastProcessorTest::onNext, 1); actor(UnicastProcessorTest::onComplete) }
                    thread { actor(UnicastProcessorTest::request, 1) }
                }
                post { actor(UnicastProcessorTest::events) }
            }
            // Items before and during the subscription: always "next(1)".
            addCustomScenario {
                parallel {
                    thread { actor(UnicastProcessorTest::onNext, 1); actor(UnicastProcessorTest::onNext, 2) }
                    thread { actor(UnicastProcessorTest::subscribe); actor(UnicastProcessorTest::request, 1) }
                }
                post { actor(UnicastProcessorTest::events) }
            }
            // A failure against the request for a buffered item: always "next(1),error(test)".
            // (A first version also cancelled after the request. It failed with an empty log: the request was
            // absorbed by the failure's drain loop, which then saw the cancellation. Reactive Streams lets a
            // cancelled subscription stop signalling, so that was a wrong test, not a finding.)
            addCustomScenario {
                initial { actor(UnicastProcessorTest::subscribe); actor(UnicastProcessorTest::onNext, 1) }
                parallel {
                    thread { actor(UnicastProcessorTest::onError) }
                    thread { actor(UnicastProcessorTest::request, 1) }
                }
                post { actor(UnicastProcessorTest::events) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { MutinyWarmUp.ensure() }
    }
}
