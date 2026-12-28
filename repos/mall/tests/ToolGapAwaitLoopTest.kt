// Verifier's reduction of the mall tool gaps G2/G3 (FindingRulesLostReloadTest, F2).
// touch(): reload the cache from the row when it is empty. update*(): the same reload, a bounded scan, then
// change the row and empty the cache. Sequentially the cache ends 0 (touch first) or 2 (update first); 1 needs
// the whole update to run between touch's read of `row` and its store into `cache` (one context switch).
//
// The scan is a loop shaped like JDK 17 StringTokenizer.skipDelimiters (StringTokenizer.java:247):
// `while (!retDelims && position < maxPosition) { ...; position++ }`. Lincheck's await-loop analysis
// (LoopTransformer.findCleanBackEdge) takes a back-edge path with a field read and no field/array write for a busy
// wait; its guard against induction variables (headerGuard) only looks at the locals loaded in the loop's first
// basic block, here `!retDelims`, so `position++` does not count and every pass forces a thread switch.
// A first version of this test with `while (i < a.size && a[i] == 0) i++` (i loaded in the first block) was not
// flagged, and the classic checker found the violation in 3 s with and without the analysis
// (out/verify-logs/ToolGapAwaitLoopTest-v1.{classic,classicNoAwait}.log).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class Cursor(@JvmField val text: String) {
    @JvmField val retDelims = false
    @JvmField val max = text.length
}

class ToolGapAwaitLoopTest {
    @Volatile private var row = 1
    private var cache = 0

    private fun load() { if (cache == 0) cache = row }

    private fun skipDelims(c: Cursor, start: Int): Int {
        var pos = start
        while (!c.retDelims && pos < c.max) {
            if (c.text[pos] != '/') break
            pos++
        }
        return pos
    }

    @Operation fun touch() { load() }
    /** The scan is a user loop shaped like skipDelimiters. */
    @Operation fun update() { load(); skipDelims(Cursor("//a"), 0); row = 2; cache = 0 }
    /** The scan is the JDK loop itself, as in AntPathMatcher.tokenizePath. */
    @Operation fun updateTokenizer() { load(); java.util.StringTokenizer("//a", "/").hasMoreTokens(); row = 2; cache = 0 }
    @Operation fun cached(): Int = cache

    private fun options(awaitLoops: Boolean) = LincheckSettings {
        modelChecking { loopDetection { awaitLoopsAnalysisEnabled = awaitLoops } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapAwaitLoopTest::touch) }
                    thread { actor(ToolGapAwaitLoopTest::updateTokenizer) }
                }
                post { actor(ToolGapAwaitLoopTest::cached) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapAwaitLoopTest::touch) }
                    thread { actor(ToolGapAwaitLoopTest::update) }
                }
                post { actor(ToolGapAwaitLoopTest::cached) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(true), this::class.java)
    @Test fun classicNoAwait() = Lincheck.runConcurrentTest(options(false), this::class.java)
    @Test fun sc() = options(true).model(Model.SC).checkOrFail(this::class.java)
    @Test fun scNoAwait() = options(false).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(true).model(Model.JMM).checkOrFail(this::class.java)
}
