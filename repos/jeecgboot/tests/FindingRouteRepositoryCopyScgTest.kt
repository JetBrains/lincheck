// Verifier's control for F3: the same scenario as FindingRouteRepositoryCopyTest, run on Spring Cloud Gateway's own
// org.springframework.cloud.gateway.route.InMemoryRouteDefinitionRepository (spring-cloud-gateway-server-webflux 5.0.2,
// lib/), whose getRouteDefinitions() JeecgBoot's MyInMemoryRouteDefinitionRepository copies verbatim.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.cloud.gateway.route.InMemoryRouteDefinitionRepository
import org.springframework.cloud.gateway.route.RouteDefinition
import reactor.core.publisher.Mono

class FindingRouteRepositoryCopyScgTest {
    private val repository = InMemoryRouteDefinitionRepository()

    @Operation
    fun save(id: Int) {
        val definition = RouteDefinition()
        definition.setId("route-$id")
        repository.save(Mono.just(definition)).subscribe()
    }

    @Operation
    fun routes(): String {
        val ids = StringBuilder()
        repository.getRouteDefinitions().subscribe { ids.append(it.id).append(';') }
        return ids.toString()
    }

    // Sequentially routes() returns "route-1;" or "route-1;route-2;".
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingRouteRepositoryCopyScgTest::save, 1) }
                parallel {
                    thread { actor(FindingRouteRepositoryCopyScgTest::routes) }
                    thread { actor(FindingRouteRepositoryCopyScgTest::save, 2) }
                }
                post { actor(FindingRouteRepositoryCopyScgTest::routes) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisation of Reactor and the gateway classes outside the analysed executions.
            val warmUp = FindingRouteRepositoryCopyScgTest()
            warmUp.save(1)
            warmUp.routes()
        }
    }
}
