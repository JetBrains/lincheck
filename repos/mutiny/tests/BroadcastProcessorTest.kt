// Mutiny 3.3.2 — io.smallrye.mutiny.operators.multi.processors.BroadcastProcessor: a copy-on-write subscriber list
// in an AtomicReference, and a plain `failure` field written before the list is swapped for TERMINATED.
import hunt.mutiny.*
import io.smallrye.mutiny.operators.multi.processors.BroadcastProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * The upstream signals on one thread, one subscriber subscribes, requests and cancels on the other.
 * The subscriber's log is read after the parallel part.
 */
class BroadcastProcessorTest {
    private val processor = BroadcastProcessor.create<Int>()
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
            // "late Subscribers only receive the respective terminal event": a late subscriber reads the plain
            // `failure` field after seeing TERMINATED. Always "error(test)".
            addCustomScenario {
                parallel {
                    thread { actor(BroadcastProcessorTest::onError) }
                    thread { actor(BroadcastProcessorTest::subscribe) }
                }
                post { actor(BroadcastProcessorTest::events) }
            }
            // An item and the completion against a request and a cancellation.
            addCustomScenario {
                initial { actor(BroadcastProcessorTest::subscribe) }
                parallel {
                    thread { actor(BroadcastProcessorTest::onNext, 1); actor(BroadcastProcessorTest::onComplete) }
                    thread { actor(BroadcastProcessorTest::request, 1); actor(BroadcastProcessorTest::cancel) }
                }
                post { actor(BroadcastProcessorTest::events) }
            }
            // An item and a failure against the subscription and its first request.
            addCustomScenario {
                parallel {
                    thread { actor(BroadcastProcessorTest::onNext, 1); actor(BroadcastProcessorTest::onError) }
                    thread { actor(BroadcastProcessorTest::subscribe); actor(BroadcastProcessorTest::request, 1) }
                }
                post { actor(BroadcastProcessorTest::events) }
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
