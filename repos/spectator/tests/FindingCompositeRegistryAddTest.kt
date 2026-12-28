// Spectator 1.10.12 — a counter from CompositeRegistry stops reporting to a registry that is added while two threads
// update it: SwapMeter.get() publishes the new version before the meter it resolves, so the slower thread's
// write of the meter it resolved before the add can overwrite the newer one, and the version no longer says so.
// In the library's package because CompositeRegistry's constructor is package-private.
package com.netflix.spectator.api

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCompositeRegistryAddTest {
    private lateinit var composite: CompositeRegistry
    private lateinit var r1: DefaultRegistry
    private lateinit var r2: DefaultRegistry
    private lateinit var r3: DefaultRegistry
    private lateinit var id: Id
    private lateinit var counter: Counter

    /**
     * Builds the registries inside the checked execution: CompositeRegistry and AbstractRegistry create lambdas in
     * their constructors, and lambdas created in the test constructor break the experimental checker's replays (L16).
     * The counter is taken while the composite holds r1 only; r2 is added afterwards, so the counter's next update
     * has to resolve again (composite version 2 > the counter's version 1).
     */
    @Operation fun setup() {
        val clock = ManualClock()
        composite = CompositeRegistry(clock)
        r1 = DefaultRegistry(clock, UnsetRegistryConfig())
        r2 = DefaultRegistry(clock, UnsetRegistryConfig())
        r3 = DefaultRegistry(clock, UnsetRegistryConfig())
        id = composite.createId("requests")
        composite.add(r1)
        counter = composite.counter(id)
        composite.add(r2)
    }

    @Operation fun inc() = counter.increment()
    @Operation fun addR3() = composite.add(r3)

    /** Increments once and returns how much the count of each registry moved, e.g. `r1+1 r2+1 r3+1`. */
    @Operation fun incDelta(): String {
        val b1 = count(r1); val b2 = count(r2); val b3 = count(r3)
        counter.increment()
        return "r1+${count(r1) - b1} r2+${count(r2) - b2} r3+${count(r3) - b3}"
    }

    private fun count(r: Registry): Long = r.counter(id).count()

    // Two increments race with the add of r3. The increment after the parallel part comes after the add,
    // so it has to reach all three registries: `r1+1 r2+1 r3+1`.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCompositeRegistryAddTest::setup) }
                parallel {
                    thread { actor(FindingCompositeRegistryAddTest::inc) }
                    thread { actor(FindingCompositeRegistryAddTest::addR3); actor(FindingCompositeRegistryAddTest::inc) }
                }
                post { actor(FindingCompositeRegistryAddTest::incDelta) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}
