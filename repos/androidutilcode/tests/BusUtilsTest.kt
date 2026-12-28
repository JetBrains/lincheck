// AndroidUtilCode @7b4caf9e — BusUtils: register / unregister / post once the receiver class is known to the bus.
// Control scenarios for FindingBusRegisterPostTest: the class of the receivers has already been registered once
// (the initial part registers and unregisters a third object of the class), so no register() records it again
// (BusUtils.java:113-129) and every register/unregister/post goes through the lock and the concurrent collections.
// Expected to pass.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val CONTROL_TAG = "TagNoParam"

class BusUtilsTest {
    private val bus = BusReflect.newBus(CONTROL_TAG)
    private val first = BusReceiver()
    private val a = BusReceiver()
    private val b = BusReceiver()

    @Operation fun warmUp() { BusReflect.register(bus, first); BusReflect.unregister(bus, first) }
    @Operation fun registerA() = BusReflect.register(bus, a)
    @Operation fun registerB() = BusReflect.register(bus, b)
    @Operation fun unregisterA() = BusReflect.unregister(bus, a)

    /** `BusUtils.post(TAG)`; returns the receivers it reached. */
    @Operation fun post(): String {
        val a0 = a.calls.get()
        val b0 = b.calls.get()
        BusReflect.post(bus, CONTROL_TAG)
        return reachedSince(a, a0, b, b0)
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // FindingBusRegisterPostTest's scenario, once the class is known: post() must reach b.
            addCustomScenario {
                initial { actor(BusUtilsTest::warmUp) }
                parallel {
                    thread { actor(BusUtilsTest::registerA) }
                    thread { actor(BusUtilsTest::registerB); actor(BusUtilsTest::post) }
                }
            }
            // Unregister against post: post reaches b, and a only if it runs before the unregister.
            addCustomScenario {
                initial { actor(BusUtilsTest::warmUp); actor(BusUtilsTest::registerA); actor(BusUtilsTest::registerB) }
                parallel {
                    thread { actor(BusUtilsTest::unregisterA) }
                    thread { actor(BusUtilsTest::post) }
                }
                post { actor(BusUtilsTest::post) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
