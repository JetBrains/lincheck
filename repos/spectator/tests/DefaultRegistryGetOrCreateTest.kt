// Spectator 1.10.12 — AbstractRegistry.getOrCreate (through DefaultRegistry): a counter and a distribution summary
// created concurrently under one id, and creation racing with reset(). Compare the first run's F67
// (Dropwizard MetricRegistry.getOrAdd re-reads the map after a lost registration race).
package com.netflix.spectator.api

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DefaultRegistryGetOrCreateTest {
    private lateinit var registry: DefaultRegistry
    private lateinit var id: Id

    /**
     * Builds the registry inside the checked execution: AbstractRegistry creates lambdas in its constructor, and
     * lambdas created in the test constructor break the experimental checker's replays (L16).
     */
    @Operation fun setup() {
        registry = DefaultRegistry(ManualClock(), UnsetRegistryConfig())
        id = registry.createId("requests")
    }

    @Operation fun counterInc() = registry.counter(id).increment()
    @Operation fun summaryRecord() = registry.distributionSummary(id).record(1L)
    @Operation fun reset() = registry.reset()

    /** Type and count of the meter registered under the id. */
    @Operation fun state(): String = when (val m = registry.get(id)) {
        null -> "none"
        is Counter -> "counter:${m.count()}"
        is DistributionSummary -> "summary:${m.count()}"
        else -> m.javaClass.simpleName
    }

    private fun options() = LincheckSettings {
        modelChecking {
            // The losing type builds its warning with String.format, whose parser loops over the 50-character
            // format string: above the default loop bound of 50 (Lincheck defect L32).
            loopDetection { loopBound = 1000 }
        }
        // A first version with 10 000 invocations and the type-conflict scenario first timed out under all three
        // checkers (logs in out/logs/v1-timeout/).
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            // A registered counter, a counter update racing with reset(), then another update: no type conflict.
            addCustomScenario {
                initial { actor(DefaultRegistryGetOrCreateTest::setup); actor(DefaultRegistryGetOrCreateTest::counterInc) }
                parallel {
                    thread { actor(DefaultRegistryGetOrCreateTest::counterInc) }
                    thread { actor(DefaultRegistryGetOrCreateTest::reset); actor(DefaultRegistryGetOrCreateTest::counterInc) }
                }
                post { actor(DefaultRegistryGetOrCreateTest::state) }
            }
            // Type conflict: exactly one of the two types is registered and counts its own update.
            addCustomScenario {
                initial { actor(DefaultRegistryGetOrCreateTest::setup) }
                parallel {
                    thread { actor(DefaultRegistryGetOrCreateTest::counterInc) }
                    thread { actor(DefaultRegistryGetOrCreateTest::summaryRecord) }
                }
                post { actor(DefaultRegistryGetOrCreateTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}
