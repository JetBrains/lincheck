// Hystrix 1.5.18 (hystrix-core) — HystrixRequestVariableDefault ("@ThreadSafe") and the HystrixRequestContext
// that holds its values. HystrixRequestContext.state is a plain (non-volatile, non-final) field:
// shutdown() sets it to null (HystrixRequestContext.java:143) while the threads of the request read it
// without synchronization (HystrixRequestContext.java:85, HystrixRequestVariableDefault.java:75-78).
import com.netflix.hystrix.strategy.concurrency.HystrixRequestContext
import com.netflix.hystrix.strategy.concurrency.HystrixRequestVariableDefault
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A request variable with an initial value, the way HystrixRequestCache and HystrixRequestLog define theirs. */
class SevenVariable : HystrixRequestVariableDefault<Int>() {
    override fun initialValue(): Int = 7
}

/**
 * Runs every code path of the two classes once on throw-away objects, in the constructor of the test class,
 * so that all classes involved are loaded and initialized before the checked execution starts.
 */
private fun warmUpRequestVariables() {
    val context = HystrixRequestContext.initializeContext()
    val variable = SevenVariable()
    variable.get()
    variable.set(1)
    variable.remove()
    variable.get()
    context.shutdown()
    try {
        variable.get()
    } catch (e: IllegalStateException) {
        // expected: the context is shut down
    }
    HystrixRequestContext.setContextOnCurrentThread(null)
}

/**
 * get() on a worker thread of the request while the request thread shuts the context down.
 * Every operation first attaches the shared context to its thread, as HystrixContextRunnable does.
 * Suspicion (plain interleaving): get() checks the context, shutdown() nulls `state`, and get()
 * dereferences null — a NullPointerException where the documentation promises an IllegalStateException.
 */
class RequestVariableShutdownRaceTest {
    private val variable = SevenVariable()
    private val context: HystrixRequestContext

    init {
        warmUpRequestVariables()
        context = HystrixRequestContext.initializeContext()
    }

    @Operation
    fun get(): String {
        HystrixRequestContext.setContextOnCurrentThread(context)
        return try {
            variable.get().toString()
        } catch (e: IllegalStateException) {
            "IllegalStateException"
        } catch (e: NullPointerException) {
            "NullPointerException"
        }
    }

    @Operation
    fun shutdown() {
        context.shutdown()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(RequestVariableShutdownRaceTest::get) }
                parallel {
                    thread { actor(RequestVariableShutdownRaceTest::get) }
                    thread { actor(RequestVariableShutdownRaceTest::shutdown) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * The same pair of operations with both failures of get() folded into one answer ("no context"),
 * so that the interleaving race of [RequestVariableShutdownRaceTest] is not reported again.
 * Suspicion (relaxed memory only): a thread that has already seen the context shut down
 * reads the plain field `state` again, gets the stale non-null map, and get() succeeds.
 */
class RequestVariableStaleStateTest {
    private val variable = SevenVariable()
    private val context: HystrixRequestContext

    init {
        warmUpRequestVariables()
        context = HystrixRequestContext.initializeContext()
    }

    @Operation
    fun get(): String {
        HystrixRequestContext.setContextOnCurrentThread(context)
        return try {
            variable.get().toString()
        } catch (e: IllegalStateException) {
            "no context"
        } catch (e: NullPointerException) {
            "no context"
        }
    }

    @Operation
    fun shutdown() {
        context.shutdown()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(RequestVariableStaleStateTest::get)
                        actor(RequestVariableStaleStateTest::get)
                    }
                    thread { actor(RequestVariableStaleStateTest::shutdown) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
