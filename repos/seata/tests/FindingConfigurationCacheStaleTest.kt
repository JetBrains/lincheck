// seata-config-core 2.6.0 — org.apache.seata.config.ConfigurationCache: a configuration change that arrives while
// another thread loads the same key into the cache is lost, and the cache keeps serving the old value.
//
// ConfigurationFactory.buildConfiguration (ConfigurationFactory.java:172-179) wraps every configuration in
// ConfigurationCache.proxy, so all Seata configuration reads go through it. On a miss the proxy handler
// (ConfigurationCache.java:79-97) registers itself as listener, reads the value from the configuration
// (`method.invoke`, line 92) and then stores it (`CONFIG_CACHE.put`, line 96). A change event
// (onProcessEvent -> onChangeEvent, lines 48-72) stores the new value with its own put (line 60 or 64). The read and
// the put of the loader are not atomic with respect to the event: when the event runs in between, the loader
// overwrites the new value with the one it read before the change.
//
// The fake configuration is a minimal AbstractConfiguration whose value the change() operation replaces before it
// delivers the change event to the cache, like FileConfiguration's listener (FileConfiguration.java:398-410). The
// cache's static state (CONFIG_CACHE) is cleared by setUp() with the library's ConfigurationCache.clear(), as the
// upstream tests do; the static DATA_ID_CACHED set already holds KEY from the warm-up, so the handler does not call
// addConfigListener during the run (the fake ignores it anyway).
//
// Run with HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647": the proxy calls the configuration through
// Method.invoke, and JDK 17's reflection inflation would otherwise change the code between replays.
import org.apache.seata.config.AbstractConfiguration
import org.apache.seata.config.Configuration
import org.apache.seata.config.ConfigurationCache
import org.apache.seata.config.ConfigurationChangeEvent
import org.apache.seata.config.ConfigurationChangeListener
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A configuration source that holds one value for every key; change() in the test replaces it. */
class FakeConfiguration(@Volatile var value: String?) : AbstractConfiguration() {
    override fun getTypeName(): String = "fake"
    override fun getLatestConfig(dataId: String?, defaultValue: String?, timeoutMills: Long): String? = value ?: defaultValue
    override fun putConfig(dataId: String?, content: String?, timeoutMills: Long): Boolean = false
    override fun putConfigIfAbsent(dataId: String?, content: String?, timeoutMills: Long): Boolean = false
    override fun removeConfig(dataId: String?, timeoutMills: Long): Boolean = false
    override fun addConfigListener(dataId: String?, listener: ConfigurationChangeListener?) {}
    override fun removeConfigListener(dataId: String?, listener: ConfigurationChangeListener?) {}
    override fun getConfigListeners(dataId: String?): MutableSet<ConfigurationChangeListener>? = null
}

const val CACHE_KEY = "hunt.stale.key"

class FindingConfigurationCacheStaleTest {
    private var source: FakeConfiguration? = null
    private var config: Configuration? = null

    @Operation fun setUp() {
        ConfigurationCache.clear()
        val s = FakeConfiguration("v1")
        source = s
        config = ConfigurationCache.getInstance().proxy(s)
    }

    /** Read the key through the cache, as every Seata component does with ConfigurationFactory.getInstance(). */
    @Operation fun get(): String? = config!!.getConfig(CACHE_KEY)

    /** The configuration center changes the key to "v2" and notifies its listener, the cache. */
    @Operation fun change() {
        source!!.value = "v2"
        ConfigurationCache.getInstance().onProcessEvent(ConfigurationChangeEvent(CACHE_KEY, "v2"))
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(FindingConfigurationCacheStaleTest::setUp) }
                parallel {
                    thread { actor(FindingConfigurationCacheStaleTest::get) }
                    thread { actor(FindingConfigurationCacheStaleTest::change) }
                }
                post { actor(FindingConfigurationCacheStaleTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Load the classes, generate the proxy class and put CACHE_KEY into the static DATA_ID_CACHED set.
        init {
            val warm = ConfigurationCache.getInstance().proxy(FakeConfiguration("v0"))
            warm.getConfig(CACHE_KEY)
            ConfigurationCache.getInstance().onProcessEvent(ConfigurationChangeEvent(CACHE_KEY, "v1"))
            ConfigurationCache.clear()
        }
    }
}
