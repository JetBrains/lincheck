// Retrofit 3.0.0 — Retrofit.loadServiceMethod, the two races the memoizer is built for, as custom scenarios
// (the random ServiceMethodCacheTest is too slow for the checkers): two concurrent first callers of a valid
// method get the one parsed model, and two concurrent callers of a method that cannot be parsed both see the
// parsing exception — the case fixed in 2.11.0 and checked upstream by
// RetrofitTest.annotationParsingFailureObservedByWaitingThreads.
package retrofit2

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ServiceMethodCacheRacesTest : ServiceMethodCacheBase() {
    @Operation fun good() = doGood()
    @Operation fun bad() = doBad()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ServiceMethodCacheRacesTest::good) }
                    thread { actor(ServiceMethodCacheRacesTest::good) }
                }
                post { actor(ServiceMethodCacheRacesTest::good) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ServiceMethodCacheRacesTest::bad) }
                    thread { actor(ServiceMethodCacheRacesTest::bad) }
                }
                post { actor(ServiceMethodCacheRacesTest::bad) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
