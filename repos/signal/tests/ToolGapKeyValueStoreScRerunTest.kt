// Verifier's re-run of the unconfirmed tool gap: KeyValueStoreTest.sc (run 1, 8 x 1000) printed "Invalid interleaving
// found" in its first random scenario and was cut off while minimizing, so no report exists. This is that scenario,
// verbatim, as a custom scenario with the same loop settings and 1000 invocations, without minimization, so that a
// failure prints its report. Every write stores the value k1/k2 already hold: no listener call, snapshot() = 22.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.storage.keyvalue.KeyValueStore
import java.util.concurrent.CopyOnWriteArrayList

class ToolGapKeyValueStoreScRerunTest {
    // EmptyPersistentStorage, DirectExecutor and RecordingChangeListener are declared in KeyValueStoreTest.kt.
    private val store = KeyValueStore(EmptyPersistentStorage(), DirectExecutor())
    private val notified = CopyOnWriteArrayList<Int>()

    init {
        store.addChangeListener("k1", 0, RecordingChangeListener(notified))
    }

    @Operation fun put(k: Int, v: Int) = store.beginWrite().putInteger(if (k == 1) "k1" else "k2", v).apply()
    @Operation fun putBoth(v: Int) = store.beginWrite().putInteger("k1", v).putInteger("k2", v).apply()
    @Operation fun snapshot(): Int {
        val reader = store.beginRead()
        return 10 * reader.getInteger("k1", 0) + reader.getInteger("k2", 0)
    }

    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ToolGapKeyValueStoreScRerunTest::putBoth, 2) }
                parallel {
                    thread {
                        actor(ToolGapKeyValueStoreScRerunTest::putBoth, 2)
                        actor(ToolGapKeyValueStoreScRerunTest::putBoth, 2)
                    }
                    thread {
                        actor(ToolGapKeyValueStoreScRerunTest::put, 1, 2)
                        actor(ToolGapKeyValueStoreScRerunTest::snapshot)
                    }
                }
                post { actor(ToolGapKeyValueStoreScRerunTest::putBoth, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ToolGapKeyValueStoreScRerunTest()
            warm.putBoth(2)
            warm.put(1, 2)
            check(warm.snapshot() == 22)
            warm.putBoth(1)
        }
    }
}
