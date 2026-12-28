// Mutiny 3.3.2 — io.smallrye.mutiny.helpers.HalfSerializer: onNext from one thread, onError/onComplete from any thread.
import hunt.mutiny.*
import io.smallrye.mutiny.helpers.HalfSerializer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The downstream's log is read only after the parallel part: HalfSerializer hands a terminal signal that arrives
 * during an `onNext` to that `onNext`, so a log read in the middle may legitimately miss it.
 */
class HalfSerializerTest {
    private val downstream = Recorder()
    private val wip = AtomicInteger()
    private val container = AtomicReference<Throwable>()

    // "onNext is guaranteed to be called from a single thread but onError or onComplete may be called from any threads"
    @Operation(nonParallelGroup = "onNext") fun onNext(x: Int) = HalfSerializer.onNext(downstream, x, wip, container)
    @Operation fun onError() = HalfSerializer.onError(downstream, TestFailure(), wip, container)
    @Operation fun onComplete() = HalfSerializer.onComplete(downstream, wip, container)
    @Operation fun events(): String = downstream.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // A failure from one source while another source completes.
            addCustomScenario {
                parallel {
                    thread { actor(HalfSerializerTest::onError) }
                    thread { actor(HalfSerializerTest::onComplete) }
                }
                post { actor(HalfSerializerTest::events) }
            }
            // Two items from the onNext thread while a failure arrives from another thread.
            addCustomScenario {
                parallel {
                    thread { actor(HalfSerializerTest::onNext, 1); actor(HalfSerializerTest::onNext, 2) }
                    thread { actor(HalfSerializerTest::onError) }
                }
                post { actor(HalfSerializerTest::events) }
            }
            // An item and a completion, then a failure from the completing thread.
            addCustomScenario {
                parallel {
                    thread { actor(HalfSerializerTest::onNext, 1) }
                    thread { actor(HalfSerializerTest::onComplete); actor(HalfSerializerTest::onError) }
                }
                post { actor(HalfSerializerTest::events) }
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
