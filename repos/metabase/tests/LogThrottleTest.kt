// metabase/metabase @94ab3cde — metabase.util.log.throttle/allow? (src/metabase/util/log/throttle.cljc:30-48):
// a lock-free read of the `state` atom on the fast path, then `swap-vals!` with the check repeated inside.
//
// Contract (lines 31-37): "Return `true` (and record the current time against `k`) if `k` has not fired within the
// last `interval-ms`, otherwise `false`. Thread-safe; at most one caller per interval is allowed through."
// With an interval of one hour, exactly the first call per key returns true within a run.
//
// The registry is global (defonce, lines 7-10); every test instance resets it to `{}`.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LogThrottleTest {
    companion object { init { Metabase.touch() } }

    init { Metabase.resetThrottleState() }

    @Operation fun allowA(): Boolean = Metabase.allowHourly(Metabase.KEY_A)
    @Operation fun allowB(): Boolean = Metabase.allowHourly(Metabase.KEY_B)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads race for the same key on an empty registry.
            addCustomScenario {
                parallel {
                    thread { actor(LogThrottleTest::allowA) }
                    thread { actor(LogThrottleTest::allowA) }
                }
                post { actor(LogThrottleTest::allowA) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
