// Signal-Android @a012ce59 — KeyValueStore: the scenario that KeyValueStoreTest.sc reported as an invalid interleaving
// (minimized by the checker, then cut off by the timeout before printing the report). Every write stores the value
// k1/k2 already hold, so the results cannot differ from a sequential run; the test shows what the checkers report.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.storage.keyvalue.KeyValueStore
import java.util.concurrent.CopyOnWriteArrayList

class KeyValueStoreSameValueWritesTest {
    // EmptyPersistentStorage, DirectExecutor and RecordingChangeListener are declared in KeyValueStoreTest.kt.
    private val store = KeyValueStore(EmptyPersistentStorage(), DirectExecutor())
    private val notified = CopyOnWriteArrayList<Int>()

    init {
        store.addChangeListener("k1", 0, RecordingChangeListener(notified))
    }

    @Operation fun put(k: Int, v: Int) = store.beginWrite().putInteger(if (k == 1) "k1" else "k2", v).apply()
    @Operation fun putBoth(v: Int) = store.beginWrite().putInteger("k1", v).putInteger("k2", v).apply()
    @Operation fun notified(): List<Int> = ArrayList(notified)

    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(KeyValueStoreSameValueWritesTest::putBoth, 2) }
                parallel {
                    thread { actor(KeyValueStoreSameValueWritesTest::putBoth, 2); actor(KeyValueStoreSameValueWritesTest::putBoth, 2) }
                    thread { actor(KeyValueStoreSameValueWritesTest::put, 1, 2) }
                }
                post { actor(KeyValueStoreSameValueWritesTest::putBoth, 1); actor(KeyValueStoreSameValueWritesTest::notified) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = KeyValueStoreSameValueWritesTest()
            warm.putBoth(2)
            warm.put(1, 2)
            warm.putBoth(1)
            check(warm.notified() == listOf(2, 1))
        }
    }
}
