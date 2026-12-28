// Clojure 1.12.6 — clojure.lang.Range, the seq behind `(range ...)` when an argument is not a fixed-precision
// integer (doubles, ratios, bigints): two threads walk the same, not yet realized range.
//
// Contract: `range` — "Returns a lazy seq of nums from start (inclusive) to end (exclusive), by step";
// clojure.org/reference/sequences — "Seqs differ from iterators in that they are persistent and immutable,
// not stateful cursors into a collection. As such, [...] they are thread safe".
//
// Suspicion (Range.java:111-165): forceChunk() publishes the first chunk (`_chunk`, line 134) before the link
// to the rest of the range (`_chunkNext`, line 135), while every reader takes `_chunk != null` (line 112) as
// "both are set" and then reads `_chunkNext` (lines 145 and 162). All three fields are volatile, so this is a
// plain interleaving question, not a relaxed-memory one.
import clojure.lang.ISeq
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class RangeTest {
    companion object { init { ClojureWarmUp.touch() } }

    private val range: ISeq = newRange()   // a fresh, unrealized (range 0.0 33.0) per invocation

    /** Elements seen by a chunk-wise walk (`chunk-first` / `chunk-next`): 33. */
    @Operation fun chunkedCount(): Int = rangeChunkedCount(range)

    /** Elements seen when the walk starts with `next` (which caches its result in the range): 33. */
    @Operation fun countAfterNext(): Int = rangeCountAfterNext(range)

    // One thread walks the chunks while the other steps with `next`; a third walk follows when both are done.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(RangeTest::chunkedCount) }
                    thread { actor(RangeTest::countAfterNext) }
                }
                post { actor(RangeTest::countAfterNext) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// RESULT OF THE RUN (kept below the code so that the line numbers of the logs stay valid): sc FAIL, jmm FAIL,
// classic PASS. The classic PASS is a false negative: with default options the classic checker makes a thread
// yield after every 10 loop iterations, and forceChunk() loops 32 times before the two racing writes.
// FindingRangeTruncatedTest is this test with that limit raised: all three checkers fail. See RESULT.md, F1 and G2.
