// Netty 4.2.21.Final — io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap (new in 4.2): the JDK
// ConcurrentSkipListMap algorithm turned into a multimap with int keys; all links are volatile fields updated
// through AtomicReferenceFieldUpdater CAS.
// Contract (class Javadoc): "Insertion, removal, update, and access operations safely execute concurrently by
// multiple threads." "This class is a multimap, which means the same key can be associated with multiple values.
// Each such instance will be represented by a separate IntEntry. There is no defined ordering for the values
// mapped to the same key." Left out: size() ("approximate"), iterators ("weakly consistent"), clear and the
// other bulk operations ("not guaranteed to be performed atomically").
import io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

abstract class SkipListMultimapTestBase {
    // -1 is the "no key" sentinel.
    private val map = ConcurrentSkipListIntObjMultimap<Int>(-1)

    protected fun doPut(k: Int, v: Int) = map.put(k, v)
    protected fun doRemove(k: Int, v: Int): Boolean = map.remove(k, v)
    protected fun doContainsKey(k: Int): Boolean = map.containsKey(k)
    protected fun doPollCeiling(k: Int): String? = map.pollCeilingEntry(k)?.let { "${it.key}=${it.value}" }
    protected fun doPollFirst(): String? = map.pollFirstEntry()?.let { "${it.key}=${it.value}" }
}

// The operations the adaptive allocator's chunk cache relies on (put, remove(key, value), pollCeilingEntry)
// plus pollFirstEntry: all of them modify the map and validate their result with a CAS.
@Param(name = "k", gen = IntGen::class, conf = "1:2")
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class SkipListMultimapTest : SkipListMultimapTestBase() {
    companion object { init { NettyWarmUp.touch() } }

    @Operation fun put(@Param(name = "k") k: Int, @Param(name = "v") v: Int) = doPut(k, v)
    @Operation fun remove(@Param(name = "k") k: Int, @Param(name = "v") v: Int): Boolean = doRemove(k, v)
    @Operation fun pollCeiling(@Param(name = "k") k: Int): String? = doPollCeiling(k)
    @Operation fun pollFirst(): String? = doPollFirst()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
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

// The same map with the read-only containsKey next to put and remove(key, value).
@Param(name = "k", gen = IntGen::class, conf = "1:2")
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class SkipListMultimapReadTest : SkipListMultimapTestBase() {
    companion object { init { NettyWarmUp.touch() } }

    @Operation fun put(@Param(name = "k") k: Int, @Param(name = "v") v: Int) = doPut(k, v)
    @Operation fun remove(@Param(name = "k") k: Int, @Param(name = "v") v: Int): Boolean = doRemove(k, v)
    @Operation fun containsKey(@Param(name = "k") k: Int): Boolean = doContainsKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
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
