// Clojure 1.12.6 — clojure.lang.Range: a thread that walks a not yet realized `(range 0.0 33.0)` while
// another thread realizes its first chunk sees a range of 32 elements instead of 33.
//
// The scenario and the operations are those of RangeTest. The only difference is the loop setting of the
// model checkers: the classic checker makes a thread yield after every 10 iterations of a loop
// (`loopIterationsBeforeThreadSwitch`, default 10), and Range.forceChunk() fills its chunk in a loop of 32
// iterations (Range.java:117-125) right before the two racing writes (lines 134 and 135). With the default
// the other thread is therefore always started while the chunk is still being filled, reads `_chunk == null`
// and fills a chunk of its own, so the interleaving "one thread has finished line 134, the other one starts"
// is out of the classic checker's reach (RangeTest: classic PASS, sc FAIL). 40 iterations lift that limit.
import clojure.lang.ISeq
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRangeTruncatedTest {
    companion object { init { ClojureWarmUp.touch() } }

    private val range: ISeq = newRange()   // a fresh, unrealized (range 0.0 33.0) per invocation

    /** Elements seen by a chunk-wise walk (`chunk-first` / `chunk-next`): 33. */
    @Operation fun chunkedCount(): Int = rangeChunkedCount(range)

    /** Elements seen when the walk starts with `next` (which caches its result in the range): 33. */
    @Operation fun countAfterNext(): Int = rangeCountAfterNext(range)

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopIterationsBeforeThreadSwitch = 40
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRangeTruncatedTest::chunkedCount) }
                    thread { actor(FindingRangeTruncatedTest::countAfterNext) }
                }
                post { actor(FindingRangeTruncatedTest::countAfterNext) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
