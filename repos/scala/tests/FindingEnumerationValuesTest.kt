// scala-library 2.13.18 — scala.Enumeration.values, called for the first time by two threads at once
// on a fully constructed enumeration.
//
// Contract (Enumeration Scaladoc, Enumeration.scala:34-37): "Values SHOULD NOT be added to an enumeration
// after its construction; doing so makes the enumeration thread-unsafe. If values are added to an enumeration
// from multiple threads (in a non-synchronized fashion) after construction, the behavior of the enumeration
// is undefined." No value is added after construction here, so the documented source of thread-unsafety is absent.
//
// Suspicion (Enumeration.scala:117-123): `values` builds the ValueSet cache without mutual exclusion,
//     if (!vsetDefined) { vset = (ValueSet.newBuilder ++= vmap.values).result(); vsetDefined = true }; vset
// `vsetDefined` is volatile (line 109), `vset` is a plain field (line 108), and ValueSet keeps its bits in the
// non-final field `nnIds` (line 286). A thread that found `vsetDefined == false` re-reads `vset` (line 122) after
// its own stores and may get the set built by the other thread through a data race, without the store that
// initialised `nnIds`.
//
// Result (see RESULT.md, C1): `jmm` PASSES, and the outcome exploration below is exhaustive with the single
// outcome (2, 2). That does not refute the suspicion: `nnIds` is a constructor parameter, which scalac stores
// before the call of the super constructor, and the checker does not record stores to an uninitialised `this`,
// so in its model the default value of `nnIds` does not exist. The class keeps its "Finding" name because it
// is the minimal scenario of the suspected behaviour; it is not a confirmed finding.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A fully constructed enumeration with the values A (id 0) and B (id 1); nothing is added afterwards. */
class TwoValuesEnumeration : scala.Enumeration() {
    val a: scala.Enumeration.Value = Value(0, "A")
    val b: scala.Enumeration.Value = Value(1, "B")
}

class FindingEnumerationValuesTest {
    private val enumeration = TwoValuesEnumeration()

    /** `values.knownSize` is `nnIds.size` (Enumeration.scala:298): 2 for this enumeration. */
    @Operation fun valuesSize(): Int = enumeration.values().knownSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingEnumerationValuesTest::valuesSize) }
                    thread { actor(FindingEnumerationValuesTest::valuesSize) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ScalaWarmUp.ensure() } }
}

/** The size of `values`, or the kind of failure, as one of a fixed set of string constants. */
fun valuesSizeOutcome(enumeration: TwoValuesEnumeration): String =
    try {
        if (enumeration.values().knownSize() == 2) "2" else "wrong-size"
    } catch (e: NullPointerException) {
        "NPE"
    } catch (e: RuntimeException) {
        "other-exception"
    }

/**
 * The outcome set of the same program: both threads must see a set of size 2.
 * `sc` checks that this is the only outcome under sequential consistency;
 * `jmm` prints the outcomes of the relaxed model and fails when there are others.
 */
class EnumerationValuesOutcomesTest {
    private fun run(model: Model): Exploration<String> = explore(model) {
        val enumeration = TwoValuesEnumeration()
        var r1 = "none"
        var r2 = "none"
        val t1 = kotlin.concurrent.thread { r1 = valuesSizeOutcome(enumeration) }
        val t2 = kotlin.concurrent.thread { r2 = valuesSizeOutcome(enumeration) }
        t1.join(); t2.join()
        "$r1 $r2"
    }

    private fun verify(model: Model) {
        val e = run(model)
        println(e)
        println(e.stats)
        if (!e.exhausted) println("NOTE: not explored exhaustively under $model")
        check(e.failure == null) { "the model checker reported a failure" }
        check(e.exceptions.isEmpty()) { "exceptions: ${e.exceptions}" }
        check(e.distinctValues == setOf("2 2")) { "outcomes other than (2, 2): ${e.distinctValues}" }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    companion object { init { ScalaWarmUp.ensure() } }
}
