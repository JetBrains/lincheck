// Clojure 1.12.6 — clojure.lang.LazySeq: hand-rolled double-checked locking. The realized seq `s`, the
// intermediate value `sv` and the body `fn` are plain fields; the `lock` field doubles as the "not realized
// yet" flag (LazySeq.java:25-28, 80-106) and is volatile since 1.12.4 (CLJ-2924).
//
// Contract: `lazy-seq` — "yields a Seqable object that will invoke the body only the first time seq is
// called, and will cache the result and return it on all subsequent seq calls";
// `realized?` — "Returns true if a value has been produced for a promise, delay, future or lazy sequence."
//
// `inner` is `(lazy-seq (list n))` where n counts the runs of the body, `outer` is `(lazy-seq inner)`:
// realizing `outer` goes through the second, lock-protected path into `inner` (sval(), lines 55-71).
import clojure.lang.LazySeq
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LazySeqTest {
    companion object { init { ClojureWarmUp.touch() } }

    private val inner = LazySeq(CountingBody())
    private val outer = LazySeq(DelegatingBody(inner))

    @Operation fun innerSeqFirst(): Int? = firstOf(inner)
    @Operation fun outerSeqFirst(): Int? = firstOf(outer)
    @Operation fun innerFirst(): Int? = inner.first() as Int?
    @Operation fun innerRealized(): Boolean = inner.isRealized()
    @Operation fun outerRealized(): Boolean = outer.isRealized()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
        }
    }
        // Two threads realize the same lazy seq: the double-checked locking itself.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(LazySeqTest::innerSeqFirst) }
                        thread { actor(LazySeqTest::innerSeqFirst) }
                    }
                    post { actor(LazySeqTest::innerRealized) }
                }
            }
        }
        // One thread realizes the inner seq while another realizes the outer one through it.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(LazySeqTest::innerSeqFirst) }
                        thread { actor(LazySeqTest::outerSeqFirst) }
                    }
                    post { actor(LazySeqTest::outerSeqFirst); actor(LazySeqTest::outerRealized) }
                }
            }
        }
        // realized? and first() racing with the realization.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(LazySeqTest::innerFirst); actor(LazySeqTest::innerRealized) }
                        thread { actor(LazySeqTest::innerRealized); actor(LazySeqTest::innerFirst) }
                    }
                }
            }
        }
        // Two threads realize the outer seq; the inner one is forced but stays unrealized.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(LazySeqTest::outerSeqFirst) }
                        thread { actor(LazySeqTest::outerSeqFirst) }
                    }
                    post { actor(LazySeqTest::innerRealized); actor(LazySeqTest::innerSeqFirst); actor(LazySeqTest::outerRealized) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// RESULT OF THE RUN (kept below the code so that the line numbers of the logs stay valid): all three checkers
// fail, and none of the failures is Clojure's. On every analyzed method call the checkers evaluate
// `receiver.equals(System.in)` (ManagedStrategy.methodAnalysisSectionType, `when (owner) { System.in, ... }`),
// and LazySeq.equals() starts with `ISeq s = seq();` (LazySeq.java:163-164): the checker itself realizes each
// lazy seq, outside the analysis, at the first call the test makes on it. See RESULT.md, tool gap G1.
