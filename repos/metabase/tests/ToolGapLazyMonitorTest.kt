// Tool gap 5 of the metabase run, reduced by the verifier: under the classic checker, a class that the lazy
// instrumentation never transforms keeps its real `monitorenter`, and the scheduler deadlocks with the real monitor.
//
// ToolGapClassicLockingHangTest reproduced the hang of `ensure-started! ‖ ensure-started!` (the waiting thread
// blocked natively at the `locking` of system.clj:221, the holder parked by the checker inside the region), while a
// Clojure `locking` in a ComponentHandle method (component-reset) and the same lock pattern in Kotlin passed.
// Hypothesis: the lazy instrumentation transforms a class when the test instance reaches one of its objects, when an
// object of it is created, when one of its static fields is read or static methods is called, or when it is the class
// of a value read from a static field; never for the class of an object read from an instance field and then called
// virtually. A Clojure function reached through a Var's root (`system$start_BANG_`, called through #'start!) is such a
// class: it runs uninstrumented, so its `locking` takes the real monitor. When the checker parks the holder at a switch
// point inside the region (a read in an instrumented callee) and runs the other thread, that thread blocks on the real
// monitor, and the invocation hangs.
// No Metabase code. Two identical lockers, each `synchronized(this) { cell.inc() }`, the cell reachable from the test
// instance (so instrumented), both loaded before the checker starts:
//   reachable: the locker is a field of the test instance. Expected PASS.
//   hidden:    the locker is reached through a static holder's instance field (ToolGapHidden.box.locker), as a Clojure
//              function through Var.root. PASS if the checker instruments it; FAIL-HANG confirms the hypothesis.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class ToolGapLazyCell {
    @JvmField var v: Int = 0
    fun inc(): Int {
        v = v + 1
        return v
    }
}

class ToolGapReachableLocker(private val cell: ToolGapLazyCell) {
    fun run(): Int = synchronized(this) { cell.inc() }
}

class ToolGapHiddenLocker(private val cell: ToolGapLazyCell) {
    fun run(): Int = synchronized(this) { cell.inc() }
}

class ToolGapLockerBox(@JvmField val locker: ToolGapHiddenLocker)

object ToolGapHidden {
    @JvmField var box: ToolGapLockerBox? = null
}

class ToolGapReachableLockerCase {
    private val cell = ToolGapLazyCell()
    private val locker = ToolGapReachableLocker(cell)
    @Operation fun inc(): Int = locker.run()
    @Operation fun get(): Int = cell.v
}

class ToolGapHiddenLockerCase {
    private val cell = ToolGapLazyCell()
    init { ToolGapHidden.box = ToolGapLockerBox(ToolGapHiddenLocker(cell)) }
    @Operation fun inc(): Int = ToolGapHidden.box!!.locker.run()
    @Operation fun get(): Int = cell.v
}

class ToolGapLazyMonitorTest {
    private fun settings(scenario: org.jetbrains.lincheck.datastructures.DSLScenarioBuilder.() -> Unit) =
        LincheckSettings {
            invocationTimeoutMs = 15_000
            modelChecking()
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 2000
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
        // Load both lockers before the checker starts, as the Clojure functions are loaded with their namespace.
        println("TOOLGAP warm-up reachable=${ToolGapReachableLocker(ToolGapLazyCell()).run()} " +
            "hidden=${ToolGapHiddenLocker(ToolGapLazyCell()).run()}")
        val reachable = outcome("reachable", settings {
            parallel {
                thread { actor(ToolGapReachableLockerCase::inc) }
                thread { actor(ToolGapReachableLockerCase::inc) }
            }
            post { actor(ToolGapReachableLockerCase::get) }
        }, ToolGapReachableLockerCase::class.java)
        val hidden = outcome("hidden", settings {
            parallel {
                thread { actor(ToolGapHiddenLockerCase::inc) }
                thread { actor(ToolGapHiddenLockerCase::inc) }
            }
            post { actor(ToolGapHiddenLockerCase::get) }
        }, ToolGapHiddenLockerCase::class.java)
        println("TOOLGAP summary reachable=$reachable hidden=$hidden")
        if (reachable == "PASS" && hidden == "FAIL-HANG") {
            throw AssertionError("tool gap reproduced: the locker reached through an instance field ran uninstrumented " +
                "and its real monitor deadlocked with the scheduler")
        }
    }
}
