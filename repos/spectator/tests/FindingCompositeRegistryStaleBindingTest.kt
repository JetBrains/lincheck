// Verifier's test. Spectator 1.10.12 — the race of FindingCompositeRegistryAddTest, followed by more updates:
// after the race every update misses r3, not only the next one, and only the next change of the composite
// (here add(r4)) makes the counter resolve again. In the library's package because CompositeRegistry's constructor
// is package-private.
package com.netflix.spectator.api

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCompositeRegistryStaleBindingTest {
    private lateinit var composite: CompositeRegistry
    private lateinit var r1: DefaultRegistry
    private lateinit var r2: DefaultRegistry
    private lateinit var r3: DefaultRegistry
    private lateinit var r4: DefaultRegistry
    private lateinit var id: Id
    private lateinit var counter: Counter

    /** Built inside the run, as in FindingCompositeRegistryAddTest (L16). The counter is bound to r1, then r2 is added. */
    @Operation fun setup() {
        val clock = ManualClock()
        composite = CompositeRegistry(clock)
        r1 = DefaultRegistry(clock, UnsetRegistryConfig())
        r2 = DefaultRegistry(clock, UnsetRegistryConfig())
        r3 = DefaultRegistry(clock, UnsetRegistryConfig())
        r4 = DefaultRegistry(clock, UnsetRegistryConfig())
        id = composite.createId("requests")
        composite.add(r1)
        counter = composite.counter(id)
        composite.add(r2)
    }

    @Operation fun inc() = counter.increment()
    @Operation fun addR3() = composite.add(r3)
    @Operation fun addR4() = composite.add(r4)

    /** Increments once and returns how much the count of each registry moved, e.g. `r1+1 r2+1 r3+1 r4+0`. */
    @Operation fun incDelta(): String {
        val b1 = count(r1); val b2 = count(r2); val b3 = count(r3); val b4 = count(r4)
        counter.increment()
        return "r1+${count(r1) - b1} r2+${count(r2) - b2} r3+${count(r3) - b3} r4+${count(r4) - b4}"
    }

    private fun count(r: Registry): Long = r.counter(id).count()

    // Sequentially the two updates after the parallel part reach r1, r2, r3, and the one after add(r4) all four.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCompositeRegistryStaleBindingTest::setup) }
                parallel {
                    thread { actor(FindingCompositeRegistryStaleBindingTest::inc) }
                    thread {
                        actor(FindingCompositeRegistryStaleBindingTest::addR3)
                        actor(FindingCompositeRegistryStaleBindingTest::inc)
                    }
                }
                post {
                    actor(FindingCompositeRegistryStaleBindingTest::incDelta)
                    actor(FindingCompositeRegistryStaleBindingTest::incDelta)
                    actor(FindingCompositeRegistryStaleBindingTest::addR4)
                    actor(FindingCompositeRegistryStaleBindingTest::incDelta)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}
