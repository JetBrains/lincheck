// spring-cloud-alibaba 2025.1.0.0 (spring-cloud-starter-alibaba-nacos-discovery) — NacosServiceManager, the holder of
// the one NamingService that NacosServiceRegistry, NacosWatch and the discovery clients share. getNamingService()
// builds it lazily by double-checked locking on a volatile field (NacosServiceManager.java:44-49, 86-95);
// nacosServiceShutDown() shuts it down and clears the field (lines 115-119). The shutdown runs on context close
// (NacosServiceRegistry.close, NacosServiceRegistry.java:118-125) and on a discovery-info change
// (NacosAutoServiceRegistration.restart, NacosAutoServiceRegistration.java:110-117) while other threads keep calling
// getNamingService() — the graceful shutdown even waits for in-flight requests after it (NacosGracefulShutdownDelegate).
// Collaborators: the naming service is the stateless fake of FakeNacosNamingService.kt (nacos-api's NamingFactory
// instantiates it by name); the discovery properties return empty Nacos properties instead of reading a Spring
// Environment (getNacosProperties is only the argument of the factory call).
import com.alibaba.cloud.nacos.NacosDiscoveryProperties
import com.alibaba.cloud.nacos.NacosServiceManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Properties

/** Discovery properties without a Spring Environment: the factory gets empty Nacos properties. */
class FixedDiscoveryProperties : NacosDiscoveryProperties() {
    override fun getNacosProperties(): Properties = Properties()
}

/**
 * NamingFactory looks the naming service class up and calls its constructor reflectively (NamingFactory.java:57-59 in
 * nacos-api 3.1.1). That reflection runs as ignored sections: it touches only JDK reflection caches, never the
 * manager, and on JDK 17 its 16th call would generate an accessor class inside an execution.
 */
fun LincheckSettings.ignoreReflectiveFactory(): LincheckSettings = apply {
    modelChecking {
        addGuarantee(forClasses { it == "java.lang.Class" }.methods("forName", "getConstructor").ignore())
        addGuarantee(forClasses { it == "java.lang.reflect.Constructor" }.methods("newInstance").ignore())
    }
}

/** The operations of every NacosServiceManager test. */
abstract class ServiceManagerOps {
    private val manager = NacosServiceManager().also { it.setNacosDiscoveryProperties(FixedDiscoveryProperties()) }

    /** What the registry and the discovery clients do before every naming call. */
    protected fun doGet(): String = if (manager.getNamingService() == null) "null" else "service"

    protected fun doShutdown() = manager.nacosServiceShutDown()

    companion object {
        init {
            // Class initialisation and the first reflective lookup before the model checker starts.
            val m = NacosServiceManager()
            m.setNacosDiscoveryProperties(FixedDiscoveryProperties())
            check(m.getNamingService() != null)
            m.nacosServiceShutDown()
            check(m.getNamingService() != null)
        }
    }
}

class NacosServiceManagerTest : ServiceManagerOps() {
    @Operation fun get(): String = doGet()
    @Operation fun shutdown() = doShutdown()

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
    }.ignoreReflectiveFactory()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
