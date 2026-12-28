// spring-core 7.0.10 — org.springframework.util.ConcurrentReferenceHashMap, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.util.ConcurrentReferenceHashMap
import org.springframework.util.ConcurrentReferenceHashMap.ReferenceType

/**
 * One segment (concurrency level 1) with two slots, so that all keys share the segment's lock, its
 * `count` and its reference array: updates run under the lock, `get`/`containsKey` read the plain
 * array slots without it. The second insertion resizes the array, every removal purges it in place.
 *
 * Entries are held through soft references (strong ones do not exist); nothing is ever collected
 * during a test, the references are only cleared by `remove`.
 * `size()`/`isEmpty()` are left out: the segment count "includes ... references that have been
 * garbage collected but not purged".
 */
@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:2")
class ConcurrentReferenceHashMapTest {
    private val map = ConcurrentReferenceHashMap<Int, Int>(2, 0.75f, 1, ReferenceType.SOFT)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = map.containsKey(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
