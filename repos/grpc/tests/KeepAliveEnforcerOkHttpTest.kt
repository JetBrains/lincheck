// grpc-core 1.85.1 — io.grpc.internal.KeepAliveEnforcer, driven by two threads the way
// io.grpc.okhttp.OkHttpServerTransport (grpc-okhttp 1.85.1) drives it:
//  - the frame-reader thread calls pingAcceptable() for every client PING *without* the transport lock
//    (OkHttpServerTransport.java:958);
//  - every thread that writes HEADERS or DATA calls resetCounters() through the monitoring frame writer, under
//    the transport lock (lines 197, 203, 210; frameWriter is @GuardedBy("lock")).
// The enforcer keeps lastValidPingTime, hasOutstandingCalls and pingStrikes in plain fields
// (KeepAliveEnforcer.java:37-39) and has no synchronization. In grpc-netty both calls come from the event loop.
//
// The package is io.grpc.internal only because the constructor that takes a Ticker is package-private.
package io.grpc.internal

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Time does not advance: every PING of the scenario arrives earlier than the permitted keep-alive time. */
private class FrozenKeepAliveTicker : KeepAliveEnforcer.Ticker {
    override fun nanoTime(): Long = 0L
}

/** Loads and initialises the classes outside the model checker. */
private fun warmUp() {
    val enforcer = KeepAliveEnforcer(false, 5, TimeUnit.MINUTES, FrozenKeepAliveTicker())
    enforcer.pingAcceptable()
    enforcer.resetCounters()
}

/**
 * A client sends three PINGs that are all too early (each one is a strike; two strikes are tolerated,
 * MAX_PING_STRIKES = 2). While the second one is processed the server sends a frame, which resets the strikes
 * ("PINGs are allowed in response to something sent"). In either order at most two strikes are on the
 * counter when the third PING arrives, so it must be accepted.
 */
class KeepAliveEnforcerOkHttpTest {
    private val enforcer = KeepAliveEnforcer(false, 5, TimeUnit.MINUTES, FrozenKeepAliveTicker())

    /** The frame reader got a PING; false means "too_many_pings": the connection is torn down. */
    @Operation(nonParallelGroup = "reader") fun pingReceived(): Boolean = enforcer.pingAcceptable()

    /** A thread wrote HEADERS or DATA. */
    @Operation(nonParallelGroup = "writer") fun frameSent() = enforcer.resetCounters()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(KeepAliveEnforcerOkHttpTest::pingReceived) }
                parallel {
                    thread { actor(KeepAliveEnforcerOkHttpTest::pingReceived) }
                    thread { actor(KeepAliveEnforcerOkHttpTest::frameSent) }
                }
                post { actor(KeepAliveEnforcerOkHttpTest::pingReceived) }
            }
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
