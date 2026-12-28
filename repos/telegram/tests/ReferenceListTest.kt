// Telegram-Android @4a0740dc — me.vkryl.core.reference.ReferenceList (TMessagesProj/src/main/java/me/vkryl/core/
// reference/ReferenceList.java, a copy of Vyacheslav Krylov's X-Core): the listener list of
// GiftAuctionController, ViewOnPostDraw, Choreographer60FpsContent, GlassEngine and of ReferenceMap (LeakDetector).
// Class Javadoc (lines 33-50): "All methods are thread-safe, except iterator(). If there's chance you will call
// iterator() from multiple threads, pass true to a constructor." The default constructor (isThreadSafe = false,
// cacheIterator = true) is the one the app uses: one thread iterates, any thread adds and removes. While an iteration
// runs (isLocked), add and remove are deferred into itemsToAdd / itemsToRemove and applied when it ends (lines 104-117).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "i", gen = IntGen::class, conf = "0:2")
class ReferenceListTest {
    private val f = ReferenceListFixture()

    @Operation fun add(@Param(name = "i") i: Int): Boolean = f.add(i)
    @Operation fun remove(@Param(name = "i") i: Int): Boolean = f.remove(i)

    /** iterator() is not thread-safe without isThreadSafe: one iterating thread at a time. */
    @Operation(nonParallelGroup = "iterator") fun iterate(): String = f.iterate()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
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
