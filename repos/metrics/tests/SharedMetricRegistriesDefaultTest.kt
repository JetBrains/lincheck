// dropwizard/metrics 4.2.40 — SharedMetricRegistries: the default shared registry.
//
// setDefault(name, registry) first publishes the NAME with a CAS on `defaultRegistryName`
// (SharedMetricRegistries.java:73) and only then adds the REGISTRY under that name with putIfAbsent (74);
// tryGetDefault() / getDefault() read the name (100) and call getOrCreate(name) (102), which creates and
// adds a fresh registry when none is registered under the name yet (41-46).
//
// The class keeps its state in static fields, so every test instance resets it: the map through the public
// clear(), the default name through the package-private hook setDefaultRegistryName(..) ("Visible for
// testing") — that hook is the only reason for this file to live in the library's package. The hook is
// called once; each instance only stores null into the AtomicReference installed by it.
package com.codahale.metrics

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * One thread sets the default registry, another one asks for it; afterwards the default is read once more.
 * Sequentially the concurrent reader gets no default or the provided registry, and the final read always
 * returns the provided registry.
 */
class SharedMetricRegistriesDefaultTest {
    private val provided = MetricRegistry()

    init {
        DEFAULT_NAME.set(null)
        SharedMetricRegistries.clear()
    }

    @Operation
    fun setDefault(): String =
        try {
            which(SharedMetricRegistries.setDefault(NAME, provided))
        } catch (e: IllegalStateException) {
            "IllegalStateException"
        }

    @Operation
    fun tryGetDefault(): String = which(SharedMetricRegistries.tryGetDefault())

    private fun which(registry: MetricRegistry?): String =
        if (registry == null) {
            "no default"
        } else if (registry === provided) {
            "the provided registry"
        } else {
            "ANOTHER registry"
        }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(SharedMetricRegistriesDefaultTest::setDefault) }
                    thread { actor(SharedMetricRegistriesDefaultTest::tryGetDefault) }
                }
                post { actor(SharedMetricRegistriesDefaultTest::tryGetDefault) }
            }
        }
    }

    private fun warmUp() {
        setDefault()
        tryGetDefault()
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }

    companion object {
        private const val NAME = "app"
        private val DEFAULT_NAME = AtomicReference<String?>()

        init {
            SharedMetricRegistries.setDefaultRegistryName(DEFAULT_NAME)
        }
    }
}
