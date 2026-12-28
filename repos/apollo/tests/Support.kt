// Test fixtures shared by the apollo-client tests.
//
// The client builds its collaborators through the static ApolloInjector (Guice behind a ServiceLoader SPI).
// The tests replace it, through the same SPI, by HuntInjector: it returns a real ConfigUtil built once before the run
// and a PropertiesFactory that returns new java.util.Properties, as DefaultPropertiesFactory does when
// apollo.property.order.enable is false (the default). Everything else is delegated to the real DefaultInjector.
// Tracer events go to a NullMessageProducer through HuntMessageProducerManager (same SPI mechanism), so no monitor
// machinery runs inside the scenarios.
import com.ctrip.framework.apollo.build.ApolloInjector
import com.ctrip.framework.apollo.core.utils.PropertiesUtil
import com.ctrip.framework.apollo.enums.ConfigSourceType
import com.ctrip.framework.apollo.internals.ConfigRepository
import com.ctrip.framework.apollo.internals.DefaultInjector
import com.ctrip.framework.apollo.internals.Injector
import com.ctrip.framework.apollo.internals.RepositoryChangeListener
import com.ctrip.framework.apollo.tracer.Tracer
import com.ctrip.framework.apollo.tracer.internals.NullMessageProducer
import com.ctrip.framework.apollo.tracer.spi.MessageProducer
import com.ctrip.framework.apollo.tracer.spi.MessageProducerManager
import com.ctrip.framework.apollo.util.ConfigUtil
import com.ctrip.framework.apollo.util.factory.PropertiesFactory
import java.util.Properties

class HuntPropertiesFactory : PropertiesFactory {
    override fun getPropertiesInstance(): Properties = Properties()
}

class HuntInjector : Injector {
    private val configUtil = ConfigUtil()
    private val propertiesFactory = HuntPropertiesFactory()

    @Volatile private var fallback: DefaultInjector? = null

    private fun fallback(): DefaultInjector {
        var f = fallback
        if (f == null) {
            synchronized(this) {
                f = fallback
                if (f == null) { f = DefaultInjector(); fallback = f }
            }
        }
        return f!!
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any?> getInstance(clazz: Class<T>): T = when (clazz) {
        ConfigUtil::class.java -> configUtil as T
        PropertiesFactory::class.java -> propertiesFactory as T
        else -> fallback().getInstance(clazz)
    }

    override fun <T : Any?> getInstance(clazz: Class<T>, name: String?): T = fallback().getInstance(clazz, name)

    override fun getOrder(): Int = Int.MIN_VALUE
}

class HuntMessageProducerManager : MessageProducerManager {
    private val producer = NullMessageProducer()
    override fun getProducer(): MessageProducer = producer
    override fun getOrder(): Int = Int.MIN_VALUE
}

/** Initialises the client's static singletons (injector, tracer, Foundation, java.util.Date) before any run. */
object Warmup {
    init {
        System.setProperty("app.id", "hunt")
        ApolloInjector.getInstance(ConfigUtil::class.java).appId
        ApolloInjector.getInstance(PropertiesFactory::class.java)
        Tracer.logEvent("hunt", "warmup")
        PropertiesUtil.toString(props("warm", "up"))
    }

    fun ensure() {}
}

fun props(key: String, value: String): Properties = Properties().also { it.setProperty(key, value) }

/** A repository that holds one fixed snapshot: the tests deliver changes by calling onRepositoryChange directly. */
class FixedConfigRepository(private val initial: Properties) : ConfigRepository {
    override fun getConfig(): Properties = initial
    override fun setUpstreamRepository(upstreamConfigRepository: ConfigRepository?) {}
    override fun addChangeListener(listener: RepositoryChangeListener?) {}
    override fun removeChangeListener(listener: RepositoryChangeListener?) {}
    override fun getSourceType(): ConfigSourceType = ConfigSourceType.REMOTE
}
