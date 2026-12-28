// Retrofit 3.0.0 — retrofit2.Retrofit.loadServiceMethod: the memoizer that parses the annotations of a service
// method once, using a per-method lock object put into a ConcurrentHashMap (Retrofit.java:214-263). Concurrent
// callers of a valid method must all get the one parsed model; callers of a method that cannot be parsed must all
// see the parsing exception (CHANGELOG 2.11.0). Every invocation uses a fresh Retrofit, so a fresh cache.
package retrofit2

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference

/** The operations, shared with the minimized finding test. */
abstract class ServiceMethodCacheBase {
    private val retrofit: Retrofit = Fixture.base.newBuilder().build()
    private val good: Method = Fixture.good
    private val bad: Method = Fixture.bad
    private val firstModel = AtomicReference<Any?>()

    /** What the caller of the service method observes: the model, or the exception it gets. */
    private fun load(m: Method): String = try {
        val model = retrofit.loadServiceMethod(TestService::class.java, m)
        val previous = firstModel.compareAndExchange(null, model)
        if (previous == null || previous === model) "model" else "a second model"
    } catch (e: IllegalArgumentException) {
        "IllegalArgumentException"
    } catch (e: ClassCastException) {
        "ClassCastException"
    }

    protected fun doGood() = load(good)
    protected fun doBad() = load(bad)
}

class ServiceMethodCacheTest : ServiceMethodCacheBase() {
    @Operation fun good() = doGood()
    @Operation fun bad() = doBad()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 500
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
