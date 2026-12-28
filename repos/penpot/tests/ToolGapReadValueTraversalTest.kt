// Tool gap G4 (penpot verifier): under the experimental checker every value read in analysed code has its whole
// object graph traversed and its classes retransformed, inside the execution.
//
// EventStructureMemoryTracker.interceptReadResult (EventStructureStrategy.kt) calls
// LincheckInstrumentation.ensureObjectIsTransformed on the value of every read; that walks every object reachable
// from the value (instance fields, not static ones) and retransforms the classes it meets that are not
// instrumented yet. A Clojure Var reaches its namespace, the namespace's mappings, every Var they refer to, their
// roots — the whole Clojure runtime, hundreds of function classes. No penpot code:
//   ToolGapReadSmallTest: an operation reads a static field holding a small object (control).
//   ToolGapReadVarTest:   an operation reads a static field holding a Clojure Var (clojure.core/inc) and asks
//                         whether it is bound.
// Both run under classic and then under sc (2 threads x 1 operation, 50 invocations each).
// The @Test method fails only when the Var read under sc does not pass while the other three runs do. In the
// verifier's run all four passed; the gap shows in the log instead (out/verify-logs/ToolGapReadValueTraversalTest.sc.log):
// the Var read under sc took 53.5 s for 2 executions (the small read 2.3 s), threw an OutOfMemoryError inside
// LincheckClassFileTransformer.doTransform called from ensureObjectIsTransformed <- interceptReadResult, and left
// 147 Clojure classes uninstrumented (tool gap G2 in the classes it retransformed).
import clojure.java.api.Clojure
import clojure.lang.Var
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

class ToolGapSmallBox(@JvmField val x: Int)

class ToolGapReadSmallTest {
    companion object { @JvmField val BOX = ToolGapSmallBox(1) }
    @Operation fun read(): Int = BOX.x
}

class ToolGapReadVarTest {
    companion object { @JvmField val VAR: Var = Clojure.`var`("clojure.core", "inc") as Var }
    @Operation fun read(): Boolean = VAR.isBound
}

class ToolGapReadValueTraversalTest {
    private fun options(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 50
            addCustomScenario {
                parallel {
                    thread { actor(op) }
                    thread { actor(op) }
                }
            }
        }
    }

    private fun outcome(name: String, settings: LincheckSettings, cls: Class<*>): String {
        val start = System.nanoTime()
        val outcome = try {
            Lincheck.runConcurrentTest(settings, cls)
            "PASS"
        } catch (t: Throwable) {
            t.printStackTrace(System.out)
            "FAIL ${t.javaClass.simpleName}"
        }
        val rt = Runtime.getRuntime()
        println("TOOLGAP check=$name outcome=$outcome millis=${(System.nanoTime() - start) / 1_000_000} " +
            "heap-used-mb=${(rt.totalMemory() - rt.freeMemory()) / 1_048_576}")
        return outcome
    }

    @Test fun sc() {
        println("TOOLGAP warm-up box=${ToolGapReadSmallTest.BOX.x} var=${ToolGapReadVarTest.VAR} bound=${ToolGapReadVarTest.VAR.isBound}")
        val results = listOf(
            outcome("G4-classic-small", options(ToolGapReadSmallTest::read), ToolGapReadSmallTest::class.java),
            outcome("G4-classic-var", options(ToolGapReadVarTest::read), ToolGapReadVarTest::class.java),
            outcome("G4-sc-small", options(ToolGapReadSmallTest::read).model(Model.SC), ToolGapReadSmallTest::class.java),
            outcome("G4-sc-var", options(ToolGapReadVarTest::read).model(Model.SC), ToolGapReadVarTest::class.java),
        )
        println("TOOLGAP summary $results")
        if (results.take(3).all { it == "PASS" } && results[3] != "PASS") {
            throw AssertionError("tool gap G4 reproduced: reading a Var fails under sc only")
        }
    }
}
