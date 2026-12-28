// Helpers shared by the Spectator tests. In the library's package because CompositeRegistry's constructor
// is package-private.
package com.netflix.spectator.api

import com.netflix.spectator.impl.StepDouble
import com.netflix.spectator.impl.StepLong

/** Registry configuration with every key unset: the defaults, without `Config.defaultConfig()`'s system properties. */
class UnsetRegistryConfig : RegistryConfig {
    override fun get(k: String): String? = null
}

/**
 * Runs the class initialisers the tests reach (slf4j's logger factory, `ArrayTagSet.EMPTY` and its cached hash,
 * the field updaters of the step values, `String.format` of the type-error message) once, before the checker starts,
 * so that no explored execution performs them. Called from the companion objects of the test classes.
 */
fun spectatorWarmup() {
    val clock = ManualClock()
    val r1 = DefaultRegistry(clock, UnsetRegistryConfig())
    val r2 = DefaultRegistry(clock, UnsetRegistryConfig())
    val id = r1.createId("warmup")
    id.hashCode()
    r1.counter(id).increment()
    r1.distributionSummary(id).record(1L)   // type conflict: logTypeError, propagate, logging
    r1.get(id)
    r1.reset()
    val composite = CompositeRegistry(clock)
    composite.add(r1)
    val c = composite.counter(id)
    composite.add(r2)
    c.increment()
    composite.remove(r2)
    c.increment()
    StepLong(0L, clock, 10L).also { it.incrementAndGet(0L); it.poll(10L) }
    StepDouble(0.0, clock, 10L).also { it.addAndGet(0L, 1.0); it.poll(10L) }
}
