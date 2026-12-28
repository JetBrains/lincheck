// jackson-databind 2.23.0 — util.internal.PrivateMaxEntriesMap through its ConcurrentMap API (the operations
// LRUMap does not expose): put, get, remove, remove(k, v), replace(k, v), replace(k, old, new).
// These walk the alive -> retired -> dead state machine of the entry's WeightedValue (Node is an AtomicReference).
// The capacity (100) is never reached, so no entry is evicted and the map must be linearizable.
// Keys start at 2 (a hash code of 1 becomes 0 under the checker).
import com.fasterxml.jackson.databind.util.internal.PrivateMaxEntriesMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
@Param(name = "value", gen = IntGen::class, conf = "1:2")
class PrivateMaxEntriesMapTest {
    private val map: PrivateMaxEntriesMap<Int, Int> = PrivateMaxEntriesMap.Builder<Int, Int>()
        .initialCapacity(4)
        .maximumCapacity(100)
        .concurrencyLevel(4)
        .build()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun removeValue(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun replaceValue(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean =
        map.replace(k, v, 3 - v)

    // Custom scenarios aimed at the alive -> retired -> dead transitions (the random ones are too slow under sc/jmm).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            // A conditional remove retires the node while a put on the same key spins until it is unlinked.
            addCustomScenario {
                initial { actor(PrivateMaxEntriesMapTest::put, 2, 1) }
                parallel {
                    thread { actor(PrivateMaxEntriesMapTest::removeValue, 2, 1) }
                    thread { actor(PrivateMaxEntriesMapTest::put, 2, 2) }
                }
                post { actor(PrivateMaxEntriesMapTest::get, 2) }
            }
            // An unconditional remove unlinks first and retires afterwards; a replace may CAS in between.
            addCustomScenario {
                initial { actor(PrivateMaxEntriesMapTest::put, 2, 1) }
                parallel {
                    thread { actor(PrivateMaxEntriesMapTest::remove, 2) }
                    thread { actor(PrivateMaxEntriesMapTest::replace, 2, 2) }
                }
                post { actor(PrivateMaxEntriesMapTest::get, 2) }
            }
            // replace(2, 1, 2) races with remove(2, 1).
            addCustomScenario {
                initial { actor(PrivateMaxEntriesMapTest::put, 2, 1) }
                parallel {
                    thread { actor(PrivateMaxEntriesMapTest::replaceValue, 2, 1) }
                    thread { actor(PrivateMaxEntriesMapTest::removeValue, 2, 1) }
                }
                post { actor(PrivateMaxEntriesMapTest::get, 2) }
            }
            // put and remove of a fresh key: the RemovalTask may be drained before the AddTask.
            addCustomScenario {
                parallel {
                    thread { actor(PrivateMaxEntriesMapTest::put, 2, 1) }
                    thread { actor(PrivateMaxEntriesMapTest::remove, 2) }
                }
                post { actor(PrivateMaxEntriesMapTest::put, 2, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
