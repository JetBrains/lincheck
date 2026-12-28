// Spectator 1.10.12 — CompositeRegistry and the SwapCounter it hands out (com.netflix.spectator.impl.SwapMeter):
// a counter obtained from the composite has to follow registries that are removed from or added to the composite.
// In the library's package because CompositeRegistry's constructor is package-private.
package com.netflix.spectator.api

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class CompositeRegistrySwapTest {
    private lateinit var composite: CompositeRegistry
    private lateinit var r1: DefaultRegistry
    private lateinit var r2: DefaultRegistry
    private lateinit var r3: DefaultRegistry
    private lateinit var id: Id
    private lateinit var counter: Counter

    /**
     * Builds the registries inside the checked execution (lambdas created in the test constructor break the
     * experimental checker's replays, L16). The counter is taken while the composite holds r1 only; r2 is added
     * afterwards, so the counter's next update has to resolve again.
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
    @Operation fun removeR2() = composite.remove(r2)

    /** Increments once and returns how much the count of each registry moved, e.g. `r1+1 r2+0 r3+0`. */
    @Operation fun incDelta(): String {
        val b1 = count(r1); val b2 = count(r2); val b3 = count(r3)
        counter.increment()
        return "r1+${count(r1) - b1} r2+${count(r2) - b2} r3+${count(r3) - b3}"
    }

    private fun count(r: Registry): Long = r.counter(id).count()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            // r2 is removed while the other thread's update is resolving: the update after the parallel part
            // must not reach r2 (`r1+1 r2+0 r3+0`).
            addCustomScenario {
                initial { actor(CompositeRegistrySwapTest::setup) }
                parallel {
                    thread { actor(CompositeRegistrySwapTest::inc) }
                    thread { actor(CompositeRegistrySwapTest::removeR2); actor(CompositeRegistrySwapTest::inc) }
                }
                post { actor(CompositeRegistrySwapTest::incDelta) }
            }
            // Both threads update while the composite changes: the update after the parallel part reaches r1, r2, r3.
            addCustomScenario {
                initial { actor(CompositeRegistrySwapTest::setup) }
                parallel {
                    thread { actor(CompositeRegistrySwapTest::addR3); actor(CompositeRegistrySwapTest::inc) }
                    thread { actor(CompositeRegistrySwapTest::inc); actor(CompositeRegistrySwapTest::inc) }
                }
                post { actor(CompositeRegistrySwapTest::incDelta) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}
