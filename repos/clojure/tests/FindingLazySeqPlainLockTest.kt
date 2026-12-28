// NOT RUN — blocked by a tool gap: the checkers call equals() on the receiver of every analyzed method call
// (ManagedStrategy.methodAnalysisSectionType), and LazySeq.equals() realizes the seq (see RESULT.md, G1).
// Kept ready for a re-run against clojure-1.12.3.jar once the gap is closed; the expectation below comes
// from reading the sources only.
//
// Clojure 1.12.0 - 1.12.3 (pre-fix control) — clojure.lang.LazySeq: two threads call seq() on the same
// lazy seq; the one that did not realize it may get nil.
//
// Up to 1.12.3 the `lock` field that doubles as the "not realized yet" flag was a plain field
// (`private Lock lock;`), and seq() was `if(lock != null) realize(); return s;` with `s` plain as well.
// Upstream fixed it in 1.12.4: CLJ-2924 "LazySeq - fix visibility issues with non-volatile reads".
// Expected against 1.12.3: jmm FAIL, sc PASS; against 1.12.6: PASS (first scenario of LazySeqTest).
import clojure.lang.LazySeq
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLazySeqPlainLockTest {
    companion object { init { ClojureWarmUp.touch() } }

    private val lazy = LazySeq(CountingBody())   // (lazy-seq (list n)), n = number of runs of the body

    @Operation fun seqFirst(): Int? = firstOf(lazy)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLazySeqPlainLockTest::seqFirst) }
                    thread { actor(FindingLazySeqPlainLockTest::seqFirst) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
