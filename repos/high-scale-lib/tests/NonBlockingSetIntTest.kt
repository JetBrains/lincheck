// high-scale-lib 1.1.4 — NonBlockingSetInt ("All operations are non-blocking and multi-threaded safe"):
// add / remove / contains of 1 (word 0), 63 (the nested every-64th-bit vector) and 100 (out of the initial
// 63-element range: adding it grows the bit vector, copying the old words). size() is left out (approximate,
// see FindingNbsiSizeStaleTest). The Set interface view avoids Kotlin's int/Integer overload ambiguity.
import org.cliffc.high_scale_lib.NonBlockingSetInt
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "e", gen = IntGen::class, conf = "0:2")
class NonBlockingSetIntTest {
    private val set: MutableSet<Int> = NonBlockingSetInt()

    private fun elem(i: Int): Int = when (i) { 0 -> 1; 1 -> 63; else -> 100 }

    @Operation fun add(@Param(name = "e") i: Int): Boolean = set.add(elem(i))
    @Operation fun remove(@Param(name = "e") i: Int): Boolean = set.remove(elem(i))
    @Operation fun contains(@Param(name = "e") i: Int): Boolean = set.contains(elem(i))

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

    companion object {
        init {
            val warm: MutableSet<Int> = NonBlockingSetInt()
            warm.add(1); warm.add(63); warm.add(100)
            check(warm.contains(1) && warm.contains(63) && warm.remove(100) && !warm.contains(100))
        }
    }
}
