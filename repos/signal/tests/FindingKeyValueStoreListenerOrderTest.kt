// Signal-Android @a012ce59 — KeyValueStore: two writes of one key notify its change listener in the opposite
// order: write() updates the cache under the monitor (KeyValueStore.kt:166-176) and calls the listeners after
// releasing it (lines 178-180), so the listener's last value is not the stored one.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.storage.keyvalue.KeyValueStore
import java.util.concurrent.CopyOnWriteArrayList

class FindingKeyValueStoreListenerOrderTest {
    // EmptyPersistentStorage, DirectExecutor and RecordingChangeListener are declared in KeyValueStoreTest.kt.
    private val store = KeyValueStore(EmptyPersistentStorage(), DirectExecutor())
    private val notified = CopyOnWriteArrayList<Int>()

    init {
        store.addChangeListener("k1", 0, RecordingChangeListener(notified))
    }

    @Operation fun put(v: Int) = store.beginWrite().putInteger("k1", v).apply()
    @Operation fun get(): Int = store.getInteger("k1", 0)
    @Operation fun notified(): List<Int> = ArrayList(notified)

    // Two threads write k1 = 1 and k1 = 2. Sequentially the listener hears [1, 2] and get() = 2, or [2, 1] and
    // get() = 1: its last value is always the stored one.
    // Every write walks HashMaps (KeyValueDataSet.putAll, HashMap.HashIterator's bucket scan: 16 slots), and with the
    // default switch after 10 loop iterations the classic checker cannot replay its interleavings (shizuku TG1, mall).
    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingKeyValueStoreListenerOrderTest::put, 1) }
                    thread { actor(FindingKeyValueStoreListenerOrderTest::put, 2) }
                }
                post { actor(FindingKeyValueStoreListenerOrderTest::get); actor(FindingKeyValueStoreListenerOrderTest::notified) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = FindingKeyValueStoreListenerOrderTest()
            warm.put(1)
            warm.put(2)
            check(warm.get() == 2 && warm.notified() == listOf(1, 2))
        }
    }
}
