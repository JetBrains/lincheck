// JDK 17 — java.util.concurrent.atomic.LongAdder (Striped64): four adds from two threads, then sum() when no
// update is running. The second add of each thread can meet a Cell that the other thread has just attached to
// the cells array with a plain array store made under the cellsBusy spin lock; the reader does not take the lock.
// sum() is called only in the post part: the class promises an accurate result only in the absence of concurrent updates.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.LongAdder

class FindingLongAdderLostAddTest {
    private val adder = LongAdder()

    @Operation fun add(x: Int) = adder.add(x.toLong())
    @Operation fun sum(): Long = adder.sum()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingLongAdderLostAddTest::add, 1)
                        actor(FindingLongAdderLostAddTest::add, 2)
                    }
                    thread {
                        actor(FindingLongAdderLostAddTest::add, 4)
                        actor(FindingLongAdderLostAddTest::add, 8)
                    }
                }
                post { actor(FindingLongAdderLostAddTest::sum) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
