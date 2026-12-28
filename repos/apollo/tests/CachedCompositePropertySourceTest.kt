// apollo-client 2.5.0 — CachedCompositePropertySource, the Spring property source that holds Apollo's namespaces
// when apollo.property.names.cache.enable is true (PropertySourcesProcessor.java:99-100,
// ApolloApplicationContextInitializer.java:145-146). getPropertyNames() caches the union of the names of its sources
// in a volatile field with a check-then-set (CachedCompositePropertySource.java:37-43); onChange(), the config change
// listener it registers on every Apollo source, clears it (line 64).
//
// The source is a test EnumerablePropertySource that publishes an immutable snapshot of names through a volatile
// field, as ConfigPropertySource does through DefaultConfig's AtomicReference<Properties>. A ConfigPropertySource
// cannot be used here: adding one registers the composite as a listener on the Config, and the Config notifies its
// listeners on a thread pool (AbstractConfig.java:496-513). update() therefore publishes the new snapshot and then
// calls onChange(), as the Config's notification thread does after the Config has been updated.
import com.ctrip.framework.apollo.model.ConfigChangeEvent
import com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.core.env.EnumerablePropertySource
import java.util.Collections

/** A property source whose key set is replaced as a whole, like a Config's properties snapshot. */
class SnapshotPropertySource(name: String) : EnumerablePropertySource<String>(name, "snapshot") {
    @Volatile var keys: Array<String> = arrayOf("a")

    override fun getPropertyNames(): Array<String> = keys

    override fun getProperty(name: String): Any? {
        for (k in keys) if (k == name) return "v"
        return null
    }
}

/** Sorted, comma-separated rendering of a names array, without Kotlin collection helpers. */
fun render(names: Array<String>): String {
    val sorted = java.util.TreeSet<String>()
    for (n in names) sorted.add(n)
    val sb = StringBuilder()
    for (n in sorted) { if (sb.isNotEmpty()) sb.append(','); sb.append(n) }
    return sb.toString()
}

fun snapshotOf(v: Int): Array<String> = when (v) {
    2 -> arrayOf("a", "b")
    3 -> arrayOf("a", "c")
    else -> arrayOf("a")
}

@Param(name = "v", gen = IntGen::class, conf = "2:3")
class CachedCompositePropertySourceTest {
    init { Warmup.ensure() }

    private val source = SnapshotPropertySource("application")
    private val composite = CachedCompositePropertySource("ApolloPropertySources").also { it.addPropertySource(source) }

    /** Spring (e.g. Boot's configuration-property binding) enumerates the property names. */
    @Operation fun names(): String = render(composite.propertyNames)

    /** A new release of the namespace with the key set of snapshot v, then the change notification. */
    @Operation fun update(@Param(name = "v") v: Int) {
        source.keys = snapshotOf(v)
        composite.onChange(ConfigChangeEvent("hunt", "application", Collections.emptyMap()))
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
