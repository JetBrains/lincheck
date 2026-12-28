// Spring Boot 4.2.0 — the effect of FindingCacheOverrideRestoreTest on a real Binder, without Lincheck and without threads.
// The four cache-override calls run in one thread in the order of the classic trace (bind 1 opens, bind 2 opens,
// bind 1 closes, bind 2 closes); the control runs them nested (bind 2 closes first). Then the source is read once
// outside a bind (as Environment.getProperty does for a missing key through the attached source), a property is added
// to the mutable MapPropertySource, and a Map is bound. Expected in both cases: the new entry is bound.
import org.junit.Test
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertyCaching
import org.springframework.boot.context.properties.source.ConfigurationPropertyName
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources

class FindingCacheOverrideImpactTest {
    private fun bindAfterOverrides(overlapping: Boolean): String {
        val map = LinkedHashMap<String, Any>()
        map["app.map.a"] = "1"
        val propertySources = MutablePropertySources()
        propertySources.addFirst(MapPropertySource("app", map))
        val sources = ConfigurationPropertySources.from(propertySources)
        val binder = Binder(sources)
        val caching = ConfigurationPropertyCaching.get(sources)
        val mapType = Bindable.mapOf(String::class.java, String::class.java)
        val before = binder.bind("app.map", mapType).get()
        val o1 = caching.override()
        val o2 = caching.override()
        if (overlapping) {
            o1.close()
            o2.close()
        } else {
            o2.close()
            o1.close()
        }
        for (source in sources) {
            source.getConfigurationProperty(ConfigurationPropertyName.of("app.missing"))
        }
        map["app.map.b"] = "2"
        val after = binder.bind("app.map", mapType).get()
        return "before=$before after=$after"
    }

    @Test fun impact() {
        val nested = bindAfterOverrides(false)
        val overlapping = bindAfterOverrides(true)
        println("nested overrides:      $nested")
        println("overlapping overrides: $overlapping")
        check(nested.endsWith("after={a=1, b=2}")) { "control failed: $nested" }
        check(overlapping.endsWith("after={a=1, b=2}")) { "overlapping overrides lost app.map.b: $overlapping" }
    }
}
