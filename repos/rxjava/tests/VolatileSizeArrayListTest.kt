// RxJava 3.1.12 — VolatileSizeArrayList, the list behind TestObserver.values() / TestSubscriber.values().
// Contract (BaseTestConsumer.values() Javadoc): "The List.size() method will return the number of items
// already received by this TestObserver/TestSubscriber in a thread-safe manner that can be read via
// List.get(int) method (index range of 0 to List.size() - 1)."
// One thread appends (the emitter, serialized by the Observer protocol), other threads read size() and
// then get(index) for an index below that size.
import io.reactivex.rxjava3.internal.util.VolatileSizeArrayList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class VolatileSizeArrayListTest {
    // Initial capacity 1: the backing ArrayList grows on the 2nd, 3rd, 4th add.
    private val list = VolatileSizeArrayList<Int>(1)

    @Operation(nonParallelGroup = "writer") fun add(@Param(name = "x") x: Int): Boolean = list.add(x)
    @Operation fun size(): Int = list.size
    @Operation fun first(): Int? = if (list.size == 0) null else list[0]
    @Operation fun last(): Int? { val s = list.size; return if (s == 0) null else list[s - 1] }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
