// Micrometer 1.18.0 — AbstractCompositeMeter.add(registry), the step of CompositeMeterRegistry.add(registry) that
// links an existing composite meter to its child in the new registry, called directly (the full path through
// CompositeMeterRegistry.add crashes the event-structure checker, see FindingCompositeChildrenPublicationTest).
// The new children map is published through a plain field; an increment that reads the new map before its
// contents can meet the new key without its value (jmm: NullPointerException in CompositeCounter.increment)
// or skip a child that was in the composite all along.
// In this package because CompositeMeter and AbstractCompositeMeter are package-private.
package io.micrometer.core.instrument.composite

import io.micrometer.core.instrument.Clock
import io.micrometer.core.instrument.config.validate.Validated
import io.micrometer.core.instrument.simple.CountingMode
import io.micrometer.core.instrument.simple.SimpleConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.logging.Level
import java.util.logging.Logger

class FindingCompositeChildrenDirectAddTest {
    companion object {
        private val rootLogger: Logger = Logger.getLogger("")

        // java.util.logging off and class initialisers run once here, before Lincheck starts (as MicrometerWarmUp).
        init {
            rootLogger.level = Level.OFF
            FindingCompositeChildrenDirectAddTest().apply { addR2(); inc(); check(r1Count() == 1.0) }
        }
    }

    private val clock = object : Clock {
        override fun wallTime(): Long = 0
        override fun monotonicTime(): Long = 0
    }
    private val config = object : SimpleConfig {
        override fun get(key: String): String? = null
        override fun mode(): CountingMode = CountingMode.CUMULATIVE
        override fun validate(): Validated<*> = Validated.none<Any>()
    }
    private val r1 = SimpleMeterRegistry(config, clock)
    private val r2 = SimpleMeterRegistry(config, clock)
    private val composite = CompositeMeterRegistry(clock).add(r1)

    /** The composite counter `c`, created with its child in r1. */
    private val counter = composite.counter("c")
    private val r1Counter = r1.counter("c")

    // r2 holds its counter `c` already, so add(r2) only looks it up and links it into the composite counter.
    init { r2.counter("c") }

    @Operation fun addR2() { (counter as CompositeMeter).add(r2) }
    @Operation fun inc() { counter.increment() }
    @Operation fun r1Count(): Double = r1Counter.count()

    // r1 is a child from the start, so after one increment its counter is 1 in every order.
    private fun options() = LincheckSettings {
        modelChecking {
            // Same workaround as ignoreIdentityHashMapNullKey() in Support.kt (that file is in the default package).
            addGuarantee(forClasses { it == "java.util.IdentityHashMap" }.methods("maskNull", "unmaskNull").ignore())
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCompositeChildrenDirectAddTest::addR2) }
                    thread { actor(FindingCompositeChildrenDirectAddTest::inc) }
                }
                post { actor(FindingCompositeChildrenDirectAddTest::r1Count) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
