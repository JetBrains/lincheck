// Verifier's reduction of tool gap G1 (event-structure checker, sc/jmm): JDK 17 reflection "inflation" while the
// checker replays an execution. Method.invoke runs through NativeMethodAccessorImpl, which counts the calls of a
// Method across the whole JVM and, on the 16th call (sun.reflect.inflationThreshold = 15), generates an accessor class
// (MethodAccessorGenerator). The generator allocates java.util objects (Label.patches = new ArrayList, Label.java:55),
// which the checker records as allocation events of the calling thread. The counter lives outside the explored
// executions, so a replay of an execution does not run the same code as the execution it replays.
//
// Each case warms one Method up with w calls made outside Lincheck, so that the (16 - w)-th reflective call inside
// the run inflates it. The program is store buffering with one reflective call between each thread's write and read,
// and it throws at the end, so the checker reports its first execution as a failure and replays it to collect the
// trace. w = 0 is the control (no inflation). A case is "broken" when an internal exception of the checker
// ("Check failed", "Expected to replay event ...") escapes into one of the program's threads.
// After each case a probe call made outside Lincheck reports whether the Method's accessor was inflated.
// Expected: w = 11 and w = 12 broken, w = 0 not; with -Dsun.reflect.inflationThreshold=2147483647 none broken.
// (An earlier version also ran w = 13, 14, 15: w = 13 hung until the 120 s timeout,
// out/verify-logs/ToolGapReflectionInflationMinTest.sc.v2-hang.log.)
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Set by a probe call (outside Lincheck): whether the call came through a generated (inflated) accessor. */
object InflationProbe {
    @Volatile var inflated = false
}

class InflationTarget(private val probe: Boolean = false) {
    private val hits = AtomicInteger()
    private fun hit() {
        if (probe) InflationProbe.inflated = Thread.currentThread().stackTrace.any { "GeneratedMethodAccessor" in it.className }
        hits.incrementAndGet()
    }
    fun hit0() = hit()
    fun hit1() = hit()
    fun hit2() = hit()
}

/** One `Method` per case, each with its own invocation counter; read from static fields, as `BusReflect` does. */
object InflationMethods {
    private val c = InflationTarget::class.java
    val m0: Method = c.getDeclaredMethod("hit0")
    val m1: Method = c.getDeclaredMethod("hit1")
    val m2: Method = c.getDeclaredMethod("hit2")

    fun get(which: Int): Method = when (which) { 0 -> m0; 1 -> m1; else -> m2 }
}

/** Store buffering with one reflective call between each thread's write and read; always throws at the end. */
fun sbWithReflectiveCall(which: Int): Int {
    val target = InflationTarget()
    val x = AtomicInteger()
    val y = AtomicInteger()
    var r1 = -1
    var r2 = -1
    val t1 = thread { x.set(1); InflationMethods.get(which).invoke(target); r1 = y.get() }
    val t2 = thread { y.set(1); InflationMethods.get(which).invoke(target); r2 = x.get() }
    t1.join()
    t2.join()
    throw IllegalStateException("expected failure r1=$r1 r2=$r2")
}

private val CHECKER_ERROR = Regex("Wow! You've caught a bug in Lincheck|Expected to replay|Check failed|Non-determinism")

class ToolGapReflectionInflationMinTest {
    @Test fun sc() {
        val escaped = Collections.synchronizedList(mutableListOf<String>())
        Thread.setDefaultUncaughtExceptionHandler { t, e -> escaped += "${t.name}: $e" }
        val broken = mutableListOf<Int>()
        listOf(0, 11, 12).forEachIndexed { which, w ->
            val m = InflationMethods.get(which)
            repeat(w) { m.invoke(InflationTarget()) }
            escaped.clear()
            val e = explore(Model.SC, invocations = 200, stopOnException = true) { sbWithReflectiveCall(which) }
            m.invoke(InflationTarget(probe = true))
            val internal = escaped.filter { CHECKER_ERROR.containsMatchIn(it) }.toList()
            val reportBroken = e.failure?.let { CHECKER_ERROR.containsMatchIn(it) } ?: true
            if (internal.isNotEmpty() || reportBroken) broken += w
            println("[sc] warm-up $w (reflective call #${16 - w} inflates): " +
                e.toString().lineSequence().take(3).joinToString(" | ") +
                " | checker exceptions in program threads: $internal | report broken: $reportBroken" +
                " | accessor inflated afterwards: ${InflationProbe.inflated}")
        }
        check(broken.isEmpty()) { "the checker broke for warm-ups $broken" }
    }
}
