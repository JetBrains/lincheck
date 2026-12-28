// Guava 33.8.0-jre — com.google.common.util.concurrent: AbstractFuture (through SettableFuture),
// Futures.allAsList (AggregateFuture / CollectionFuture) and Futures.inCompletionOrder.
//
//  - AbstractFuture publishes waiter nodes with release writes (`Waiter.thread`, `Waiter.next` through
//    VarHandle.setRelease, "write is made visible by subsequent CAS on waitersField") and listener nodes with
//    a plain `next` ("writes to next are made visible by subsequent CAS's on the listeners field").
//  - CollectionFuture stores every input's result into a slot of a plain ArrayList from the thread that
//    completes that input, and the thread that brings the atomic `remaining` counter to zero reads all slots.
//  - InCompletionOrderState keeps `wasCancelled` / `shouldInterrupt` in plain fields: "A happens-before edge
//    between the writes of these fields and their reads exists, because in order to read these fields, the
//    corresponding write to incompleteOutputCount must have been read."
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Futures.allAsList: "Creates a new ListenableFuture whose value is a list containing the values of all its
 * input futures, if all succeed. The list of results is in the same order as the input list. ... it will
 * return a failed future if any of the items fails."
 * Cancellation of the output is left out: its propagation to the inputs is documented as an attempt.
 */
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class AllAsListTest {
    private val a = SettableFuture.create<Int>()
    private val b = SettableFuture.create<Int>()
    private val c = SettableFuture.create<Int>()
    private val all: ListenableFuture<List<Int>> = Futures.allAsList(a, b, c)
    private val failure = RuntimeException("input failed")

    @Operation fun setA(@Param(name = "value") v: Int): Boolean = a.set(v)
    @Operation fun setB(@Param(name = "value") v: Int): Boolean = b.set(v)
    @Operation fun setC(@Param(name = "value") v: Int): Boolean = c.set(v)
    @Operation fun failC(): Boolean = c.setException(failure)
    @Operation fun result(): String = stateOf(all)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // Three threads complete the three inputs: the last one reads the slots the other two wrote.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(AllAsListTest::setA, 1) }
                        thread { actor(AllAsListTest::setB, 2) }
                        thread { actor(AllAsListTest::setC, 3) }
                    }
                    post { actor(AllAsListTest::result) }
                }
                minimizeFailedScenario = false
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
