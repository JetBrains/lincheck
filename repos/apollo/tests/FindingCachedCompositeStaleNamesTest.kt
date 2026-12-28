// apollo-client 2.5.0 — CachedCompositePropertySource keeps the property names of the previous release.
// getPropertyNames() (CachedCompositePropertySource.java:37-43) reads the volatile cache `names`; when it is null it
// computes the names from the sources and stores them with a volatile write. A change whose notification
// (onChange(), line 64: names = null) runs between the computation and the store is lost: the store puts back the
// names of the old release, and every later call returns them until the next change.
// Same fixture as CachedCompositePropertySourceTest (see there why the source is a SnapshotPropertySource).
import com.ctrip.framework.apollo.model.ConfigChangeEvent
import com.ctrip.framework.apollo.spring.config.CachedCompositePropertySource
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections

class FindingCachedCompositeStaleNamesTest {
    init { Warmup.ensure() }

    private val source = SnapshotPropertySource("application")
    private val composite = CachedCompositePropertySource("ApolloPropertySources").also { it.addPropertySource(source) }

    @Operation fun names(): String = render(composite.propertyNames)

    @Operation fun update(v: Int) {
        source.keys = snapshotOf(v)
        composite.onChange(ConfigChangeEvent("hunt", "application", Collections.emptyMap()))
    }

    // The namespace holds key a; the reader enumerates the names while a release adds key b.
    // Sequentially the final enumeration returns "a,b" whatever the order of the parallel part.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCachedCompositeStaleNamesTest::names) }
                    thread { actor(FindingCachedCompositeStaleNamesTest::update, 2) }
                }
                post { actor(FindingCachedCompositeStaleNamesTest::names) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
