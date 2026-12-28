// Verifier's test. Retrofit 3.0.0 — Retrofit.loadServiceMethod with a parse that fails once: the first lookup of a
// call adapter throws (a factory with a transient error), every later one succeeds. One thread calls the valid
// method good() twice, the other once. Sequentially, the first call fails with IllegalArgumentException and the
// other two get the model. The waiting thread can instead cast the first thread's new lock to ServiceMethod
// (Retrofit.java:254-260) and get a ClassCastException for a method that parses fine.
package retrofit2

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.reflect.Type
import java.util.concurrent.atomic.AtomicBoolean

/** Throws on its first lookup only; afterwards it declines, so the default call adapter is used. */
class FailOnceCallAdapterFactory : CallAdapter.Factory() {
    private val failed = AtomicBoolean()

    override fun get(returnType: Type, annotations: Array<Annotation>, retrofit: Retrofit): CallAdapter<*, *>? {
        if (failed.compareAndSet(false, true)) throw IllegalStateException("transient failure")
        return null
    }
}

class FindingServiceMethodCacheTransientTest {
    private val retrofit: Retrofit =
        Fixture.base.newBuilder().addCallAdapterFactory(FailOnceCallAdapterFactory()).build()
    private val good = Fixture.good

    @Operation fun good(): String = try {
        retrofit.loadServiceMethod(TestService::class.java, good)
        "model"
    } catch (e: IllegalArgumentException) {
        "IllegalArgumentException"
    } catch (e: ClassCastException) {
        "ClassCastException"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingServiceMethodCacheTransientTest::good); actor(FindingServiceMethodCacheTransientTest::good) }
                    thread { actor(FindingServiceMethodCacheTransientTest::good) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
