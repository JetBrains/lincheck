// dropwizard/metrics 4.2.40 — MetricRegistry: a ConcurrentHashMap of metrics plus listener notifications.
// Every access is volatile, CAS or lock based (ConcurrentHashMap, CopyOnWriteArrayList), so these tests
// look for plain interleaving bugs in the check-then-act sequences built on top of the map.
import com.codahale.metrics.MetricRegistry
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val METRIC = "hits"

/**
 * MetricRegistry.counter(name) is get, then putIfAbsent, then get again (getOrAdd, MetricRegistry.java:515-530).
 * Two threads ask for the same counter while a third removes it.
 * The Javadoc of counter(): "Return the Counter registered under this name; or create and register
 * a new Counter if none is registered." — sequentially it never throws here.
 */
class MetricRegistryGetOrAddVsRemoveTest {
    private val registry = MetricRegistry()

    init {
        // Lets the registry allocate its hash table before the scenario; the registry is empty again afterwards.
        registry.counter("warm-up")
        registry.remove("warm-up")
    }

    @Operation
    fun counter(): String =
        try {
            registry.counter(METRIC)
            "a Counter"
        } catch (e: IllegalArgumentException) {
            e.message ?: "IllegalArgumentException"
        }

    @Operation
    fun remove(): Boolean = registry.remove(METRIC)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(MetricRegistryGetOrAddVsRemoveTest::counter) }
                    thread { actor(MetricRegistryGetOrAddVsRemoveTest::counter) }
                    thread { actor(MetricRegistryGetOrAddVsRemoveTest::remove) }
                }
            }
        }
    }

    private fun warmUp() {
        counter()
        remove()
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * A registry registered inside another one is mirrored into it by a listener
 * (MetricRegistry.register, MetricRegistry.java:107-160): every metric "hits" of the child appears in the
 * parent as "child.hits". register() and remove() change the child's map first and notify the listeners
 * afterwards (164-166, 360-362), without a common lock.
 *
 * Scenario 1: the counter exists; one thread removes it while another asks for it again.
 * Scenario 2: one thread creates the counter while another removes it.
 * Afterwards, in every sequential order, the counter is either in both registries or in neither.
 */
class MetricRegistryChildMirrorTest {
    private val parent = MetricRegistry()
    private val child = MetricRegistry()

    init {
        parent.register("child", child)
        // Lets both registries allocate their hash tables before the scenario; both are empty again afterwards.
        child.counter("warm-up")
        child.remove("warm-up")
    }

    @Operation
    fun counter(): String =
        try {
            child.counter(METRIC)
            "a Counter"
        } catch (e: IllegalArgumentException) {
            e.message ?: "IllegalArgumentException"
        }

    @Operation
    fun remove(): Boolean = child.remove(METRIC)

    @Operation
    fun mirrored(): String {
        val inChild = child.getMetrics().containsKey(METRIC)
        val inParent = parent.getMetrics().containsKey("child.hits")
        return if (inChild) {
            if (inParent) "in child and in parent" else "in child, NOT in parent"
        } else {
            if (inParent) "NOT in child, in parent" else "in neither"
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(MetricRegistryChildMirrorTest::counter) }
                parallel {
                    thread { actor(MetricRegistryChildMirrorTest::remove) }
                    thread { actor(MetricRegistryChildMirrorTest::counter) }
                }
                post { actor(MetricRegistryChildMirrorTest::mirrored) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(MetricRegistryChildMirrorTest::counter) }
                    thread { actor(MetricRegistryChildMirrorTest::remove) }
                }
                post { actor(MetricRegistryChildMirrorTest::mirrored) }
            }
        }
    }

    private fun warmUp() {
        counter()
        mirrored()
        remove()
        mirrored()
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
