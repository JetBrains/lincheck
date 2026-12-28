// Kestra develop@a7e1237 — io.kestra.core.server.AbstractService.guardedStart/stop and the
// ServiceLifecycleGuard behind them (compiled against io.kestra:core:1.3.50, see RESULT.md).
// Contract (ServiceLifecycleGuard.java:15-31): a startup and a stop never overlap — a stop before the start
// refuses the startup, a stop during the start waits for it "so the teardown sees every created resource",
// a stop after the start does not wait; AbstractService.setState (lines 39-49) never lets a startup-side
// transition overwrite the terminal state of a stop.
import io.kestra.core.server.AbstractService
import io.kestra.core.server.Service
import io.kestra.core.server.ServiceStateChangeEvent
import io.kestra.core.server.ServiceType
import io.micronaut.context.event.ApplicationEventPublisher
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class NoopPublisher : ApplicationEventPublisher<ServiceStateChangeEvent> {
    override fun publishEvent(event: ServiceStateChangeEvent) {}
}

/**
 * A service whose startup creates one resource and whose teardown records what it found.
 * Both fields are plain on purpose: only the guard orders the startup's write before the teardown's read.
 */
class GuardedService : AbstractService("service-1", ServiceType.WORKER, NoopPublisher()) {
    var created = false
    var seenByTeardown = "never-ran"

    fun start() = guardedStart({ created = true }, { setState(Service.ServiceState.RUNNING) })

    override fun doStop(): Service.ServiceState {
        seenByTeardown = if (created) "resource" else "nothing"
        return Service.ServiceState.TERMINATED_GRACEFULLY
    }
}

class ServiceLifecycleTest {
    private val service = GuardedService()

    @Operation fun start() = service.start()
    @Operation fun stop() = service.stop()
    @Operation fun check(): String = "${service.state} created=${service.created} teardown=${service.seenByTeardown}"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // stop during or around the startup: the teardown must see the resource or the startup must be refused
            addCustomScenario {
                parallel {
                    thread { actor(ServiceLifecycleTest::start) }
                    thread { actor(ServiceLifecycleTest::stop) }
                }
                post { actor(ServiceLifecycleTest::check) }
            }
            // a stop, then a second start attempt, against a startup in flight
            addCustomScenario {
                parallel {
                    thread { actor(ServiceLifecycleTest::start) }
                    thread { actor(ServiceLifecycleTest::stop); actor(ServiceLifecycleTest::start) }
                }
                post { actor(ServiceLifecycleTest::check) }
            }
            // two concurrent stops of a started service
            addCustomScenario {
                initial { actor(ServiceLifecycleTest::start) }
                parallel {
                    thread { actor(ServiceLifecycleTest::stop) }
                    thread { actor(ServiceLifecycleTest::stop) }
                }
                post { actor(ServiceLifecycleTest::check) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { // load the classes outside the checker
            GuardedService().also { it.start(); it.stop() }
        }
    }
}
