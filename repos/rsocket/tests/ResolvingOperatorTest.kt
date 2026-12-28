// rsocket-core 1.1.5 — io.rsocket.core.ResolvingOperator, the caching core of ReconnectMono (a copy lives in
// io.rsocket.loadbalance): a CAS-updated subscriber array with sentinel states (EMPTY_UNSUBSCRIBED,
// EMPTY_SUBSCRIBED, READY, TERMINATED) and plain fields `value` / `t` published by the CASes.
// The class is package-private, hence this package.
//
// The resolution source is modelled as in ReconnectMono: doSubscribe() starts a resolution and the `resolve`
// operation completes it (one source, so one thread: nonParallelGroup "source"). Observers, invalidate() and
// dispose() may run on any thread (ReconnectMono.invalidate(), dispose() and subscribe() are public).
package io.rsocket.core

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiConsumer

private class TestResolvingOperator : ResolvingOperator<Int>() {
    /** Set when the operator asks its source to resolve a value, cleared when the test resolves it. */
    val resolutionPending = AtomicBoolean(false)

    override fun doSubscribe() {
        resolutionPending.set(true)
    }
}

/** Remembers what an observer got; `pending` while nothing arrived. */
class Observer : BiConsumer<Int?, Throwable?> {
    @Volatile var got: String = "pending"

    override fun accept(v: Int?, t: Throwable?) {
        got = if (t != null) "error" else v.toString()
    }
}

object ResolvingWarmUp {
    init {
        val op = TestResolvingOperator()
        op.observe(Observer())
        op.connect()
        if (op.resolutionPending.compareAndSet(true, false)) op.complete(1)
        op.valueIfResolved()
        op.observe(Observer())
        op.invalidate()
        op.connect()
        op.dispose()
        op.dispose()
        op.observe(Observer())
        if (op.resolutionPending.compareAndSet(true, false)) op.complete(2)
    }

    fun touch() {}
}

@Param(name = "v", gen = IntGen::class, conf = "1:3")
class ResolvingOperatorTest {
    companion object { init { ResolvingWarmUp.touch() } }

    private val op = TestResolvingOperator()

    /** Subscribes an observer; returns what it got synchronously (value, `error`) or `pending`. */
    @Operation fun observe(): String {
        val o = Observer()
        op.observe(o)
        return o.got
    }

    @Operation(nonParallelGroup = "source")
    fun resolve(@Param(name = "v") v: Int): Boolean =
        if (op.resolutionPending.compareAndSet(true, false)) {
            op.complete(v)
            true
        } else false

    @Operation fun connect(): Boolean = op.connect()
    @Operation fun invalidate() = op.invalidate()
    @Operation fun dispose() = op.dispose()
    @Operation fun valueIfResolved(): Int? = op.valueIfResolved()
    @Operation fun isDisposed(): Boolean = op.isDisposed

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
