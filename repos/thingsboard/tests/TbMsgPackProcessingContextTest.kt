// ThingsBoard master @03fddb46 — TbMsgPackProcessingContext (application): the per-attempt state of a rule-engine
// message pack. Callbacks from rule-engine threads move each message from pendingMap to successMap or failedMap and
// count down an AtomicInteger; the last one opens a CountDownLatch (TbMsgPackProcessingContext.java:64-90). The
// consumer thread waits on the latch and decides from the maps whether to commit the pack or retry its failed messages.
// Pack of two messages; callbacks success(i)/failure(i) and the consumer's analyze() (PackSupport.kt).
// Three threads with one operation each: the rule-engine threads that call back and the consumer thread.
// The first version (2 threads x 2 operations, 10 x 1000) timed out under sc/jmm and passed classic: its random
// scenarios never ran analyze() concurrently with two callbacks.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "i", gen = IntGen::class, conf = "0:1")
class TbMsgPackProcessingContextTest {
    companion object {
        init { warmUpPack() }
    }

    private val pack = Pack()

    @Operation fun success(@Param(name = "i") i: Int) = pack.success(i)
    @Operation fun failure(@Param(name = "i") i: Int) = pack.failure(i)
    @Operation fun analyze(): String = pack.analyze()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 500
            threads = 3
            operationsPerThread = 1
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
