// jeecgboot/JeecgBoot @ 909c804 — org.jeecg.loader.repository.MyInMemoryRouteDefinitionRepository (jeecg-cloud-gateway,
// a copy of Spring Cloud Gateway's InMemoryRouteDefinitionRepository): getRouteDefinitions() copies the
// Collections.synchronizedMap without holding its lock, so a route saved during the copy makes the copy throw
// ConcurrentModificationException.
import org.jeecg.loader.repository.MyInMemoryRouteDefinitionRepository
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.cloud.gateway.route.RouteDefinition
import reactor.core.publisher.Mono

class FindingRouteRepositoryCopyTest {
    private val repository = MyInMemoryRouteDefinitionRepository()

    /**
     * `DynamicRouteService.add` (DynamicRouteService.java:80-88): `repository.save(Mono.just(definition)).subscribe()`.
     */
    @Operation
    fun save(id: Int) {
        val definition = RouteDefinition()
        definition.setId("route-$id")
        repository.save(Mono.just(definition)).subscribe()
    }

    /**
     * `DynamicRouteService.delete` (lines 44-51): `repository.delete(Mono.just(id)).subscribe()`.
     */
    @Operation
    fun delete(id: Int) {
        repository.delete(Mono.just("route-$id")).subscribe()
    }

    /**
     * What a route refresh reads (CachingRouteLocator through the composite RouteDefinitionLocator):
     * the ids of `getRouteDefinitions()`, in order.
     */
    @Operation
    fun routes(): String {
        val ids = StringBuilder()
        repository.getRouteDefinitions().subscribe { ids.append(it.id).append(';') }
        return ids.toString()
    }

    // One route is loaded; a refresh reads the routes while the route loader saves a second one.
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
                initial { actor(FindingRouteRepositoryCopyTest::save, 1) }
                parallel {
                    thread { actor(FindingRouteRepositoryCopyTest::routes) }
                    thread { actor(FindingRouteRepositoryCopyTest::save, 2) }
                }
                post { actor(FindingRouteRepositoryCopyTest::routes) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisation of Reactor (hooks, operators), the gateway classes and the logger outside the
            // analysed executions.
            val warmUp = FindingRouteRepositoryCopyTest()
            warmUp.save(1)
            warmUp.routes()
            warmUp.delete(1)
            warmUp.delete(1)
        }
    }
}
