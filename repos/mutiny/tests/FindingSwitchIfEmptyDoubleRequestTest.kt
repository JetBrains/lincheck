// Mutiny 3.3.2 — SwitchableSubscriptionSubscriber.request racing with the first onSubscribe asks the upstream for
// twice the downstream's demand.
package io.smallrye.mutiny.operators.multi

import hunt.mutiny.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSwitchIfEmptyDoubleRequestTest {
    private val upstreams = UpstreamLog(1)
    private val arbiter = MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber<Int>(Recorder(), NeverPublisher())

    @Operation(nonParallelGroup = "downstream") fun request(n: Int) = arbiter.request(n.toLong())
    @Operation(nonParallelGroup = "upstream") fun onSubscribe() = arbiter.onSubscribe(upstreams.subscription(0))
    @Operation fun log(): String = upstreams.log()

    // MultiSwitchOnEmptyOp.subscribe hands the arbiter to the downstream before it subscribes to the upstream,
    // so the downstream's first request(1) can run while the upstream's onSubscribe does. Allowed log: "A=1".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSwitchIfEmptyDoubleRequestTest::request, 1) }
                    thread { actor(FindingSwitchIfEmptyDoubleRequestTest::onSubscribe) }
                }
                post { actor(FindingSwitchIfEmptyDoubleRequestTest::log) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { SwitchIfEmptyWarmUp.ensure() }
    }
}
