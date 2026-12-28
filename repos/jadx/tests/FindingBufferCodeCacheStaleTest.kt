// jadx 1.5.6 (jadx-gui) — BufferCodeCache keeps serving old code after a newer version was added.
// get() misses the front buffer, reads the old code from the back cache and copies it into the front buffer
// (addInternal) after a concurrent add() has stored the new code in both caches.
import jadx.api.impl.InMemoryCodeCache
import jadx.api.impl.SimpleCodeInfo
import jadx.gui.cache.code.disk.BufferCodeCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBufferCodeCacheStaleTest {
    // The back cache (the disk cache in jadx-gui) holds version 0 of class 2 from an earlier session.
    private val back = InMemoryCodeCache().apply { add(clsKey(2), SimpleCodeInfo(code(0))) }
    private val cache = BufferCodeCache(back)

    @Operation fun add(c: Int, v: Int) = cache.add(clsKey(c), SimpleCodeInfo(code(v)))
    @Operation fun get(c: Int): String = cache.get(clsKey(c)).codeStr

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBufferCodeCacheStaleTest::get, 2) }
                    thread { actor(FindingBufferCodeCacheStaleTest::add, 2, 1) }
                }
                post { actor(FindingBufferCodeCacheStaleTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
