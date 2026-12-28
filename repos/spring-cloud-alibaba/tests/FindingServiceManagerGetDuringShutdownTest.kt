// spring-cloud-alibaba 2025.1.0.0 — NacosServiceManager: getNamingService() while nacosServiceShutDown() runs.
// The naming service exists (built by the initial get); one thread asks for it, as NacosServiceRegistry and
// NacosServiceDiscovery do before every naming call, while another shuts it down, as NacosServiceRegistry.close()
// does on context close or on a discovery-info change. getNamingService() reads the volatile field twice
// (NacosServiceManager.java:45 and 48): when the shutdown clears it (line 118) between the two reads, the caller gets
// null. Sequentially every get returns a service: the old one before the shutdown, a new one after it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingServiceManagerGetDuringShutdownTest : ServiceManagerOps() {
    @Operation fun get(): String = doGet()
    @Operation fun shutdown() = doShutdown()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingServiceManagerGetDuringShutdownTest::get) }
                parallel {
                    thread { actor(FindingServiceManagerGetDuringShutdownTest::get) }
                    thread { actor(FindingServiceManagerGetDuringShutdownTest::shutdown) }
                }
                post { actor(FindingServiceManagerGetDuringShutdownTest::get) }
            }
        }
    }.ignoreReflectiveFactory()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
