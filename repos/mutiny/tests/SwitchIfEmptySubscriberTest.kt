// Mutiny 3.3.2 — io.smallrye.mutiny.subscription.SwitchableSubscriptionSubscriber (the request arbiter behind
// switchOnEmpty, onFailure().recoverWithMulti, retry and repeat), through switchOnEmpty's SwitchIfEmptySubscriber.
// In the operator's package because SwitchIfEmptySubscriber is package-private.
package io.smallrye.mutiny.operators.multi

import hunt.mutiny.*
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * The downstream requests (and cancels) on one thread; the upstream side subscribes the main source `A` and,
 * after `A` completed empty, the alternative `B`. The log adds up what each upstream was asked for.
 * It is read only after the parallel part: requests that arrive while another thread runs the arbiter's
 * drain loop are forwarded by that thread, so a log read in the middle may legitimately miss them.
 */
class SwitchIfEmptySubscriberTest {
    private val upstreams = UpstreamLog(2)
    private val arbiter = MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber<Int>(Recorder(), NeverPublisher())
    private var nextUpstream = 0

    @Operation(nonParallelGroup = "downstream") fun request(n: Int) = arbiter.request(n.toLong())
    @Operation(nonParallelGroup = "downstream") fun cancel() = arbiter.cancel()
    @Operation(nonParallelGroup = "upstream") fun onSubscribe() = arbiter.onSubscribe(upstreams.subscription(nextUpstream++))
    @Operation fun log(): String = upstreams.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // The switch to the alternative while the downstream requests.
            // Allowed: "A=1 B=1" (request first: A asked, then B asked for the outstanding 1) or "A=0 B=1".
            addCustomScenario {
                initial { actor(SwitchIfEmptySubscriberTest::onSubscribe) }
                parallel {
                    thread { actor(SwitchIfEmptySubscriberTest::request, 1) }
                    thread { actor(SwitchIfEmptySubscriberTest::onSubscribe) }
                }
                post { actor(SwitchIfEmptySubscriberTest::log) }
            }
            // Two requests and a cancellation against the switch.
            addCustomScenario {
                initial { actor(SwitchIfEmptySubscriberTest::onSubscribe) }
                parallel {
                    thread { actor(SwitchIfEmptySubscriberTest::request, 1); actor(SwitchIfEmptySubscriberTest::request, 2); actor(SwitchIfEmptySubscriberTest::cancel) }
                    thread { actor(SwitchIfEmptySubscriberTest::onSubscribe) }
                }
                post { actor(SwitchIfEmptySubscriberTest::log) }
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

/** Runs the arbiter's paths once before any checker is attached (see [MutinyWarmUp]). */
object SwitchIfEmptyWarmUp {
    init {
        MutinyWarmUp.ensure()
        val u = UpstreamLog(2)
        val a = MultiSwitchOnEmptyOp.SwitchIfEmptySubscriber<Int>(Recorder(), NeverPublisher())
        a.request(1)
        a.onSubscribe(u.subscription(0))
        a.request(2)
        a.onSubscribe(u.subscription(1))
        a.cancel()
        a.request(1)
        check(u.log() == "A=3 B=3x") { u.log() }
    }

    fun ensure() {}
}
