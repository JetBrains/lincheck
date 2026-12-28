// Verifier's isolation attempt for the replay error of LaxConnPoolTest (scenario 2, sc and jmm):
// "Expected to replay event ... Read^req(Itr@64::nextItem) but got Read^req(Itr@64::lastRet)" in
// ConcurrentLinkedDeque$AbstractItr.remove, called from LaxConnPool$PerRoutePool.getAvailableEntry
// (LaxConnPool.java:460-464). The code below is that loop without the pool: a ConcurrentLinkedDeque of
// AtomicMarkableReference, marked with compareAndSet and removed through the iterator.
// The scenario is the one of LaxConnPoolTest scenario 2: one thread adds an entry and then takes one, the other takes.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicMarkableReference

class VerifyToolGapMarkableDequeTest {
    private val available = ConcurrentLinkedDeque<AtomicMarkableReference<Any>>()

    @Operation fun put() { available.addFirst(AtomicMarkableReference(Any(), false)) }

    @Operation fun take(): Boolean {
        val it = available.iterator()
        while (it.hasNext()) {
            val ref = it.next()
            val entry = ref.reference
            if (ref.compareAndSet(entry, entry, false, true)) {
                it.remove()
                return true
            }
        }
        return false
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyToolGapMarkableDequeTest::put); actor(VerifyToolGapMarkableDequeTest::take) }
                    thread { actor(VerifyToolGapMarkableDequeTest::take) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warmUp = VerifyToolGapMarkableDequeTest()
            warmUp.take(); warmUp.put(); warmUp.take(); warmUp.take()
        }
    }
}
