// Tool gaps of the metabase run, re-checked by the verifier under the classic checker (one JVM, four checks).
//
// Gap 5 (agent): `GlobalSystemTest.classic` hung in `ensureStarted ‖ ensureStarted`: one thread blocked on the real
// monitor of `mc/with-slot-lock` (system.clj:221) with no Lincheck frame, while the holder was parked by the checker
// inside the locked region. Three checks narrow it down:
//   kotlin-reentrant:    the same lock pattern in Kotlin, no Clojure: a lock object created inside the run by
//                        ConcurrentHashMap.computeIfAbsent (as `root-lock`, system.clj:65-68), taken with
//                        `synchronized`, and taken again inside (as `mc/reset!` does under the slot lock).
//                        Expected PASS.
//   component-reset:     `mc/reset! ‖ mc/reset!` on one component (ComponentHandle.swap-vals!*, the Clojure `locking`
//                        of `with-root-lock`, system.clj:98-104). Expected PASS (both writes land, the post read
//                        sees the last one).
//   ensure-started:      the agent's scenario, `ensure-started! ‖ ensure-started!` (system.clj:213-267). Expected PASS:
//                        the start function runs once and both calls return 1.
// Gap 2 (agent; penpot G5): `clojure.lang.AFn` is left uninstrumented (MethodTooLargeException in applyToHelper).
//   afn-apply:           an increment in the `invoke(Object)` of a Kotlin AFn subclass, called through the inherited
//                        AFn.applyTo -> applyToHelper by two threads. FAIL-RESULTS (the lost update is found) means the
//                        callee's accesses stay visible although AFn itself runs uninstrumented.
// The Clojure runtime and the namespaces are loaded before the checker starts (Metabase.touch()), so AFn.applyToHelper
// does not initialise clojure.lang.RT inside the analysed code (the cause of the hang of penpot's G5 check).
// The @Test method fails when a check that is expected to pass does not.
import clojure.lang.AFn
import clojure.lang.IDeref
import clojure.lang.PersistentList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function

class ToolGapCounter {
    @JvmField var v: Int = 0
}

class ToolGapIncFn(private val cell: ToolGapCounter) : AFn() {
    override fun invoke(arg1: Any?): Any? {
        cell.v = cell.v + 1
        return null
    }
}

class ToolGapAFnApplyCase {
    companion object { init { Metabase.touch() } }
    private val cell = ToolGapCounter()
    private val fn = ToolGapIncFn(cell)

    /** `(apply fn [1])` without clojure.core: AFn.applyTo -> AFn.applyToHelper -> fn.invoke(1). */
    @Operation fun inc() { fn.applyTo(PersistentList(1L)) }
    @Operation fun get(): Int = cell.v
}

class ToolGapKotlinReentrantLockCase {
    private val locks = ConcurrentHashMap<String, Any>()
    private val cell = ToolGapCounter()

    private fun lock(): Any = locks.computeIfAbsent("k", object : Function<String, Any> {
        override fun apply(key: String): Any = Any()
    })

    /** Increments under the lock, writing inside a nested (reentrant) acquisition of the same lock. */
    @Operation fun inc(): Int = synchronized(lock()) {
        val v = cell.v
        synchronized(lock()) { cell.v = v + 1 }
        v + 1
    }
    @Operation fun get(): Int = cell.v
}

class ToolGapComponentResetCase {
    companion object { init { Metabase.touch() } }
    private val handle: IDeref = Metabase.resetGlobalSystem()

    @Operation fun reset(v: Int): Any? = Metabase.reset(handle, v.toLong())
    @Operation fun value(): Any? = handle.deref()
}

class ToolGapEnsureStartedCase {
    companion object { init { Metabase.touch() } }
    private val handle: IDeref = Metabase.resetGlobalSystem()
    private val start = Metabase.CountingStart()

    @Operation fun ensureStarted(): Any? = Metabase.ensureStarted(handle, start)
    @Operation fun value(): Any? = handle.deref()
}

class ToolGapClassicLockingHangTest {
    private fun settings(invocations: Int, scenario: org.jetbrains.lincheck.datastructures.DSLScenarioBuilder.() -> Unit) =
        LincheckSettings {
            invocationTimeoutMs = 15_000
            modelChecking()
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = invocations
                addCustomScenario(scenario)
            }
        }

    private fun outcome(name: String, settings: LincheckSettings, cls: Class<*>): String {
        val start = System.nanoTime()
        val outcome = try {
            Lincheck.runConcurrentTest(settings, cls)
            "PASS"
        } catch (t: Throwable) {
            t.printStackTrace(System.out)
            val text = "$t ${t.message}"
            when {
                "Invalid execution results" in text -> "FAIL-RESULTS"
                "hung" in text || "deadlock" in text.lowercase() -> "FAIL-HANG"
                else -> "FAIL-OTHER"
            }
        }
        println("TOOLGAP check=$name outcome=$outcome millis=${(System.nanoTime() - start) / 1_000_000}")
        return outcome
    }

    @Test fun classic() {
        Metabase.touch()
        println("TOOLGAP warm-up afn=${ToolGapIncFn(ToolGapCounter()).applyTo(PersistentList(1L))}")
        val afn = outcome("afn-apply", settings(1000) {
            parallel {
                thread { actor(ToolGapAFnApplyCase::inc) }
                thread { actor(ToolGapAFnApplyCase::inc) }
            }
            post { actor(ToolGapAFnApplyCase::get) }
        }, ToolGapAFnApplyCase::class.java)
        val kotlin = outcome("kotlin-reentrant", settings(3000) {
            parallel {
                thread { actor(ToolGapKotlinReentrantLockCase::inc) }
                thread { actor(ToolGapKotlinReentrantLockCase::inc) }
            }
            post { actor(ToolGapKotlinReentrantLockCase::get) }
        }, ToolGapKotlinReentrantLockCase::class.java)
        val reset = outcome("component-reset", settings(3000) {
            parallel {
                thread { actor(ToolGapComponentResetCase::reset, 5) }
                thread { actor(ToolGapComponentResetCase::reset, 6) }
            }
            post { actor(ToolGapComponentResetCase::value) }
        }, ToolGapComponentResetCase::class.java)
        val started = outcome("ensure-started", settings(5000) {
            parallel {
                thread { actor(ToolGapEnsureStartedCase::ensureStarted) }
                thread { actor(ToolGapEnsureStartedCase::ensureStarted) }
            }
            post { actor(ToolGapEnsureStartedCase::value) }
        }, ToolGapEnsureStartedCase::class.java)
        println("TOOLGAP summary afn=$afn kotlin=$kotlin reset=$reset started=$started")
        val gaps = listOf("kotlin-reentrant" to kotlin, "component-reset" to reset, "ensure-started" to started)
            .filter { it.second != "PASS" }
        if (gaps.isNotEmpty()) throw AssertionError("checks expected to pass did not: $gaps")
    }
}
