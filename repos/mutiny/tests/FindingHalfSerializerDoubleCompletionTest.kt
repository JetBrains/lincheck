// Mutiny 3.3.2 — HalfSerializer: an onNext that races with an onComplete delivers onComplete a second time.
import hunt.mutiny.*
import io.smallrye.mutiny.helpers.HalfSerializer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class FindingHalfSerializerDoubleCompletionTest {
    private val downstream = Recorder()
    private val wip = AtomicInteger()
    private val container = AtomicReference<Throwable>()

    @Operation(nonParallelGroup = "onNext") fun onNext(x: Int) = HalfSerializer.onNext(downstream, x, wip, container)
    @Operation fun onComplete() = HalfSerializer.onComplete(downstream, wip, container)
    @Operation fun events(): String = downstream.log()

    // One item from the onNext thread, one completion from another thread, then the downstream's log.
    // Allowed logs: "next(1),complete" (item first) or "complete" (the item is dropped after the completion).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingHalfSerializerDoubleCompletionTest::onNext, 1) }
                    thread { actor(FindingHalfSerializerDoubleCompletionTest::onComplete) }
                }
                post { actor(FindingHalfSerializerDoubleCompletionTest::events) }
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
