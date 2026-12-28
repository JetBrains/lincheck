// arthas-common 4.3.6 — ConcurrentWeakKeyHashMap, the JSR-166 / Netty 3 segmented map with weak keys that
// AdviceListenerManager uses as its class-loader registry: get() reads the plain table slots without the lock
// (only the segment's volatile count and table and the entry's volatile value), writers hold the segment lock.
// Three custom scenarios aimed at the lock-free reads: a removal that clones the entries before the removed one,
// a rehash, and a remove-then-put of the same key against two reads.
import com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ConcurrentWeakKeyHashMapTest {
    // One segment of capacity 2 (threshold 1). Integer keys 2 and 3 share bin 1, key 4 is in bin 0;
    // a put that finds count 2 rehashes the table to capacity 4 first. Small Integers stay strongly reachable
    // through the Integer cache, so no key is ever collected.
    private val map = ConcurrentWeakKeyHashMap<Int, Int>(2, 0.75f, 1)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // Removing key 2 (the tail of bin 1) clones entry 3 into a new node published by a plain slot store.
            addCustomScenario {
                initial { actor(ConcurrentWeakKeyHashMapTest::put, 2, 1); actor(ConcurrentWeakKeyHashMapTest::put, 3, 2) }
                parallel {
                    thread { actor(ConcurrentWeakKeyHashMapTest::remove, 2) }
                    thread { actor(ConcurrentWeakKeyHashMapTest::get, 3); actor(ConcurrentWeakKeyHashMapTest::get, 2) }
                }
                post { actor(ConcurrentWeakKeyHashMapTest::get, 3) }
            }
            // put(3) finds count 2 > threshold 1 and rehashes before it links the new entry.
            addCustomScenario {
                initial { actor(ConcurrentWeakKeyHashMapTest::put, 2, 1); actor(ConcurrentWeakKeyHashMapTest::put, 4, 2) }
                parallel {
                    thread { actor(ConcurrentWeakKeyHashMapTest::put, 3, 3) }
                    thread { actor(ConcurrentWeakKeyHashMapTest::get, 3); actor(ConcurrentWeakKeyHashMapTest::get, 2) }
                }
                post { actor(ConcurrentWeakKeyHashMapTest::get, 4) }
            }
            // A remove and a re-put of key 3 against two reads of it: the reads must not go back in time.
            addCustomScenario {
                initial { actor(ConcurrentWeakKeyHashMapTest::put, 2, 1); actor(ConcurrentWeakKeyHashMapTest::put, 3, 1) }
                parallel {
                    thread { actor(ConcurrentWeakKeyHashMapTest::remove, 3); actor(ConcurrentWeakKeyHashMapTest::put, 3, 2) }
                    thread { actor(ConcurrentWeakKeyHashMapTest::get, 3); actor(ConcurrentWeakKeyHashMapTest::get, 3) }
                }
                post { actor(ConcurrentWeakKeyHashMapTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** The same map with random scenarios over the whole single-key API. */
@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ConcurrentWeakKeyHashMapRandomTest {
    private val map = ConcurrentWeakKeyHashMap<Int, Int>(2, 0.75f, 1)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = map.containsKey(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 5
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
