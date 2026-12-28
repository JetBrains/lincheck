// ZIO 2.1.27 — zio.internal.UnboundedHub (Hub.unbounded), the linked-list hub behind zio.Hub.unbounded:
// nodes are linked through AtomicReference<Pointer>, the node's `value` is a plain mutable field that the last
// subscriber clears, `publisherHead` is advanced with lazySet.
// Two subscriptions; `slide`, `size` and `isEmpty` are left out (see RESULT.md).
// The operations of the second subscription run in one thread: polling a subscription while it is being
// unsubscribed is the race of FindingUnboundedHubPollUnsubscribeTest and is kept out of the random scenarios.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.Hub

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class UnboundedHubTest {
    private val hub = Hub.unbounded<Int>()
    private val s1 = hub.subscribe()
    private val s2 = hub.subscribe()

    @Operation fun publish(@Param(name = "x") x: Int): Boolean = hub.publish(x)
    @Operation fun poll1(): Int? = s1.poll(-1)
    @Operation(nonParallelGroup = "s2") fun poll2(): Int? = s2.poll(-1)
    @Operation(nonParallelGroup = "s2") fun unsubscribe2() = s2.unsubscribe()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
