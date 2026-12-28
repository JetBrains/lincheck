// okhttp-jvm 5.5.1 — okhttp3.Dispatcher: the idle callback runs when a finishing call hands its slot to a
// waiting call, i.e. while the dispatcher is still running a call.
//
// Dispatcher.kt:82-92 (idleCallback): "A callback to be invoked each time the dispatcher becomes idle (when the
// number of running calls returns to zero)."
// promoteAndExecute (Dispatcher.kt:170-268), since "Use a single synchronized block in Dispatcher" (#9110, 2025-10):
// in one synchronized block it removes the finished call (190-193), computes `becameIdle` from the running deques
// (206-210), and only then promotes the ready calls into runningAsyncCalls (222-235). Outside the block it submits
// the promoted calls (259) and runs the idle callback (267). Before #9110 the callback ran only when
// `runningCallsCount() > 0` was false after the promotion.
//
// The dispatcher has maxRequests = 1 and a recording executor that never runs a call (like okhttp's own
// DispatcherTest); finishOldest() reports the oldest submitted call as finished through Dispatcher.finished, the
// way AsyncCall.run() does at its end (RealCall.kt:605) and the upstream test does with `finishedAccessor`.
// The bug needs no concurrency; the self-specification would repeat it, so the sequential specification is a
// model of the documented contract (DispatcherIdleModel). The first custom scenario, where no call waits, shows that
// the model and the dispatcher agree; the second one is the finding.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(OkHttpInternalApi::class)

import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Dispatcher
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.connection.RealCall
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDispatcherIdleCallbackTest {
    private val executor = RecordingExecutor()
    private val idle = AtomicInteger()
    private val dispatcher = Dispatcher(executor).apply {
        maxRequests = 1
        idleCallback = Runnable { idle.incrementAndGet() }
    }
    private val client = Shared.client.newBuilder().dispatcher(dispatcher).build()

    @Operation fun enqueue() = client.newCall(Shared.request).enqueue(NoopCallback)

    @Operation fun finishOldest(): Boolean {
        val call = executor.calls.poll() ?: return false
        dispatcher.finished(call as RealCall.AsyncCall)
        return true
    }

    @Operation fun runningCalls(): Int = dispatcher.runningCallsCount()
    @Operation fun idleCallbacks(): Int = idle.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            sequentialSpecification = DispatcherIdleModel::class.java
            // One running call finishes and nothing waits: the dispatcher becomes idle (model and dispatcher agree).
            addCustomScenario {
                initial { actor(FindingDispatcherIdleCallbackTest::enqueue) }
                parallel {
                    thread { actor(FindingDispatcherIdleCallbackTest::finishOldest) }
                    thread { actor(FindingDispatcherIdleCallbackTest::runningCalls) }
                }
                post { actor(FindingDispatcherIdleCallbackTest::idleCallbacks); actor(FindingDispatcherIdleCallbackTest::runningCalls) }
            }
            // A running call finishes while a second one waits (maxRequests = 1): the waiting call starts at once,
            // the number of running calls never returns to zero, and the idle callback must not run.
            addCustomScenario {
                initial {
                    actor(FindingDispatcherIdleCallbackTest::enqueue)
                    actor(FindingDispatcherIdleCallbackTest::enqueue)
                }
                parallel {
                    thread { actor(FindingDispatcherIdleCallbackTest::finishOldest) }
                    thread { actor(FindingDispatcherIdleCallbackTest::runningCalls) }
                }
                post { actor(FindingDispatcherIdleCallbackTest::idleCallbacks); actor(FindingDispatcherIdleCallbackTest::runningCalls) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { Shared.touch() }
    }
}

/**
 * The idle-callback contract of Dispatcher.kt:82-92 as a model, for maxRequests = 1: a finished call frees the slot,
 * the oldest waiting call takes it, and the callback runs iff no call is running afterwards.
 */
class DispatcherIdleModel {
    private var waiting = 0
    private var running = 0
    private var idle = 0

    fun enqueue() {
        waiting++
        promote()
    }

    fun finishOldest(): Boolean {
        if (running == 0) return false
        running--
        promote()
        if (running == 0) idle++
        return true
    }

    fun runningCalls(): Int = running
    fun idleCallbacks(): Int = idle

    private fun promote() {
        if (running == 0 && waiting > 0) {
            waiting--
            running++
        }
    }
}
