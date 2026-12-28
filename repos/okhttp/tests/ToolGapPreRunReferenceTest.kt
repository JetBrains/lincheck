// okhttp-jvm 5.5.1 — tool gap G1 (RESULT.md), named ProbeInstrumentationTest in its first two versions.
// The first FindingRealCallCancelTwiceTest passed under all checkers with 2 (jmm) and 10 (classic)
// invocations although RealCall.cancel() is a check-then-act on a volatile flag (RealCall.kt:168-177). The log shows
// VerifyErrors when Lincheck retransforms okhttp3.internal.concurrent.TaskRunner and TaskQueue. This test checks
// whether the accesses of an okhttp class are visible to the checker at all: the same cancel ‖ cancel scenario on
// (A) a test class with the same check-then-act, (B) a RealCall built directly, (C) a RealCall of a client built in
// the constructor, and (D) okio.Buffer (two unsynchronised writes, a class of another jar).
// Second version (this list): (E, E2) the RealCall published through a static field, (G) the own flag of (A) holding
// a reference to Shared.client (created before the run), (J) a lambda, (K) a factory created before the run.
// Result: A, J, K fail (the race is found); B, E, E2, G pass after 2-10 executions, "exploration exhausted".
// Logs, written under the earlier class name: out/logs/ProbeInstrumentationTest.classic.log (first list: A, B, C, D
// classic, A and B under SC), out/logs/probe2/ProbeInstrumentationTest.classic.log (this list). The counterpart that builds
// everything inside the run, FindingRealCallCancelTwiceTest, finds the race under all three checkers.
@file:OptIn(OkHttpInternalApi::class)

import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KFunction
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.connection.RealCall
import okio.Buffer
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class OwnCancelFlag {
    @Volatile private var canceled = false
    val events = AtomicInteger()
    fun cancel() {
        if (canceled) return
        canceled = true
        events.incrementAndGet()
    }
}

class ProbeOwnFlagCase {
    private val flag = OwnCancelFlag()
    @Operation fun cancel() = flag.cancel()
    @Operation fun canceledEvents(): Int = flag.events.get()
}

class ProbeRealCallCase {
    private val call = RealCall(Shared.client, Shared.request, forWebSocket = false)
    private val listener = CanceledCounter().also { call.addEventListener(it) }
    @Operation fun cancel() = call.cancel()
    @Operation fun canceledEvents(): Int = listener.count.get()
}

class ProbeRealCallLocalClientCase {
    private val client = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.CLEARTEXT))
        .connectionPool(Shared.client.connectionPool)
        .build()
    private val call = client.newCall(Shared.request)
    private val listener = CanceledCounter().also { call.addEventListener(it) }
    @Operation fun cancel() = call.cancel()
    @Operation fun canceledEvents(): Int = listener.count.get()
}

class ProbeBufferCase {
    private val buffer = Buffer()
    @Operation fun cancel() {
        buffer.writeByte(1)
    }
    @Operation fun canceledEvents(): Int = buffer.size.toInt()
}

/** A static field: writing an object into it makes the checker treat the object as shared. */
object Escape {
    @JvmField var sink: Any? = null
}

class ProbeRealCallEscapedCase {
    private val call = RealCall(Shared.client, Shared.request, forWebSocket = false)
    private val listener = CanceledCounter().also { call.addEventListener(it) }
    init { Escape.sink = call }
    @Operation fun cancel() = call.cancel()
    @Operation fun canceledEvents(): Int = listener.count.get()
}

class ProbeRealCallEscapedTestInstanceCase {
    private val call = RealCall(Shared.client, Shared.request, forWebSocket = false)
    private val listener = CanceledCounter().also { call.addEventListener(it) }
    init { Escape.sink = this }
    @Operation fun cancel() = call.cancel()
    @Operation fun canceledEvents(): Int = listener.count.get()
}

