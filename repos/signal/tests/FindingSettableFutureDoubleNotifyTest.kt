// Signal-Android @a012ce59 — SettableFuture: a listener added while set() runs is notified twice,
// once by addListener() (SettableFuture.java:124-127) and once by set()'s notifyAllListeners() (lines 65, 130-140).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.core.util.concurrent.SettableFuture
import java.util.concurrent.CopyOnWriteArrayList

class FindingSettableFutureDoubleNotifyTest {
    private val future = SettableFuture<Int>()
    private val log = CopyOnWriteArrayList<Int>()
    private val listener = RecordingFutureListener(log)   // declared in SettableFutureTest.kt

    @Operation fun set(v: Int): Boolean = future.set(v)
    @Operation fun addListener() = future.addListener(listener)
    @Operation fun notified(): List<Int> = ArrayList(log)

    // One thread completes the future, another registers one listener.
    // In every sequential order the listener is told the value exactly once: notified() = [1].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSettableFutureDoubleNotifyTest::set, 1) }
                    thread { actor(FindingSettableFutureDoubleNotifyTest::addListener) }
                }
                post { actor(FindingSettableFutureDoubleNotifyTest::notified) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = FindingSettableFutureDoubleNotifyTest()
            warm.addListener()
            check(warm.set(1) && warm.notified() == listOf(1))
        }
    }
}
