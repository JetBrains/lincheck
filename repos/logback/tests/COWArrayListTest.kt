// logback-core 1.6.8 — ch.qos.logback.core.util.COWArrayList, the copy-on-write list with a cached array
// (asTypedArray) that AppenderAttachableImpl and FilterAttachableImpl read on every logging call.
// Checked for linearizability under sequential consistency and under the relaxed Java memory model.
import ch.qos.logback.core.util.COWArrayList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Values from 2 upwards: a hashCode() of 1 becomes 0 under the checker (GUIDE-RUN2 §6).
@Param(name = "x", gen = IntGen::class, conf = "2:3")
class COWArrayListTest {
    private val list = COWArrayList<Int>(emptyArray())

    @Operation fun add(@Param(name = "x") x: Int): Boolean = list.add(x)
    @Operation fun addIfAbsent(@Param(name = "x") x: Int) = list.addIfAbsent(x)
    @Operation fun remove(@Param(name = "x") x: Int): Boolean = list.remove(x)
    @Operation fun clear() = list.clear()
    @Operation fun asTypedArray(): List<Int> = list.asTypedArray().toList()
    @Operation fun size(): Int = list.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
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
