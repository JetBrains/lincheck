// jadx 1.5.6 (jadx-gui) — BufferCodeCache: the in-memory front buffer (ConcurrentHashMap + ConcurrentLinkedDeque)
// that jadx-gui puts in front of its disk code cache (JadxWrapper.buildBufferedDiskCache).
// The back cache is jadx-core's InMemoryCodeCache standing in for the disk cache; like the disk cache of a reopened
// project, it already holds the code of class 2 from an earlier session while the front buffer starts empty.
import jadx.api.impl.InMemoryCodeCache
import jadx.api.impl.SimpleCodeInfo
import jadx.gui.cache.code.disk.BufferCodeCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "cls", gen = IntGen::class, conf = "2:3")
@Param(name = "ver", gen = IntGen::class, conf = "1:2")
class BufferCodeCacheTest {
    private val back = InMemoryCodeCache().apply { add(clsKey(2), SimpleCodeInfo(code(0))) }
    private val cache = BufferCodeCache(back)

    @Operation fun add(@Param(name = "cls") c: Int, @Param(name = "ver") v: Int) =
        cache.add(clsKey(c), SimpleCodeInfo(code(v)))

    /** Code string of the class; "" for ICodeInfo.EMPTY (not cached). */
    @Operation fun get(@Param(name = "cls") c: Int): String = cache.get(clsKey(c)).codeStr

    @Operation fun remove(@Param(name = "cls") c: Int) = cache.remove(clsKey(c))

    @Operation fun contains(@Param(name = "cls") c: Int): Boolean = cache.contains(clsKey(c))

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
}
