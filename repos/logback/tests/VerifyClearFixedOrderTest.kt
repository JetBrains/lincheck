// Verifier's counterfactual for F2 (not library code): COWArrayList's refresh protocol (COWArrayList.java:101-114,
// 136-143) with clear() in the order of commit 7e3c7caf (2017): change the list first, then mark the copy stale.
// Same scenario as FindingCOWArrayListClearTest. Expected: classic PASS, i.e. F2 is fixed by the order alone,
// while F1 is not (FindingAppenderAddedDuringLoggingTest fails through addIfAbsent, which already has this order).
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ClearAfterCOWList {
    private val fresh = AtomicBoolean(false)
    private val underlyingList = CopyOnWriteArrayList<Int>()
    private var ourCopy: Array<Int>? = null
    private val modelArray = arrayOf<Int>()

    fun asTypedArray(): Array<Int> {
        if (!fresh.get()) {
            ourCopy = underlyingList.toArray(modelArray)
            fresh.set(true)
        }
        return ourCopy!!
    }

    fun add(e: Int): Boolean {
        val r = underlyingList.add(e)
        fresh.set(false)
        return r
    }

    fun clear() {
        underlyingList.clear()
        fresh.set(false)
    }

    fun size(): Int = underlyingList.size
}

class VerifyClearFixedOrderTest {
    private val list = ClearAfterCOWList()

    @Operation fun add(x: Int): Boolean = list.add(x)
    @Operation fun clear() = list.clear()
    @Operation fun asTypedArray(): String {
        val a = list.asTypedArray()
        val sb = StringBuilder("[")
        var i = 0
        while (i < a.size) {
            if (i > 0) sb.append(",")
            sb.append(a[i])
            i++
        }
        return sb.append("]").toString()
    }
    @Operation fun size(): Int = list.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(VerifyClearFixedOrderTest::add, 2)
                    actor(VerifyClearFixedOrderTest::asTypedArray)
                }
                parallel {
                    thread { actor(VerifyClearFixedOrderTest::clear) }
                    thread { actor(VerifyClearFixedOrderTest::asTypedArray) }
                }
                post {
                    actor(VerifyClearFixedOrderTest::asTypedArray)
                    actor(VerifyClearFixedOrderTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
