// h2 2.5.252 — MVMap on an in-memory MVStore (MVStore.Builder().open() without a file name): copy-on-write B-tree
// pages published by a CAS of the AtomicReference<RootReference> (MVMap.java:864-866); reads load the root and walk
// the immutable pages without locks. Class Javadoc: "All read and write operations can happen concurrently with all
// other operations, without risk of corruption"; the class implements ConcurrentMap.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "2:4")
class MVMapTest {
    private val map = inMemoryMap()

    @Operation
    fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)

    @Operation
    fun get(@Param(name = "key") k: Int): Int? = map[k]

    @Operation
    fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)

    @Operation
    fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)

    @Operation
    fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}
