// AndroidUtilCode @7b4caf9e — BusUtils: a post() that starts after register(b) has returned does not reach b, while
// another thread is still registering the first object of the same class. registerInner adds the object under the
// lock (BusUtils.java:113-126), but only the thread that registered the class first records the class among the bus's
// subscribers, after the lock (lines 127-129, 145); post() finds subscribers only through that record (lines 311-322).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val TAG = "TagNoParam"

class FindingBusRegisterPostTest {
    private val bus = BusReflect.newBus(TAG)
    private val a = BusReceiver()
    private val b = BusReceiver()

    @Operation fun registerA() = BusReflect.register(bus, a)
    @Operation fun registerB() = BusReflect.register(bus, b)

    /** `BusUtils.post(TAG)`; returns the receivers it reached ("a,b", "a", "b" or ""), POSTING mode runs them inline. */
    @Operation fun post(): String {
        val a0 = a.calls.get()
        val b0 = b.calls.get()
        BusReflect.post(bus, TAG)
        return reachedSince(a, a0, b, b0)
    }

    // Two objects of one class register on two threads; the second thread posts after its register() returned.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBusRegisterPostTest::registerA) }
                    thread {
                        actor(FindingBusRegisterPostTest::registerB)
                        actor(FindingBusRegisterPostTest::post)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
