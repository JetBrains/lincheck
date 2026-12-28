// Apache Spark 4.3.0 — org.apache.spark.util.KeyLock: a lock per key built from ConcurrentHashMap.putIfAbsent of a
// fresh monitor object and wait()/notifyAll() on it (KeyLock.scala:34-51).
// Contract: "By providing the same key ..., we ensure there is only one `func` running at the same time"
// (KeyLock.scala:23-25, 54-57). Each withLock() increments a per-key counter with a plain read and a plain write
// inside `func` and returns the new value: lost updates or duplicate values mean two `func`s overlapped; a lost
// wakeup shows as a deadlock.
import org.apache.spark.util.KeyLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class IncrementUnderKey(private val counters: IntArray, private val key: Int) : scala.runtime.AbstractFunction0<Int>() {
    override fun apply(): Int {
        val c = counters[key]
        counters[key] = c + 1
        return c + 1
    }
}

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class KeyLockTest {
    private val keyLock = KeyLock<Int>()
    private val counters = IntArray(4)   // plain: only written inside withLock(key)

    @Operation fun withLock(@Param(name = "key") key: Int): Int = keyLock.withLock(key, IncrementUnderKey(counters, key))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 3
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { check(KeyLock<Int>().withLock(2, IncrementUnderKey(IntArray(4), 2)) == 1) }
    }
}
