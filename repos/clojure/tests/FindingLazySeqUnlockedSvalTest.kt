// NOT RUN — blocked by a tool gap: the checkers call equals() on the receiver of every analyzed method call
// (ManagedStrategy.methodAnalysisSectionType), and LazySeq.equals() realizes the seq (see RESULT.md, G1).
// Kept ready for a re-run against clojure-1.12.3.jar once the gap is closed; the expectation below comes
// from reading the sources only.
//
// Clojure 1.12.0 - 1.12.3 (pre-fix control) — clojure.lang.LazySeq: `outer` is `(lazy-seq inner)`; one
// thread realizes `inner` while another realizes `outer` through it, and `outer` may end up permanently empty.
//
// Up to 1.12.3 the path an enclosing lazy seq takes into a nested one read the nested seq's fields without
// its lock: `sval() { if(fn != null) lockAndForce(); if(sv != null) return sv; return s; }`,
// while realize() clears `sv` before it stores `s`. Upstream rewrote sval() to lock in 1.12.4 (CLJ-2924).
// Expected against 1.12.3: FAIL under plain interleavings too; against 1.12.6: PASS (second scenario of
// LazySeqTest).
import clojure.lang.LazySeq
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLazySeqUnlockedSvalTest {
    companion object { init { ClojureWarmUp.touch() } }

    private val inner = LazySeq(CountingBody())
    private val outer = LazySeq(DelegatingBody(inner))

    @Operation fun innerSeqFirst(): Int? = firstOf(inner)
    @Operation fun outerSeqFirst(): Int? = firstOf(outer)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLazySeqUnlockedSvalTest::innerSeqFirst) }
                    thread { actor(FindingLazySeqUnlockedSvalTest::outerSeqFirst) }
                }
                post { actor(FindingLazySeqUnlockedSvalTest::outerSeqFirst) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
