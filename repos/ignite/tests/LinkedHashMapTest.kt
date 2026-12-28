// Apache Ignite 2.18.0 — org.jsr166.ConcurrentLinkedHashMap (unbounded), Ignite's insertion-ordered fork of the
// Java 6 segmented ConcurrentHashMap. Writers work under the segment's write lock; get() takes no lock:
// it reads the volatile segment count `cnt`, the volatile table reference and then the bin with a PLAIN array read,
// relying on the writer's plain bin store being followed by the volatile `cnt` store (Segment.put / removeLocked).
// Every insert also appends the entry to the order queue (a ConcurrentLinkedDeque8) under the segment lock.
// Two segments with one bin each: keys 2 and 4 share segment 0, keys 3 and 5 segment 1 (by the map's own hash),
// and the second key of a segment triggers a rehash. Keys start at 2 (GUIDE-RUN2 §6: a hash code of 1 becomes 0).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.jsr166.ConcurrentLinkedHashMap
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:5")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class LinkedHashMapTest {
    private val map = ConcurrentLinkedHashMap<Int, Int>(2, 0.75f, 2)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map[k]
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // 1. Message passing inside one segment: the second put rehashes the segment's table;
            //    a reader that sees key 4 must also see key 2.
            addCustomScenario {
                parallel {
                    thread { actor(LinkedHashMapTest::put, 2, 2); actor(LinkedHashMapTest::put, 4, 3) }
                    thread { actor(LinkedHashMapTest::get, 4); actor(LinkedHashMapTest::get, 2) }
                }
            }
            // 2. Store buffering across segments: each thread inserts into its segment, then reads the other one.
            addCustomScenario {
                parallel {
                    thread { actor(LinkedHashMapTest::put, 2, 2); actor(LinkedHashMapTest::get, 3) }
                    thread { actor(LinkedHashMapTest::put, 3, 3); actor(LinkedHashMapTest::get, 2) }
                }
            }
            // 3. A removal (plain bin store, then the volatile count) against a reader of the same segment.
            addCustomScenario {
                initial { actor(LinkedHashMapTest::put, 2, 2); actor(LinkedHashMapTest::put, 4, 2) }
                parallel {
                    thread { actor(LinkedHashMapTest::remove, 4); actor(LinkedHashMapTest::put, 2, 3) }
                    thread { actor(LinkedHashMapTest::get, 2); actor(LinkedHashMapTest::get, 4) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialises the map, segment, entry and deque classes outside the model checker.
        init {
            val warm = ConcurrentLinkedHashMap<Int, Int>(2, 0.75f, 2)
            for (k in 2..5) warm.put(k, k)
            check(warm[3] == 3 && warm.remove(4) == 4 && warm.replace(5, 6) == 5 && warm.putIfAbsent(5, 7) == 6)
        }
    }
}
