// Verifier's test (Mutiny 3.3.2, F3): the doubled demand of SwitchableSubscriptionSubscriber reaches the downstream.
// The main upstream A completes empty and switchOnEmpty subscribes the alternative B, Mutiny's own
// Multi.createFrom().items(1, 2) source (CollectionBasedMulti), while the downstream requests one item.
// In the operator's package because SwitchIfEmptySubscriber is package-private.
package io.smallrye.mutiny.operators.multi

import hunt.mutiny.*
import io.smallrye.mutiny.operators.multi.builders.CollectionBasedMulti
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifySwitchOnEmptyOverDeliveryTest {
    private val downstream = Recorder()
    private val arbiter = MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber<Int>(downstream, CollectionBasedMulti(1, 2))

    // The upstream side: A was subscribed (initial part) and now completes without items, which subscribes B.
    @Operation(nonParallelGroup = "upstream") fun onSubscribeA() = arbiter.onSubscribe(NoopSubscription())
    @Operation(nonParallelGroup = "upstream") fun completeA() = arbiter.onCompletion()
    @Operation(nonParallelGroup = "downstream") fun request(n: Int) = arbiter.request(n.toLong())
    @Operation fun events(): String = downstream.log()

    // Sequentially the downstream receives exactly the one item it asked for: "next(1)".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(VerifySwitchOnEmptyOverDeliveryTest::onSubscribeA) }
                parallel {
                    thread { actor(VerifySwitchOnEmptyOverDeliveryTest::request, 1) }
                    thread { actor(VerifySwitchOnEmptyOverDeliveryTest::completeA) }
                }
                post { actor(VerifySwitchOnEmptyOverDeliveryTest::events) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            SwitchIfEmptyWarmUp.ensure()
            // Both orders once, outside the checker (class loading of CollectionBasedMulti and its subscription).
            val r1 = Recorder()
            val a1 = MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber<Int>(r1, CollectionBasedMulti(1, 2))
            a1.onSubscribe(NoopSubscription()); a1.request(1); a1.onCompletion()
            check(r1.log() == "next(1)") { r1.log() }
            val r2 = Recorder()
            val a2 = MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber<Int>(r2, CollectionBasedMulti(1, 2))
            a2.onSubscribe(NoopSubscription()); a2.onCompletion(); a2.request(1)
            check(r2.log() == "next(1)") { r2.log() }
        }
    }
}