class OwnFlagWithExternalRef(val client: OkHttpClient) {
    @Volatile private var canceled = false
    val events = AtomicInteger()
    fun cancel() {
        if (canceled) return
        canceled = true
        events.incrementAndGet()
    }
}

class ProbeOwnFlagExternalRefCase {
    private val flag = OwnFlagWithExternalRef(Shared.client)
    @Operation fun cancel() = flag.cancel()
    @Operation fun canceledEvents(): Int = flag.events.get()
}

class OwnFlagWithLambda(val onCancel: Runnable) {
    @Volatile private var canceled = false
    val events = AtomicInteger()
    fun cancel() {
        if (canceled) return
        canceled = true
        events.incrementAndGet()
        onCancel.run()
    }
}

class ProbeOwnFlagLambdaCase {
    private val ran = AtomicInteger()
    private val flag = OwnFlagWithLambda(Runnable { ran.incrementAndGet() })
    @Operation fun cancel() = flag.cancel()
    @Operation fun canceledEvents(): Int = flag.events.get()
}

class OwnFlagFactory {
    fun create() = OwnCancelFlag()
}

object SharedFactory {
    val factory = OwnFlagFactory()
}

class ProbeOwnFlagExternalFactoryCase {
    private val flag = SharedFactory.factory.create()
    @Operation fun cancel() = flag.cancel()
    @Operation fun canceledEvents(): Int = flag.events.get()
}

class ToolGapPreRunReferenceTest {
    private fun options(cancel: KFunction<*>, events: KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(cancel) }
                    thread { actor(cancel) }
                }
                post { actor(events) }
            }
        }
    }

    private fun probe(name: String, c: Class<*>, cancel: KFunction<*>, events: KFunction<*>, model: Model?): String {
        val s = if (model == null) options(cancel, events) else options(cancel, events).model(model)
        val f = s.failureOrNull(c)
        val line = "PROBE $name ${model ?: "classic"}: " + (if (f == null) "PASS" else "FAIL")
        println(line)
        if (f != null) println(f)
        return line
    }

    @Test fun classic() {
        val lines = listOf(
            probe("A own-flag", ProbeOwnFlagCase::class.java, ProbeOwnFlagCase::cancel, ProbeOwnFlagCase::canceledEvents, null),
            probe("B realcall-direct", ProbeRealCallCase::class.java, ProbeRealCallCase::cancel, ProbeRealCallCase::canceledEvents, null),
            probe("E realcall-escaped", ProbeRealCallEscapedCase::class.java, ProbeRealCallEscapedCase::cancel, ProbeRealCallEscapedCase::canceledEvents, null),
            probe("E2 realcall-test-instance-escaped", ProbeRealCallEscapedTestInstanceCase::class.java, ProbeRealCallEscapedTestInstanceCase::cancel, ProbeRealCallEscapedTestInstanceCase::canceledEvents, null),
            probe("G own-flag-external-ref", ProbeOwnFlagExternalRefCase::class.java, ProbeOwnFlagExternalRefCase::cancel, ProbeOwnFlagExternalRefCase::canceledEvents, null),
            probe("J own-flag-lambda", ProbeOwnFlagLambdaCase::class.java, ProbeOwnFlagLambdaCase::cancel, ProbeOwnFlagLambdaCase::canceledEvents, null),
            probe("K own-flag-external-factory", ProbeOwnFlagExternalFactoryCase::class.java, ProbeOwnFlagExternalFactoryCase::cancel, ProbeOwnFlagExternalFactoryCase::canceledEvents, null),
            probe("E realcall-escaped", ProbeRealCallEscapedCase::class.java, ProbeRealCallEscapedCase::cancel, ProbeRealCallEscapedCase::canceledEvents, Model.SC),
            probe("B realcall-direct", ProbeRealCallCase::class.java, ProbeRealCallCase::cancel, ProbeRealCallCase::canceledEvents, Model.SC),
        )
        println("PROBE SUMMARY\n" + lines.joinToString("\n"))
    }

    companion object {
        init { Shared.touch() }
    }
}
