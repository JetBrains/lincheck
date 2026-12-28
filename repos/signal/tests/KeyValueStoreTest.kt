// Signal-Android @a012ce59 — lib/storage org.signal.storage.keyvalue.KeyValueStore, the write-through cache behind
// SignalStore: every read and the cache update of every write under the store's monitor, change listeners
// notified after the monitor is released. Built with its @VisibleForTesting constructor: an in-memory
// persistent storage and a direct executor.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.storage.keyvalue.KeyValueDataSet
import org.signal.storage.keyvalue.KeyValuePersistentStorage
import org.signal.storage.keyvalue.KeyValueStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/** The database: starts empty; what is written to it is not read back by the tested operations. */
class EmptyPersistentStorage : KeyValuePersistentStorage {
    override fun getDataSet(): KeyValueDataSet = KeyValueDataSet()
    override fun writeDataSet(dataSet: KeyValueDataSet, removes: Collection<String>) {}
}

/** Runs the database write on the writing thread (inside the store's monitor, where KeyValueStore submits it). */
class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/** Records the values a change listener is told, in order. */
class RecordingChangeListener(private val log: MutableList<Int>) : KeyValueStore.ChangeListener<Int> {
    override fun onChanged(value: Int) { log.add(value) }
}

@Param(name = "key", gen = IntGen::class, conf = "1:2")
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class KeyValueStoreTest {
    private val store = KeyValueStore(EmptyPersistentStorage(), DirectExecutor())
    private val notified = CopyOnWriteArrayList<Int>()

    init {
        store.addChangeListener("k1", 0, RecordingChangeListener(notified))
    }

    private fun key(k: Int) = if (k == 1) "k1" else "k2"

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "v") v: Int) = store.beginWrite().putInteger(key(k), v).apply()
    @Operation fun remove(@Param(name = "key") k: Int) = store.beginWrite().remove(key(k)).apply()
    @Operation fun putBoth(@Param(name = "v") v: Int) = store.beginWrite().putInteger("k1", v).putInteger("k2", v).apply()
    @Operation fun get(@Param(name = "key") k: Int): Int = store.getInteger(key(k), 0)
    // k1 and k2 read from one snapshot, as 10 * k1 + k2.
    @Operation fun snapshot(): Int {
        val reader = store.beginRead()
        return 10 * reader.getInteger("k1", 0) + reader.getInteger("k2", 0)
    }
    // What the listener of k1 was told so far.
    @Operation fun notified(): List<Int> = ArrayList(notified)

    // Every write walks HashMaps (KeyValueDataSet.putAll, HashMap.HashIterator's bucket scan: 16 slots), and with the
    // default switch after 10 loop iterations the classic checker cannot replay its interleavings (shizuku TG1, mall).
    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } }
        scenarioGeneration {
            // Run 1 (8 x 1000, minimization on) timed out under all three checkers inside the first scenario;
            // run 2: fewer invocations, and a failure is reported without minimization.
            randomScenarios = 4
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads KeyValueStore, its data set, writer and listener classes once, outside the model checker.
        init {
            val warm = KeyValueStoreTest()
            warm.put(1, 2)
            warm.putBoth(1)
            warm.remove(2)
            check(warm.get(1) == 1 && warm.get(2) == 0 && warm.snapshot() == 10 && warm.notified() == listOf(2, 1))
        }
    }
}
