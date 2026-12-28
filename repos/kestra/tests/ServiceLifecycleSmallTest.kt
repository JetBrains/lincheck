// Shrunk version of ServiceLifecycleTest for the event-structure checkers, which timed out on its first custom
// scenario with 1000 invocations: the two scenarios that put a stop against a startup in flight, 100 invocations each.
// Note: stop() waits for an in-flight startup with a timed CountDownLatch.await (ServiceLifecycleGuard.java:91);
// a checker that lets that wait time out explores a bounded teardown that misses the resource, which the
// contract allows ("waits (bounded)", AbstractService.java:79) and this test does not.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ServiceLifecycleSmallTest {
    private val service = GuardedService()

    @Operation fun start() = service.start()
    @Operation fun stop() = service.stop()
    @Operation fun check(): String = "${service.state} created=${service.created} teardown=${service.seenByTeardown}"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ServiceLifecycleSmallTest::start) }
                    thread { actor(ServiceLifecycleSmallTest::stop) }
                }
                post { actor(ServiceLifecycleSmallTest::check) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ServiceLifecycleSmallTest::start) }
                    thread { actor(ServiceLifecycleSmallTest::stop); actor(ServiceLifecycleSmallTest::start) }
                }
                post { actor(ServiceLifecycleSmallTest::check) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            GuardedService().also { it.start(); it.stop() }
        }
    }
}
