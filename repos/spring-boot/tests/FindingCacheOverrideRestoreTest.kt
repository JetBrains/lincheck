// Spring Boot 4.2.0 — SoftReferenceConfigurationPropertyCache.override(): every Binder.bind call enables the cache of
// each property source for the duration of the bind and closes the override afterwards to "restore previous cache
// settings". Each override saves the time-to-live it saw and close() writes it back, so two binds that overlap and
// close in the order they started (not nested) leave the cache enabled for good: the second close restores the
// "enabled" setting that the first bind had installed.
// The package gives access to the package-private class; the subclass replaces only the soft-reference value storage
// and the clock, exactly as the upstream unit test (SoftReferenceConfigurationPropertyCacheTests) does.
package org.springframework.boot.context.properties.source

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Instant
import java.util.function.Supplier
import java.util.function.UnaryOperator

/** The cache of a mutable property source (neverExpire = false), with caching disabled, as created by Spring Boot. */
private class TestPropertyCache : SoftReferenceConfigurationPropertyCache<Int>(false) {
    @Volatile private var stored: Int? = null

    override fun getValue(): Int? = stored

    override fun setValue(value: Int) {
        stored = value
    }

    override fun now(): Instant = Instant.EPOCH
}

class FindingCacheOverrideRestoreTest {
    private val cache = TestPropertyCache()

    /** One lookup: creates the value (1) on the first call; a refresh adds 1, a cache hit returns the same value. */
    private fun lookup(): Int = cache.get(Supplier { 0 }, UnaryOperator { v -> v + 1 })

    /** What `Binder.bind` does with each source: `try (CacheOverride o = caching.override()) { ...lookups... }`. */
    @Operation fun bind() {
        val override = cache.override()
        try {
            lookup()
        } finally {
            override.close()
        }
    }

    /** True iff caching is disabled: two lookups in a row both refresh the value. */
    @Operation fun cachingDisabled(): Boolean = lookup() != lookup()

    // Caching starts disabled (the default of a mutable source); two binds overlap; afterwards it must be disabled again.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCacheOverrideRestoreTest::cachingDisabled) }
                parallel {
                    thread { actor(FindingCacheOverrideRestoreTest::bind) }
                    thread { actor(FindingCacheOverrideRestoreTest::bind) }
                }
                post { actor(FindingCacheOverrideRestoreTest::cachingDisabled) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
