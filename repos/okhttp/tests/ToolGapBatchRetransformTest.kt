// Verifier's reduction of tool gap G1 (RESULT.md): the race of RealCall.cancel() is missed ("exploration exhausted" after a
// few invocations) when the object under test references an OkHttpClient. Log: out/verify-logs/ToolGapBatchRetransformTest.
// Cause, read from Lincheck's sources (lincheck-src, the kit's build) and confirmed below: under the LAZY strategy,
// Lincheck retransforms the classes reachable from the test instance in one batch
// (LincheckInstrumentation.retransformClasses, LincheckInstrumentation.kt:464-485). The JVM calls the transformer class by
// class and stops at the first class that fails verification (G2: TaskRunner, TaskQueue, RealConnectionPool); the batch is
// rolled back. The fallback retries the classes one by one, but the transformer only instruments a class whose lazy request
// is still pending (LincheckClassFileTransformer.kt:120-128, `pendingLazilyTransformedClasses.remove`), and the failed
// batch already consumed the requests of every class up to the failing one. Those classes stay uninstrumented, although
// they are recorded in `instrumentedClasses` (LincheckClassFileTransformer.kt:144) and never retried in the run.
// So the effect does not depend on an object created before the run, nor on an OkHttpClient, only on the order of the
// classes in the batch (breadth-first from the test instance, fields in declaration order). Observed (classic):
//   P0 control, no reference                                  -> race found
//   P1 flag, then a VeSyncReturn (it verifies, see G2 test)    -> found  (no class fails, no batch failure)
//   P2 a VeSyncReturn, then the flag                           -> found
//   P3 flag, then a VeSyncNoReturn (verifies)                  -> found
//   P4 flag, then an okhttp TaskRunner built in the constructor -> MISSED, 6 invocations (Flag precedes TaskRunner)
//   P5 an okhttp TaskRunner, then the flag                     -> found  (Flag follows TaskRunner: retried, instrumented)
//   P6 flag referencing a plain object built before the run    -> found
//   P7 flag referencing an OkHttpClient built before the run   -> MISSED, 6 invocations (the agent's case G)
// With bytecode verification off (-XX:-BytecodeVerificationRemote, out/verify-logs/noverify/) all eight are found.
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KFunction
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.internal.concurrent.TaskRunner
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** The check-then-act of RealCall.cancel() (RealCall.kt:168-177): two concurrent cancels can both count. */
class Flag(val ref: Any?) {
    @Volatile private var canceled = false
    val events = AtomicInteger()
    fun cancel() {
        if (canceled) return
        canceled = true
        events.incrementAndGet()
    }
}

class PlainBox {
    var x = 1
}

object PreRun {
    val plain = PlainBox()
    val client: OkHttpClient = OkHttpClient.Builder().connectionSpecs(listOf(ConnectionSpec.CLEARTEXT)).build()
}

class P0NoRef {
    private val flag = Flag(null)
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P1FlagThenVe {
    private val flag = Flag(null)
    private val ve = VeSyncReturn()
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P2VeThenFlag {
    private val ve = VeSyncReturn()
    private val flag = Flag(null)
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P3FlagThenSyncNoReturn {
    private val flag = Flag(null)
    private val ok = VeSyncNoReturn()
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P4FlagThenTaskRunner {
    private val flag = Flag(null)
    private val runner = TaskRunner(RecordingBackend())
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P5TaskRunnerThenFlag {
    private val runner = TaskRunner(RecordingBackend())
    private val flag = Flag(null)
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P6RefPreRunPlain {
    private val flag = Flag(PreRun.plain)
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class P7RefPreRunClient {
    private val flag = Flag(PreRun.client)
    @Operation fun cancel() = flag.cancel()
    @Operation fun events(): Int = flag.events.get()
}

class ToolGapBatchRetransformTest {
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

    private fun probe(name: String, c: Class<*>, cancel: KFunction<*>, events: KFunction<*>): String {
        val f = options(cancel, events).failureOrNull(c)
        val line = "PROBE $name classic: " + (if (f == null) "PASS (race missed)" else "FAIL (race found)")
        println(line)
        if (f != null) println(f.lines().take(14).joinToString("\n"))
        return line
    }

    @Test fun classic() {
        val lines = listOf(
            probe("P0 no-ref", P0NoRef::class.java, P0NoRef::cancel, P0NoRef::events),
            probe("P1 flag-then-VeSyncReturn", P1FlagThenVe::class.java, P1FlagThenVe::cancel, P1FlagThenVe::events),
            probe("P2 VeSyncReturn-then-flag", P2VeThenFlag::class.java, P2VeThenFlag::cancel, P2VeThenFlag::events),
            probe("P3 flag-then-VeSyncNoReturn", P3FlagThenSyncNoReturn::class.java, P3FlagThenSyncNoReturn::cancel, P3FlagThenSyncNoReturn::events),
            probe("P4 flag-then-TaskRunner", P4FlagThenTaskRunner::class.java, P4FlagThenTaskRunner::cancel, P4FlagThenTaskRunner::events),
            probe("P5 TaskRunner-then-flag", P5TaskRunnerThenFlag::class.java, P5TaskRunnerThenFlag::cancel, P5TaskRunnerThenFlag::events),
            probe("P6 ref-prerun-plain", P6RefPreRunPlain::class.java, P6RefPreRunPlain::cancel, P6RefPreRunPlain::events),
            probe("P7 ref-prerun-client", P7RefPreRunClient::class.java, P7RefPreRunClient::cancel, P7RefPreRunClient::events),
        )
        println("PROBE SUMMARY\n" + lines.joinToString("\n"))
    }

    companion object {
        init {
            PreRun.client
            check(touchVe(0) == 0)
        }
    }
}
