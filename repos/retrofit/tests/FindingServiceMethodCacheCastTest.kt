// Retrofit 3.0.0 — Retrofit.loadServiceMethod: a caller that waited on another caller's parsing lock casts the
// map value to ServiceMethod although it can be a third caller's lock (Retrofit.java:254-260), so it gets a
// ClassCastException instead of the parsing exception that CHANGELOG 2.11.0 promises to every caller.
// One thread calls a service method that cannot be parsed twice, the other once.
package retrofit2

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingServiceMethodCacheCastTest : ServiceMethodCacheBase() {
    @Operation fun bad() = doBad()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingServiceMethodCacheCastTest::bad); actor(FindingServiceMethodCacheCastTest::bad) }
                    thread { actor(FindingServiceMethodCacheCastTest::bad) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
