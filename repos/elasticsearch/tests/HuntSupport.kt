// Elasticsearch 9.5.6 — shared helpers of the test classes in this directory.
package hunt

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.failureOrNull
import org.jetbrains.lincheck.jmmhunt.model
import java.io.PrintWriter
import java.io.StringWriter

/** One custom scenario of a test class; it is explored and reported on its own. */
class Case(val name: String, val options: () -> LincheckSettings)

object Hunt {
    /**
     * Upper bound on the executions explored per case: [fallback], or `-Dhunt.cap=<n>` when given,
     * so that a re-run with another bound needs no recompilation.
     */
    fun cap(fallback: Int): Int = Integer.getInteger("hunt.cap", fallback)

    /**
     * Runs every case under one checker and prints a `HUNT_CASE … status=PASS|FAIL|SKIPPED` line per case,
     * followed by the Lincheck report of a failing one, so that one JVM run yields the verdict of every scenario.
     *
     * `-Dhunt.cases=a,b` restricts the run to the named cases;
     * a case is skipped (and reported as such) once `-Dhunt.budgetSec` seconds (default 150) have passed,
     * so that the run ends before the timeout of the calling script.
     *
     * @param memoryModel the memory model of the experimental checker, or `null` for the classic model checker.
     */
    fun run(testClass: Class<*>, memoryModel: Model?, cases: List<Case>) {
        val checker = memoryModel?.name ?: "CLASSIC"
        val only = System.getProperty("hunt.cases")?.split(',')
        val budgetMillis = 1000L * Integer.getInteger("hunt.budgetSec", 150)
        val runStarted = System.currentTimeMillis()
        var failed = 0
        for (c in cases) {
            if (only != null && c.name !in only) continue
            val started = System.currentTimeMillis()
            if (started - runStarted >= budgetMillis) {
                println("HUNT_CASE class=${testClass.name} case=${c.name} checker=$checker status=SKIPPED millis=0")
                continue
            }
            var report: String? = null
            try {
                if (memoryModel == null) {
                    Lincheck.runConcurrentTest(c.options(), testClass)
                } else {
                    report = c.options().model(memoryModel).failureOrNull(testClass)
                }
            } catch (e: AssertionError) {
                report = e.message ?: e.toString()
            } catch (e: Throwable) {
                val trace = StringWriter()
                e.printStackTrace(PrintWriter(trace))
                report = "CHECKER CRASH: $trace"
            }
            val millis = System.currentTimeMillis() - started
            val status = if (report == null) "PASS" else "FAIL"
            println("HUNT_CASE class=${testClass.name} case=${c.name} checker=$checker status=$status millis=$millis")
            if (report != null) {
                failed++
                println(report)
            }
            System.out.flush()
        }
        if (failed > 0) throw AssertionError("$failed case(s) failed under $checker, see the reports above")
    }
}

/**
 * Elasticsearch classes obtain their loggers from a factory that the node installs at startup;
 * without it the static initializer of e.g. `org.elasticsearch.common.cache.Cache` throws.
 */
object EsBootstrap {
    init {
        // Reflection: both classes live in packages their module descriptors do not export to everyone.
        val factoryClass = Class.forName("org.elasticsearch.logging.internal.spi.LoggerFactory")
        val factory = Class.forName("org.elasticsearch.common.logging.internal.LoggerFactoryImpl")
            .getDeclaredConstructor().newInstance()
        factoryClass.getMethod("setInstance", factoryClass).invoke(null, factory)
    }

    /** Triggers the initializer above; later calls do nothing. */
    fun ensure() {}
}
